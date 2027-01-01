#!/usr/bin/env python3
"""Persistent on-demand yt-dlp worker for Speed Download Manager.

Imports yt_dlp once at startup, reads newline-delimited JSON requests from stdin,
executes yt_dlp.YoutubeDL.extract_info(..., download=False) in-process, and writes
a single JSON response line per request to stdout. All yt-dlp/stray logs are routed
strictly to stderr so the stdout JSON protocol stays uncorrupted.
"""

import contextlib
import html
import json
import math
import os
import re
import shutil
import sys
import time
import traceback
import urllib.parse
import urllib.request


# Reserve original stdout exclusively for the newline-delimited JSON protocol.
_PROTO_OUT = sys.stdout
sys.stdout = sys.stderr


def _write_proto(payload):
    try:
        line = json.dumps(
            payload,
            ensure_ascii=False,
            separators=(",", ":"),
            allow_nan=False,
            default=str,
        )
    except ValueError:
        line = json.dumps(
            _scrub_non_finite(payload),
            ensure_ascii=False,
            separators=(",", ":"),
            allow_nan=False,
            default=str,
        )
    _PROTO_OUT.write(line + "\n")
    _PROTO_OUT.flush()


def _scrub_non_finite(value):
    if isinstance(value, float):
        return value if math.isfinite(value) else None
    if isinstance(value, dict):
        return {k: _scrub_non_finite(v) for k, v in value.items()}
    if isinstance(value, list):
        return [_scrub_non_finite(v) for v in value]
    if isinstance(value, tuple):
        return [_scrub_non_finite(v) for v in value]
    return value


class _StderrLogger:
    """Captures error lines while routing yt-dlp messages strictly to stderr."""

    def __init__(self):
        self.errors = []

    def debug(self, msg):
        pass

    def info(self, msg):
        pass

    def warning(self, msg):
        pass

    def error(self, msg):
        text = str(msg).strip()
        if text:
            self.errors.append(text)
            try:
                sys.stderr.write(text + "\n")
                sys.stderr.flush()
            except Exception:
                pass


def _configure_ytdlp_sys_path():
    # Prefer unpacked yt-dlp package directory for fast bytecode-cached imports.
    pkg_dir = os.environ.get("SDM_YTDLP_PKG_DIR", "").strip()
    script_path = os.environ.get("SDM_YTDLP_SCRIPT", "").strip()

    if script_path and os.path.isfile(script_path) and script_path not in sys.path:
        sys.path.insert(0, script_path)
    if pkg_dir and os.path.isdir(pkg_dir) and pkg_dir not in sys.path:
        sys.path.insert(0, pkg_dir)


def _load_ytdlp_once():
    _configure_ytdlp_sys_path()
    t0 = time.monotonic()
    try:
        import yt_dlp  # noqa: F401
        version = getattr(getattr(yt_dlp, "version", None), "__version__", None)
        if not version:
            try:
                from yt_dlp import version as _yt_dlp_version
                version = getattr(_yt_dlp_version, "__version__", None)
            except Exception:
                version = getattr(yt_dlp, "__version__", None)
        elapsed_ms = int((time.monotonic() - t0) * 1000)
        return yt_dlp, version, None, elapsed_ms
    except Exception as exc:
        elapsed_ms = int((time.monotonic() - t0) * 1000)
        return None, None, f"{type(exc).__name__}: {exc}", elapsed_ms


def _build_ydl_opts(req, logger):
    opts = {
        "quiet": True,
        "no_warnings": True,
        "no_color": True,
        "skip_download": True,
        "logger": logger,
        "writesubtitles": bool(req.get("write_subtitles", False)),
        "allsubtitles": bool(req.get("all_subtitles", False)),
        "writeautomaticsub": False,
        "ignoreerrors": False,
    }

    if req.get("force_ipv4", True):
        opts["source_address"] = "0.0.0.0"

    socket_timeout = req.get("socket_timeout")
    if socket_timeout is not None:
        try:
            opts["socket_timeout"] = float(socket_timeout)
        except (TypeError, ValueError):
            pass

    cache_dir = req.get("cache_dir")
    if isinstance(cache_dir, str) and cache_dir.strip():
        opts["cachedir"] = cache_dir.strip()
    elif cache_dir is False:
        opts["cachedir"] = False

    # Netscape cookie file seeded from the app's WebView session. Only used when the
    # file actually exists on disk, so a stale path can never break extraction.
    cookie_file = req.get("cookie_file")
    if isinstance(cookie_file, str) and cookie_file.strip() and os.path.isfile(cookie_file.strip()):
        opts["cookiefile"] = cookie_file.strip()

    quickjs_path = req.get("quickjs_path")
    if isinstance(quickjs_path, str) and quickjs_path.strip():
        opts["js_runtimes"] = {
            "quickjs": {"path": quickjs_path.strip()},
        }

    headers = req.get("headers")
    if isinstance(headers, dict) and headers:
        clean_headers = {}
        for k, v in headers.items():
            if k is None or v is None:
                continue
            sk = str(k).replace("\r", "").replace("\n", "").strip()
            sv = str(v).replace("\r", "").replace("\n", "").strip()
            if sk and sv:
                clean_headers[sk] = sv
        if clean_headers:
            opts["http_headers"] = clean_headers

    extractor_args = req.get("extractor_args")
    if isinstance(extractor_args, dict) and extractor_args:
        opts["extractor_args"] = extractor_args

    no_playlist = bool(req.get("no_playlist", False))
    opts["noplaylist"] = no_playlist

    if not no_playlist and bool(req.get("flat_playlist", False)):
        opts["extract_flat"] = "in_playlist"
        playlist_start = req.get("playlist_start")
        playlist_end = req.get("playlist_end")
        if playlist_start is not None:
            try:
                start_int = max(1, int(playlist_start))
                opts["playliststart"] = start_int
                if playlist_end is not None:
                    end_int = max(start_int, int(playlist_end))
                    opts["playlistend"] = end_int
                    opts["playlist_items"] = f"{start_int}:{end_int}"
            except (TypeError, ValueError):
                pass

    return opts


# Set-Cookie attributes that must never be emitted as request cookie name/value pairs.
_COOKIE_ATTRIBUTE_NAMES = frozenset({
    "domain",
    "path",
    "expires",
    "max-age",
    "samesite",
    "secure",
    "httponly",
    "priority",
    "partitioned",
    "version",
    "comment",
})


_TIKTOK_COOKIE_DOMAINS = (
    "tiktok.com",
    "tiktok.us",
    "tiktokv.com",
    "tiktokcdn.com",
    "tiktokcdn-us.com",
    "tiktokcdn-eu.com",
    "tiktokcdn-in.com",
    "tiktokv.us",
    "tiktokv.eu",
    "ttwstatic.com",
    "byteoversea.com",
    "byteoversea.net",
    "ibytedtos.com",
    "muscdn.com",
    "isnssdk.com",
    "snssdk.com",
    "pstatp.com",
    "ipstatp.com",
)

_TIKTOK_DEFAULT_REFERER = "https://www.tiktok.com/"


def _extract_host(url):
    if not isinstance(url, str):
        return ""
    text = url.strip()
    if not text.lower().startswith(("http://", "https://")):
        return ""
    try:
        parsed = urllib.parse.urlsplit(text)
        return (parsed.hostname or "").strip(".").lower()
    except Exception:
        return ""


def _host_matches_suffixes(host, suffixes):
    if not host:
        return False
    norm = host.strip(".").lower()
    for suffix in suffixes:
        if norm == suffix or norm.endswith("." + suffix):
            return True
    return False


def _domains_related(cookie_domain, target_hosts, is_tiktok_context):
    if not cookie_domain:
        return False
    c_dom = cookie_domain.lstrip(".").lower()
    if not c_dom:
        return False
    if is_tiktok_context and _host_matches_suffixes(c_dom, _TIKTOK_COOKIE_DOMAINS):
        return True
    for host in target_hosts:
        if not host:
            continue
        if host == c_dom or host.endswith("." + c_dom) or c_dom.endswith("." + host):
            return True
    return False


def _parse_cookie_pairs(source):
    pairs = []
    if source is None:
        return pairs
    if isinstance(source, dict):
        for k, v in source.items():
            if k is None or v is None:
                continue
            sk = str(k).replace("\r", "").replace("\n", "").strip()
            sv = str(v).replace("\r", "").replace("\n", "").strip()
            if sk:
                pairs.append((sk, sv))
        return pairs
    if isinstance(source, (list, tuple)):
        for item in source:
            pairs.extend(_parse_cookie_pairs(item))
        return pairs
    if isinstance(source, str):
        for part in source.split(";"):
            item = part.replace("\r", "").replace("\n", "").strip()
            if not item or "=" not in item:
                continue
            name, value = item.split("=", 1)
            name = name.strip()
            value = value.strip()
            # Drop Set-Cookie attributes that leak into a Cookie header when a raw
            # `Set-Cookie`-formatted string is echoed back as a cookie source (e.g.
            # `ttwid=abc; Domain=.tiktok.com; Path=/; Expires=...`). TikTok's CDN
            # answers 403 for such a malformed Cookie header.
            if not name or name.lower() in _COOKIE_ATTRIBUTE_NAMES:
                continue
            pairs.append((name, value))
    return pairs


def _merge_cookie_strings(*sources):
    merged = []
    seen = set()
    for src in sources:
        for name, value in _parse_cookie_pairs(src):
            if name in seen:
                continue
            seen.add(name)
            merged.append(f"{name}={value}")
    return "; ".join(merged)


def _get_header_ci(headers, target_name):
    if not isinstance(headers, dict):
        return None
    target_lower = target_name.lower()
    for k, v in headers.items():
        if isinstance(k, str) and k.strip().lower() == target_lower and v is not None:
            text = str(v).replace("\r", "").replace("\n", "").strip()
            if text:
                return text
    return None


def _set_header_ci(headers, canonical_name, value):
    if not isinstance(headers, dict):
        return
    target_lower = canonical_name.lower()
    keys_to_remove = [
        k for k in list(headers.keys())
        if isinstance(k, str) and k.strip().lower() == target_lower and k != canonical_name
    ]
    for k in keys_to_remove:
        headers.pop(k, None)
    headers[canonical_name] = value


def _collect_cookiejar_header(cookiejar, candidate_urls):
    if cookiejar is None:
        return ""
    valid_urls = []
    target_hosts = []
    seen_urls = set()
    for raw_url in candidate_urls:
        if not isinstance(raw_url, str):
            continue
        u = raw_url.strip()
        if not u.lower().startswith(("http://", "https://")):
            continue
        if u not in seen_urls:
            seen_urls.add(u)
            valid_urls.append(u)
        host = _extract_host(u)
        if host and host not in target_hosts:
            target_hosts.append(host)

    is_tiktok_context = any(_host_matches_suffixes(h, _TIKTOK_COOKIE_DOMAINS) for h in target_hosts)
    if is_tiktok_context:
        for fallback_url in (
            "https://www.tiktok.com/",
            "https://tiktok.com/",
            "https://m.tiktok.com/",
            "https://api.tiktokv.com/",
        ):
            if fallback_url not in seen_urls:
                seen_urls.add(fallback_url)
                valid_urls.append(fallback_url)

    jar_sources = []
    for target_url in valid_urls:
        try:
            req = urllib.request.Request(target_url)
            cookiejar.add_cookie_header(req)
            hdr = req.get_header("Cookie")
            if hdr:
                jar_sources.append(hdr)
        except Exception:
            pass

    try:
        for cookie in cookiejar:
            try:
                if cookie.is_expired():
                    continue
            except Exception:
                pass
            c_name = getattr(cookie, "name", None)
            c_value = getattr(cookie, "value", None)
            c_domain = str(getattr(cookie, "domain", "") or "")
            if not c_name or c_value is None:
                continue
            if _domains_related(c_domain, target_hosts, is_tiktok_context):
                # Pass as dict entry so raw cookie values are preserved verbatim without
                # re-splitting on semicolons or normalizing characters.
                jar_sources.append({str(c_name): str(c_value)})
    except TypeError:
        pass

    return _merge_cookie_strings(*jar_sources)


def _is_tiktok_url_list(urls):
    for raw_url in urls:
        host = _extract_host(raw_url)
        if host and _host_matches_suffixes(host, _TIKTOK_COOKIE_DOMAINS):
            return True
    return False


def _resolve_ydl_user_agent(yt_dlp_mod, ydl, opts):
    ua = _get_header_ci((opts or {}).get("http_headers"), "User-Agent")
    if ua:
        return ua
    ydl_params = getattr(ydl, "params", None)
    if isinstance(ydl_params, dict):
        ua = _get_header_ci(ydl_params.get("http_headers"), "User-Agent")
        if ua:
            return ua
    utils_mod = getattr(yt_dlp_mod, "utils", None)
    std_headers = getattr(utils_mod, "std_headers", None)
    if isinstance(std_headers, dict):
        ua = _get_header_ci(std_headers, "User-Agent")
        if ua:
            return ua
    return None


def _enrich_info_cookies(info_dict, cookiejar, req_url, user_headers, fallback_ua=None):
    if not isinstance(info_dict, dict):
        return

    user_cookie = _get_header_ci(user_headers, "Cookie")
    webpage_url = info_dict.get("webpage_url")
    original_url = info_dict.get("original_url")
    top_url = info_dict.get("url")
    base_candidate_urls = [webpage_url, original_url, req_url, top_url]
    formats = info_dict.get("formats")

    is_tiktok = _is_tiktok_url_list(base_candidate_urls)
    if not is_tiktok and isinstance(formats, list):
        is_tiktok = _is_tiktok_url_list(
            [fmt.get("url") for fmt in formats if isinstance(fmt, dict)]
        )

    info_headers = dict(info_dict.get("http_headers") or {})
    # Keep the extractor-provided User-Agent/Referer on every header map. Some
    # extractors only return them at the top level and omit them from formats.
    for header_name in ("User-Agent", "Referer"):
        if _get_header_ci(info_headers, header_name) is not None:
            continue
        inherited_value = _get_header_ci(user_headers, header_name)
        if inherited_value is None and isinstance(formats, list):
            for candidate in formats:
                if isinstance(candidate, dict):
                    inherited_value = _get_header_ci(candidate.get("http_headers"), header_name)
                    if inherited_value is not None:
                        break
        if inherited_value is None and header_name == "User-Agent" and fallback_ua:
            inherited_value = fallback_ua
        if inherited_value is None and header_name == "Referer" and is_tiktok:
            inherited_value = _TIKTOK_DEFAULT_REFERER
        if inherited_value is not None:
            _set_header_ci(info_headers, header_name, inherited_value)

    existing_info_cookie = _get_header_ci(info_headers, "Cookie")
    info_raw_cookies = info_dict.get("cookies")
    info_jar_cookie = _collect_cookiejar_header(cookiejar, base_candidate_urls)

    merged_info_cookie = _merge_cookie_strings(
        user_cookie,
        existing_info_cookie,
        info_raw_cookies,
        info_jar_cookie,
    )
    if merged_info_cookie:
        _set_header_ci(info_headers, "Cookie", merged_info_cookie)
    if info_headers:
        info_dict["http_headers"] = info_headers

    if isinstance(formats, list):
        for fmt in formats:
            if not isinstance(fmt, dict):
                continue
            fmt_headers = dict(fmt.get("http_headers") or {})
            fmt_is_tiktok = is_tiktok or _is_tiktok_url_list([fmt.get("url")])
            for header_name in ("User-Agent", "Referer"):
                if _get_header_ci(fmt_headers, header_name) is not None:
                    continue
                inherited_value = _get_header_ci(info_headers, header_name)
                if inherited_value is None and header_name == "User-Agent" and fallback_ua:
                    inherited_value = fallback_ua
                if inherited_value is None and header_name == "Referer" and fmt_is_tiktok:
                    inherited_value = _TIKTOK_DEFAULT_REFERER
                if inherited_value is not None:
                    _set_header_ci(fmt_headers, header_name, inherited_value)
            existing_fmt_cookie = _get_header_ci(fmt_headers, "Cookie")
            fmt_url = fmt.get("url")
            fmt_jar_cookie = _collect_cookiejar_header(
                cookiejar,
                [fmt_url] + base_candidate_urls,
            )
            merged_fmt_cookie = _merge_cookie_strings(
                user_cookie,
                existing_fmt_cookie,
                fmt.get("cookies"),
                fmt_jar_cookie,
                merged_info_cookie,
            )
            if merged_fmt_cookie:
                _set_header_ci(fmt_headers, "Cookie", merged_fmt_cookie)
            if fmt_headers:
                fmt["http_headers"] = fmt_headers

    entries = info_dict.get("entries")
    if isinstance(entries, list):
        for entry in entries:
            if isinstance(entry, dict):
                _enrich_info_cookies(entry, cookiejar, req_url, user_headers, fallback_ua=fallback_ua)


_INSTAGRAM_HOSTS = ("instagram.com", "instagr.am")
_TIKTOK_PHOTO_PATH_RE = re.compile(r"/(?:photo|slide|slides)/(\d+)", re.IGNORECASE)
_INSTAGRAM_SHORTCODE_RE = re.compile(r"/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)", re.IGNORECASE)
_TIKTOK_UNIVERSAL_RE = re.compile(
    r'<script[^>]*id=["\']__UNIVERSAL_DATA_FOR_REHYDRATION__["\'][^>]*>(.*?)</script>',
    re.IGNORECASE | re.DOTALL,
)
_TIKTOK_SIGI_RE = re.compile(
    r'<script[^>]*id=["\']SIGI_STATE["\'][^>]*>(.*?)</script>',
    re.IGNORECASE | re.DOTALL,
)
_IG_ADDITIONAL_DATA_START_RE = re.compile(
    r"window\.__additionalDataLoaded\s*\(\s*['\"][^'\"]*['\"]\s*,\s*",
    re.DOTALL,
)
_IG_CONTEXT_JSON_KEY_RE = re.compile(
    r"""["']contextJSON["']\s*:\s*""",
)
_IG_EMBEDDED_JSON_KEY_RE = re.compile(
    r'"(gql_data|xdt_api__v1__media__shortcode__web_info|xdt_shortcode_media|shortcode_media)"\s*:\s*',
)
_IG_SCRIPT_JSON_RE = re.compile(
    r'<script[^>]*type=["\']application/json["\'][^>]*>(.*?)</script>',
    re.IGNORECASE | re.DOTALL,
)
_IG_CAROUSEL_COUNT_RE = re.compile(r'\\?"carousel_media_count\\?"\s*:\s*([2-9]|\d{2,})')
_IG_MEDIA_TYPE_CAROUSEL_RE = re.compile(r'\\?"media_type\\?"\s*:\s*8\b')
_IG_EMBED_IMG_RE = re.compile(
    r'<img[^>]*class=["\'][^"\']*EmbeddedMediaImage[^"\']*["\'][^>]*src=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
_IG_EMBED_IMG_ALT_RE = re.compile(
    r'<img[^>]*src=["\']([^"\']+)["\'][^>]*class=["\'][^"\']*EmbeddedMediaImage[^"\']*["\']',
    re.IGNORECASE,
)
_IG_OG_IMAGE_RE = re.compile(
    r'<meta[^>]*property=["\']og:image["\'][^>]*content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
_IG_OG_IMAGE_ALT_RE = re.compile(
    r'<meta[^>]*content=["\']([^"\']+)["\'][^>]*property=["\']og:image["\']',
    re.IGNORECASE,
)
_IG_OG_TITLE_RE = re.compile(
    r'<meta[^>]*property=["\']og:title["\'][^>]*content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
_IG_USERNAME_RE = re.compile(
    r'class=["\'][^"\']*UsernameText[^"\']*["\'][^>]*>([^<]+)<',
    re.IGNORECASE,
)
_HTML_MAX_READ_BYTES = 4 * 1024 * 1024
_DESKTOP_CHROME_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
)


def _is_tiktok_photo_url(url):
    host = _extract_host(url)
    if not _host_matches_suffixes(host, _TIKTOK_COOKIE_DOMAINS):
        return False
    return bool(_TIKTOK_PHOTO_PATH_RE.search(str(url or "")))


def _is_instagram_url(url):
    host = _extract_host(url)
    return _host_matches_suffixes(host, _INSTAGRAM_HOSTS)


def _extract_instagram_shortcode(url):
    m = _INSTAGRAM_SHORTCODE_RE.search(str(url or ""))
    return m.group(1) if m else None


def _extract_tiktok_photo_url_from_error(msg, stderr_lines=None):
    texts = [str(msg or "")]
    if isinstance(stderr_lines, list):
        texts.extend(str(line or "") for line in stderr_lines[-10:])
    for text in texts:
        for match in _URL_IN_ERROR_RE.finditer(text):
            cand = match.group(0).rstrip(".,);\"'")
            if _is_tiktok_photo_url(cand):
                return cand
    return None


def _looks_like_unsupported_url(msg, stderr_lines=None):
    texts = [str(msg or "")]
    if isinstance(stderr_lines, list):
        texts.extend(str(line or "") for line in stderr_lines[-10:])
    joined = " ".join(texts).lower()
    return "unsupported url" in joined or "no suitable extractor" in joined


def _looks_like_no_video_formats(msg, stderr_lines=None):
    texts = [str(msg or "")]
    if isinstance(stderr_lines, list):
        texts.extend(str(line or "") for line in stderr_lines[-10:])
    joined = " ".join(texts).lower()
    return (
        "no video formats found" in joined
        or "there is no video in this post" in joined
        or "no video in this post" in joined
        or "requested content is not available" in joined
    )


def _infer_image_ext(url):
    path = str(url or "").split("?", 1)[0].split("#", 1)[0].lower()
    if path.endswith(".png"):
        return "png"
    if path.endswith(".webp"):
        return "webp"
    return "jpg"


def _infer_audio_ext(url):
    path = str(url or "").split("?", 1)[0].split("#", 1)[0].lower()
    if path.endswith(".m4a"):
        return "m4a"
    if path.endswith(".aac"):
        return "aac"
    if path.endswith(".ogg"):
        return "ogg"
    if path.endswith(".opus"):
        return "opus"
    return "mp3"


def _fetch_html_with_ydl(yt_dlp_mod, ydl, target_url, headers):
    req_obj = _build_stream_request(yt_dlp_mod, target_url, headers)
    resp = ydl.urlopen(req_obj)
    try:
        final_url = str(getattr(resp, "url", None) or target_url)
        raw = resp.read(_HTML_MAX_READ_BYTES)
        if isinstance(raw, bytes):
            text = raw.decode("utf-8", errors="replace")
        else:
            text = str(raw or "")
        return final_url, text
    finally:
        try:
            resp.close()
        except Exception:
            pass


def _has_tiktok_image_post(node):
    if not isinstance(node, dict):
        return False
    img_post = node.get("imagePost")
    return isinstance(img_post, dict) and isinstance(img_post.get("images"), list) and bool(img_post.get("images"))


def _find_tiktok_image_post_owner(node, depth=0):
    if depth > 16 or node is None:
        return None
    if isinstance(node, dict):
        if _has_tiktok_image_post(node):
            return node
        for val in node.values():
            found = _find_tiktok_image_post_owner(val, depth + 1)
            if found is not None:
                return found
    elif isinstance(node, list):
        for item in node:
            found = _find_tiktok_image_post_owner(item, depth + 1)
            if found is not None:
                return found
    return None


def _find_tiktok_image_post_owner_with_scope(parsed, expected_post_id=None):
    if not isinstance(parsed, dict):
        return None, None
    default_scope = parsed.get("__DEFAULT_SCOPE__")
    if isinstance(default_scope, dict):
        preferred_scopes = ("webapp.video-detail", "webapp.reflow.video.detail")
        for scope_key in preferred_scopes:
            scope_obj = default_scope.get(scope_key)
            if isinstance(scope_obj, dict):
                item_info = scope_obj.get("itemInfo")
                item_struct = item_info.get("itemStruct") if isinstance(item_info, dict) else None
                if _has_tiktok_image_post(item_struct):
                    return item_struct, scope_key
        for scope_key, scope_obj in default_scope.items():
            if scope_key in preferred_scopes or not isinstance(scope_obj, dict):
                continue
            item_info = scope_obj.get("itemInfo")
            item_struct = item_info.get("itemStruct") if isinstance(item_info, dict) else None
            if _has_tiktok_image_post(item_struct):
                return item_struct, str(scope_key)

    item_module = parsed.get("ItemModule")
    if isinstance(item_module, dict):
        if expected_post_id and _has_tiktok_image_post(item_module.get(expected_post_id)):
            return item_module.get(expected_post_id), "SIGI_STATE.ItemModule"
        for item in item_module.values():
            if _has_tiktok_image_post(item):
                return item, "SIGI_STATE.ItemModule"

    fallback = _find_tiktok_image_post_owner(parsed, depth=0)
    if fallback is not None:
        return fallback, "recursive_fallback"
    return None, None


def _extract_tiktok_music_play_url(music_obj):
    if not isinstance(music_obj, dict):
        return None
    direct = music_obj.get("playUrl")
    if isinstance(direct, str) and direct.strip().lower().startswith(("http://", "https://")):
        return direct.strip()
    url_list = None
    if isinstance(direct, dict) and isinstance(direct.get("urlList"), list):
        url_list = direct["urlList"]
    elif isinstance(direct, list):
        url_list = direct
    elif isinstance(music_obj.get("play_url"), dict) and isinstance(music_obj["play_url"].get("url_list"), list):
        url_list = music_obj["play_url"]["url_list"]
    if isinstance(url_list, list):
        for cand in url_list:
            s = str(cand or "").strip()
            if s.lower().startswith(("http://", "https://")):
                return s
    return None


def _select_best_tiktok_image_url(img_obj):
    if not isinstance(img_obj, dict):
        return None
    urls = []
    for key in ("imageURL", "displayImage"):
        container = img_obj.get(key)
        if isinstance(container, dict) and isinstance(container.get("urlList"), list):
            for u in container["urlList"]:
                su = str(u or "").strip()
                if su.lower().startswith(("http://", "https://")):
                    urls.append(su)
    if isinstance(img_obj.get("urlList"), list):
        for u in img_obj["urlList"]:
            su = str(u or "").strip()
            if su.lower().startswith(("http://", "https://")):
                urls.append(su)
    if not urls:
        return None
    for u in urls:
        low = u.lower()
        if ".heic" not in low and (".jpeg" in low or ".jpg" in low or ".png" in low):
            return u
    for u in urls:
        if ".heic" not in u.lower():
            return u
    return urls[0]


def _parse_tiktok_photo_html(page_html, page_url, http_headers):
    if not page_html:
        return None
    m_id = _TIKTOK_PHOTO_PATH_RE.search(str(page_url or ""))
    expected_post_id = m_id.group(1) if m_id else None

    item_struct = None
    scope_key = None
    parsed_root = None
    for pattern in (_TIKTOK_UNIVERSAL_RE, _TIKTOK_SIGI_RE):
        match = pattern.search(page_html)
        if not match:
            continue
        try:
            parsed = json.loads(match.group(1).strip())
        except Exception:
            continue
        found_struct, found_scope = _find_tiktok_image_post_owner_with_scope(parsed, expected_post_id)
        if found_struct is not None:
            item_struct = found_struct
            scope_key = found_scope
            parsed_root = parsed
            break
    if not isinstance(item_struct, dict):
        return None

    image_post = item_struct.get("imagePost")
    raw_images = image_post.get("images") if isinstance(image_post, dict) else None
    if not isinstance(raw_images, list) or not raw_images:
        return None

    post_id = str(item_struct.get("id") or expected_post_id or "tiktok").strip()

    author_obj = item_struct.get("author")
    author = None
    if isinstance(author_obj, dict):
        author = str(author_obj.get("uniqueId") or author_obj.get("nickname") or "").strip() or None
    elif isinstance(author_obj, str) and author_obj.strip():
        author = author_obj.strip()
        if isinstance(parsed_root, dict):
            user_mod = parsed_root.get("UserModule")
            users = user_mod.get("users") if isinstance(user_mod, dict) else None
            u_entry = users.get(author) if isinstance(users, dict) else None
            if isinstance(u_entry, dict):
                author = str(u_entry.get("uniqueId") or u_entry.get("nickname") or author).strip() or author

    title = (
        str((image_post.get("title") if isinstance(image_post, dict) else "") or "").strip()
        or str(item_struct.get("desc") or "").strip()
        or (f"@{author}" if author else "TikTok Photos")
    )

    items = []
    seen = set()
    for img_obj in raw_images:
        best_url = _select_best_tiktok_image_url(img_obj)
        if not best_url or best_url in seen:
            continue
        seen.add(best_url)
        width = img_obj.get("imageWidth")
        height = img_obj.get("imageHeight")
        try:
            width = int(width) if width else None
        except (TypeError, ValueError):
            width = None
        try:
            height = int(height) if height else None
        except (TypeError, ValueError):
            height = None
        items.append(
            {
                "id": f"{post_id}_slide_{len(items) + 1}",
                "image_url": best_url,
                "thumbnail_url": best_url,
                "width": width,
                "height": height,
                "extension": _infer_image_ext(best_url),
                "is_video": False,
            }
        )
    if not items:
        return None

    background_audio = None
    music_obj = item_struct.get("music")
    play_url = _extract_tiktok_music_play_url(music_obj)
    if play_url:
        background_audio = {
            "url": play_url,
            "title": str((music_obj.get("title") if isinstance(music_obj, dict) else "") or "").strip() or None,
            "extension": _infer_audio_ext(play_url),
            "http_headers": dict(http_headers),
        }

    return {
        "_type": "photo_gallery",
        "platform": "tiktok",
        "id": post_id,
        "title": title,
        "author": author,
        "webpage_url": page_url,
        "items": items,
        "background_audio": background_audio,
        "http_headers": dict(http_headers),
        "extraction_source": "tiktok_python_json",
        "scope_key": scope_key,
    }


def _extract_tiktok_photo_gallery(yt_dlp_mod, ydl, photo_url, opts):
    resolved_ua = _resolve_ydl_user_agent(yt_dlp_mod, ydl, opts) or ""
    if not resolved_ua or "mobile" in resolved_ua.lower() or "android" in resolved_ua.lower():
        ua = _DESKTOP_CHROME_UA
    else:
        ua = resolved_ua
    req_headers = {
        "User-Agent": ua,
        "Referer": _TIKTOK_DEFAULT_REFERER,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "en-US,en;q=0.9",
    }
    jar_cookie_pre = _collect_cookiejar_header(
        getattr(ydl, "cookiejar", None),
        [photo_url, _TIKTOK_DEFAULT_REFERER],
    )
    if jar_cookie_pre:
        req_headers["Cookie"] = jar_cookie_pre
    try:
        final_url, page_html = _fetch_html_with_ydl(yt_dlp_mod, ydl, photo_url, req_headers)
    except Exception:
        return None, photo_url

    jar_cookie = _collect_cookiejar_header(
        getattr(ydl, "cookiejar", None),
        [final_url, photo_url, _TIKTOK_DEFAULT_REFERER],
    )
    media_headers = {
        "User-Agent": ua,
        "Referer": _TIKTOK_DEFAULT_REFERER,
    }
    if jar_cookie:
        media_headers["Cookie"] = jar_cookie

    gallery = _parse_tiktok_photo_html(page_html, final_url or photo_url, media_headers)
    return gallery, (final_url or photo_url)


def _unescape_ig_url(raw):
    text = html.unescape(str(raw or "").strip())
    return text.replace("\\u0026", "&").replace("\\/", "/").strip()


def _canonical_instagram_media_url(url):
    cleaned = _unescape_ig_url(url).split("#", 1)[0].strip()
    if not cleaned:
        return ""
    try:
        parsed = urllib.parse.urlsplit(cleaned)
        host = (parsed.hostname or "").lower()
        path = parsed.path or ""
        if _host_matches_suffixes(host, ("cdninstagram.com", "fbcdn.net")):
            last_seg = path.rsplit("/", 1)[-1]
            if ("/v/" in path or "/t51." in path or "/t50." in path) and "." in last_seg and len(last_seg) >= 8:
                return f"ig_path:{path}"
    except Exception:
        pass
    return cleaned


def _extract_balanced_json_object(text, start_idx, max_len=2 * 1024 * 1024):
    n = len(text)
    if start_idx < 0 or start_idx >= n or text[start_idx] != "{":
        return None, start_idx
    limit = min(n, start_idx + max_len)
    depth = 0
    in_string = False
    escaped = False
    i = start_idx
    while i < limit:
        ch = text[i]
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
        else:
            if ch == '"':
                in_string = True
            elif ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    return text[start_idx : i + 1], i + 1
        i += 1
    return None, start_idx


def _extract_json_string_literal(text, start_idx, max_len=2 * 1024 * 1024):
    n = len(text)
    if start_idx < 0 or start_idx >= n:
        return None, start_idx
    quote = text[start_idx]
    if quote not in ('"', "'"):
        return None, start_idx
    limit = min(n, start_idx + max_len)
    i = start_idx + 1
    while i < limit:
        ch = text[i]
        if ch == "\\":
            i += 2
            continue
        if ch == quote:
            raw_literal = text[start_idx : i + 1]
            if quote == '"':
                try:
                    return json.loads(raw_literal), i + 1
                except Exception:
                    return None, i + 1
            # Single-quoted JS string literal -> convert safely to double-quoted JSON string
            inner = raw_literal[1:-1].replace('\\"', '"').replace('"', '\\"').replace("\\'", "'")
            try:
                return json.loads(f'"{inner}"'), i + 1
            except Exception:
                return inner.replace("\\/", "/").replace("\\\\", "\\"), i + 1
        i += 1
    return None, start_idx


def _decode_possible_nested_json(raw_value, max_layers=3):
    current = raw_value
    for _ in range(max_layers):
        if isinstance(current, (dict, list)):
            return current
        if not isinstance(current, str):
            return None
        stripped = current.strip()
        if not stripped:
            return None
        try:
            current = json.loads(stripped)
        except Exception:
            return None
    return current if isinstance(current, (dict, list)) else None


def _has_instagram_carousel_hint_in_html(page_html):
    if not page_html:
        return False
    if (
        "GraphSidecar" in page_html
        or "edge_sidecar_to_children" in page_html
        or "carousel_media" in page_html
        or "SidecarMedia" in page_html
        or "EmbedSidecar" in page_html
        or "coreSpriteRightChevron" in page_html
        or "RightChevron" in page_html
    ):
        return True
    if _IG_CAROUSEL_COUNT_RE.search(page_html) or _IG_MEDIA_TYPE_CAROUSEL_RE.search(page_html):
        return True
    low = page_html.lower()
    return (
        'aria-label="next"' in low
        or "aria-label='next'" in low
        or 'aria-label="berikutnya"' in low
        or "aria-label='berikutnya'" in low
    )


def _has_instagram_carousel_hint_in_node(media_node):
    if not isinstance(media_node, dict):
        return False
    typename = str(media_node.get("__typename") or "").strip().lower()
    if typename == "graphsidecar":
        return True
    if media_node.get("media_type") == 8:
        return True
    try:
        if int(media_node.get("carousel_media_count") or 0) > 1:
            return True
    except (TypeError, ValueError):
        pass
    sidecar = media_node.get("edge_sidecar_to_children")
    if isinstance(sidecar, dict) and isinstance(sidecar.get("edges"), list) and len(sidecar["edges"]) > 1:
        return True
    carousel = media_node.get("carousel_media")
    if isinstance(carousel, list) and len(carousel) > 1:
        return True
    return False


def _score_instagram_media_node(node, shortcode=None):
    if not isinstance(node, dict):
        return None
    sidecar = node.get("edge_sidecar_to_children")
    sidecar_edges = sidecar.get("edges") if isinstance(sidecar, dict) and isinstance(sidecar.get("edges"), list) else None
    carousel = node.get("carousel_media") if isinstance(node.get("carousel_media"), list) else None
    carousel_len = max(len(sidecar_edges) if sidecar_edges else 0, len(carousel) if carousel else 0)
    has_media = (
        carousel_len > 0
        or isinstance(node.get("image_versions2"), dict)
        or isinstance(node.get("display_resources"), list)
        or _unescape_ig_url(node.get("display_url")).lower().startswith(("http://", "https://"))
    )
    if not has_media:
        return None
    code = str(node.get("shortcode") or node.get("code") or "").strip()
    if shortcode:
        code_match = 2 if code.lower() == shortcode.lower() else (1 if not code else 0)
    else:
        code_match = 1 if code else 0
    is_carousel_type = 1 if _has_instagram_carousel_hint_in_node(node) else 0
    has_carousel_items = 1 if carousel_len > 1 else 0
    return (code_match, has_carousel_items, carousel_len, is_carousel_type, 1)


def _find_instagram_media_node(node, shortcode=None, depth=0):
    if depth > 32 or node is None:
        return None
    best_node = None
    best_score = None

    def _walk(curr, d):
        nonlocal best_node, best_score
        if d > 32 or curr is None:
            return
        if isinstance(curr, dict):
            score = _score_instagram_media_node(curr, shortcode)
            if score is not None and (best_score is None or score > best_score):
                best_score = score
                best_node = curr
                # If we already found a shortcode-matching multi-slide carousel, don't descend into its slide children.
                if score[0] == 2 and score[1] == 1:
                    return
            for key, val in curr.items():
                if key in ("edge_sidecar_to_children", "carousel_media") and score is not None and score[1] == 1:
                    continue
                if isinstance(val, (dict, list)):
                    _walk(val, d + 1)
        elif isinstance(curr, list):
            for item in curr:
                if isinstance(item, (dict, list)):
                    _walk(item, d + 1)

    _walk(node, depth)
    return best_node


def _extract_instagram_slide_dict(node, post_id, idx):
    if not isinstance(node, dict):
        return None, None
    is_video = bool(node.get("is_video")) or node.get("media_type") == 2
    media_id = str(node.get("id") or node.get("pk") or "").strip() or None

    best_img = None
    best_w = None
    best_h = None

    disp_res = node.get("display_resources")
    if isinstance(disp_res, list) and disp_res:
        max_area = -1
        for res in disp_res:
            if not isinstance(res, dict):
                continue
            src = _unescape_ig_url(res.get("src"))
            if not src.lower().startswith(("http://", "https://")):
                continue
            w = int(res.get("config_width") or 0)
            h = int(res.get("config_height") or 0)
            if w * h >= max_area:
                max_area = w * h
                best_img = src
                best_w = w or None
                best_h = h or None

    img_v2 = node.get("image_versions2")
    cands = img_v2.get("candidates") if isinstance(img_v2, dict) else None
    if best_img is None and isinstance(cands, list) and cands:
        max_area = -1
        for cand in cands:
            if not isinstance(cand, dict):
                continue
            src = _unescape_ig_url(cand.get("url"))
            if not src.lower().startswith(("http://", "https://")):
                continue
            w = int(cand.get("width") or 0)
            h = int(cand.get("height") or 0)
            if w * h >= max_area:
                max_area = w * h
                best_img = src
                best_w = w or None
                best_h = h or None

    if best_img is None:
        disp = _unescape_ig_url(node.get("display_url"))
        if disp.lower().startswith(("http://", "https://")):
            best_img = disp
            dims = node.get("dimensions")
            if isinstance(dims, dict):
                best_w = int(dims.get("width") or 0) or None
                best_h = int(dims.get("height") or 0) or None

    if is_video:
        vid_url = _unescape_ig_url(node.get("video_url"))
        if not vid_url.lower().startswith(("http://", "https://")):
            vid_url = ""
            vvers = node.get("video_versions")
            if isinstance(vvers, list):
                max_va = -1
                for vv in vvers:
                    if not isinstance(vv, dict):
                        continue
                    vu = _unescape_ig_url(vv.get("url"))
                    if not vu.lower().startswith(("http://", "https://")):
                        continue
                    va = int(vv.get("width") or 0) * int(vv.get("height") or 0)
                    if va >= max_va:
                        max_va = va
                        vid_url = vu
        if vid_url:
            return {
                "id": f"{post_id}_slide_{idx}",
                "image_url": vid_url,
                "thumbnail_url": best_img or vid_url,
                "width": best_w,
                "height": best_h,
                "extension": "mp4",
                "is_video": True,
            }, media_id

    if not best_img:
        return None, media_id
    return {
        "id": f"{post_id}_slide_{idx}",
        "image_url": best_img,
        "thumbnail_url": best_img,
        "width": best_w,
        "height": best_h,
        "extension": _infer_image_ext(best_img),
        "is_video": False,
    }, media_id


def _parse_instagram_json_node(parsed, page_url, http_headers, extraction_source="web_json"):
    shortcode = _extract_instagram_shortcode(page_url)
    media_node = _find_instagram_media_node(parsed, shortcode)
    if not isinstance(media_node, dict):
        return None

    post_id = str(
        media_node.get("shortcode")
        or media_node.get("code")
        or shortcode
        or media_node.get("id")
        or "post"
    ).strip()
    parent_media_id = str(media_node.get("id") or media_node.get("pk") or "").strip()

    owner = media_node.get("owner") if isinstance(media_node.get("owner"), dict) else media_node.get("user")
    author = str(owner.get("username") or "").strip() if isinstance(owner, dict) else ""
    author = author or None

    caption_text = ""
    cap_edges = (
        media_node.get("edge_media_to_caption", {}).get("edges")
        if isinstance(media_node.get("edge_media_to_caption"), dict)
        else None
    )
    if isinstance(cap_edges, list) and cap_edges:
        first_node = cap_edges[0].get("node") if isinstance(cap_edges[0], dict) else None
        if isinstance(first_node, dict):
            caption_text = str(first_node.get("text") or "").strip()
    if not caption_text and isinstance(media_node.get("caption"), dict):
        caption_text = str(media_node["caption"].get("text") or "").strip()

    title = (caption_text[:80].strip() if caption_text else "") or (f"@{author}" if author else "Instagram Photos")

    items = []
    seen_urls = set()
    seen_ids = set()

    def _append_slide(slide, media_id):
        if not slide:
            return
        canon = _canonical_instagram_media_url(slide["image_url"])
        if canon and canon in seen_urls:
            return
        if media_id and media_id != parent_media_id and media_id in seen_ids:
            return
        if canon:
            seen_urls.add(canon)
        if media_id and media_id != parent_media_id:
            seen_ids.add(media_id)
        items.append(slide)

    sidecar = media_node.get("edge_sidecar_to_children")
    if isinstance(sidecar, dict) and isinstance(sidecar.get("edges"), list):
        for edge in sidecar["edges"]:
            child = edge.get("node") if isinstance(edge, dict) else None
            slide, media_id = _extract_instagram_slide_dict(child, post_id, len(items) + 1)
            _append_slide(slide, media_id)

    if not items and isinstance(media_node.get("carousel_media"), list):
        for child in media_node["carousel_media"]:
            slide, media_id = _extract_instagram_slide_dict(child, post_id, len(items) + 1)
            _append_slide(slide, media_id)

    if not items:
        slide, media_id = _extract_instagram_slide_dict(media_node, post_id, 1)
        _append_slide(slide, media_id)

    if not items:
        return None

    return {
        "_type": "photo_gallery",
        "platform": "instagram",
        "id": post_id,
        "title": title,
        "author": author,
        "webpage_url": page_url,
        "items": items,
        "background_audio": None,
        "http_headers": dict(http_headers),
        "extraction_source": extraction_source,
        "carousel_hint": _has_instagram_carousel_hint_in_node(media_node),
    }


def _is_valid_instagram_img_url(url):
    low = str(url or "").strip().lower()
    if not low.startswith(("http://", "https://")):
        return False
    if "static.cdninstagram.com/rsrc" in low or "/static/images/" in low or "favicon" in low or "s150x150" in low:
        return False
    host = _extract_host(low)
    return _host_matches_suffixes(host, ("cdninstagram.com", "fbcdn.net", "instagram.com"))


def _iter_instagram_json_candidates(page_html):
    # 1. Escaped or object "contextJSON" inside /embed/captioned/ script blocks
    for m_ctx in _IG_CONTEXT_JSON_KEY_RE.finditer(page_html):
        pos = m_ctx.end()
        if pos >= len(page_html):
            continue
        ch = page_html[pos]
        if ch in ('"', "'"):
            decoded_str, _ = _extract_json_string_literal(page_html, pos)
            parsed = _decode_possible_nested_json(decoded_str)
            if parsed is not None:
                yield parsed, "embed_gql"
        elif ch == "{":
            raw_obj, _ = _extract_balanced_json_object(page_html, pos)
            parsed = _decode_possible_nested_json(raw_obj)
            if parsed is not None:
                yield parsed, "embed_gql"

    # 2. window.__additionalDataLoaded('extra', {...})
    for m_add in _IG_ADDITIONAL_DATA_START_RE.finditer(page_html):
        pos = m_add.end()
        if pos < len(page_html) and page_html[pos] == "{":
            raw_obj, _ = _extract_balanced_json_object(page_html, pos)
            parsed = _decode_possible_nested_json(raw_obj)
            if parsed is not None:
                yield parsed, "embed_gql"

    # 3. <script type="application/json"> (Relay / Polaris / xdt_api__v1__media__shortcode__web_info)
    for m_script in _IG_SCRIPT_JSON_RE.finditer(page_html):
        body = m_script.group(1).strip()
        if len(body) < 20:
            continue
        if (
            "edge_sidecar_to_children" not in body
            and "carousel_media" not in body
            and "xdt_api__v1__media__shortcode__web_info" not in body
            and "xdt_shortcode_media" not in body
            and "image_versions2" not in body
            and "display_url" not in body
            and "shortcode_media" not in body
        ):
            continue
        parsed = _decode_possible_nested_json(body)
        if parsed is not None:
            yield parsed, "web_json"

    # 4. Unescaped inline objects: "gql_data": {...}, "xdt_shortcode_media": {...}, etc.
    for m_emb in _IG_EMBEDDED_JSON_KEY_RE.finditer(page_html):
        pos = m_emb.end()
        if pos < len(page_html) and page_html[pos] == "{":
            raw_obj, _ = _extract_balanced_json_object(page_html, pos)
            parsed = _decode_possible_nested_json(raw_obj)
            if parsed is not None:
                key_name = m_emb.group(1)
                source = "embed_gql" if key_name == "gql_data" else "web_json"
                yield parsed, source


def _instagram_gallery_rank(gallery):
    if not isinstance(gallery, dict):
        return (-1, -1, -1)
    items = gallery.get("items") or []
    src = str(gallery.get("extraction_source") or "")
    is_structured = 0 if src == "og_image_fallback" else 1
    source_pref = 2 if src == "embed_gql" else (1 if src == "web_json" else 0)
    return (len(items), is_structured, source_pref)


def _parse_instagram_html(page_html, page_url, http_headers):
    if not page_html:
        return None
    html_carousel_hint = _has_instagram_carousel_hint_in_html(page_html)

    best_gallery = None
    best_rank = (-1, -1, -1)
    for parsed_obj, source in _iter_instagram_json_candidates(page_html):
        try:
            gallery = _parse_instagram_json_node(
                parsed_obj,
                page_url,
                http_headers,
                extraction_source=source,
            )
        except Exception:
            gallery = None
        if not gallery:
            continue
        if html_carousel_hint:
            gallery["carousel_hint"] = True
        rank = _instagram_gallery_rank(gallery)
        if rank > best_rank:
            best_rank = rank
            best_gallery = gallery

    if best_gallery is not None:
        return best_gallery

    # Last-resort cover fallback: EmbeddedMediaImage or og:image
    shortcode = _extract_instagram_shortcode(page_url) or "post"
    chosen = None
    for pat in (_IG_EMBED_IMG_RE, _IG_EMBED_IMG_ALT_RE, _IG_OG_IMAGE_RE, _IG_OG_IMAGE_ALT_RE):
        m = pat.search(page_html)
        if m:
            cand = _unescape_ig_url(m.group(1))
            if _is_valid_instagram_img_url(cand):
                chosen = cand
                break
    if not chosen:
        return None

    m_user = _IG_USERNAME_RE.search(page_html)
    author = html.unescape(m_user.group(1).strip()) if m_user else None
    m_title = _IG_OG_TITLE_RE.search(page_html)
    raw_title = html.unescape(m_title.group(1).strip()) if m_title else ""
    title = (
        raw_title
        if (raw_title and raw_title.lower() != "instagram")
        else (f"@{author}" if author else "Instagram Photo")
    )
    return {
        "_type": "photo_gallery",
        "platform": "instagram",
        "id": shortcode,
        "title": title,
        "author": author,
        "webpage_url": page_url,
        "items": [
            {
                "id": f"{shortcode}_slide_1",
                "image_url": chosen,
                "thumbnail_url": chosen,
                "width": None,
                "height": None,
                "extension": _infer_image_ext(chosen),
                "is_video": False,
            }
        ],
        "background_audio": None,
        "http_headers": dict(http_headers),
        "extraction_source": "og_image_fallback",
        "carousel_hint": html_carousel_hint,
    }


def _detect_instagram_login_wall(page_html, final_url=""):
    low_url = str(final_url or "").lower()
    if "/accounts/login" in low_url or "/challenge/" in low_url:
        return True
    low = str(page_html or "").lower()
    return (
        "this account is private" in low
        or "\"login_required\"" in low
        or "log in to instagram" in low
        or ("name=\"username\"" in low and "name=\"password\"" in low)
    )


def _extract_instagram_photo_gallery(yt_dlp_mod, ydl, insta_url, opts):
    shortcode = _extract_instagram_shortcode(insta_url)
    if not shortcode:
        return None, False

    ua = _resolve_ydl_user_agent(yt_dlp_mod, ydl, opts) or (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    )
    req_headers = {
        "User-Agent": ua,
        "Referer": "https://www.instagram.com/",
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "en-US,en;q=0.9",
    }
    candidate_urls = [
        f"https://www.instagram.com/p/{shortcode}/embed/captioned/",
        f"https://www.instagram.com/p/{shortcode}/",
    ]
    saw_login_wall = False
    saw_carousel_hint = False
    best_gallery = None
    best_rank = (-1, -1, -1)

    for target in candidate_urls:
        try:
            final_url, page_html = _fetch_html_with_ydl(yt_dlp_mod, ydl, target, req_headers)
        except Exception:
            continue
        jar_cookie = _collect_cookiejar_header(
            getattr(ydl, "cookiejar", None),
            [final_url, target, insta_url],
        )
        media_headers = {
            "User-Agent": ua,
            "Referer": "https://www.instagram.com/",
        }
        if jar_cookie:
            media_headers["Cookie"] = jar_cookie

        gallery = _parse_instagram_html(page_html, insta_url, media_headers)
        if gallery:
            if gallery.get("carousel_hint"):
                saw_carousel_hint = True
            rank = _instagram_gallery_rank(gallery)
            if rank > best_rank:
                best_rank = rank
                best_gallery = gallery
            # Return early only when we got structured JSON that is either multi-slide or confirmed single-photo.
            src = gallery.get("extraction_source")
            if src != "og_image_fallback" and (len(gallery.get("items") or []) > 1 or not saw_carousel_hint):
                return gallery, False
        elif _detect_instagram_login_wall(page_html, final_url):
            saw_login_wall = True

    if best_gallery is not None:
        if saw_carousel_hint:
            best_gallery["carousel_hint"] = True
        return best_gallery, False
    return None, saw_login_wall


def _handle_extract(yt_dlp_mod, req_id, req, pid):
    url = str(req.get("url") or "").strip()
    if not url:
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": 0,
            "error": "URL must not be blank",
            "error_type": "ValueError",
        }
    if yt_dlp_mod is None:
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": 0,
            "error": "yt_dlp module is not loaded in worker",
            "error_type": "ImportError",
        }

    logger = _StderrLogger()
    opts = _build_ydl_opts(req, logger)
    t0 = time.monotonic()
    try:
        with contextlib.redirect_stdout(sys.stderr):
            with yt_dlp_mod.YoutubeDL(opts) as ydl:
                if _is_tiktok_photo_url(url):
                    gallery, resolved_url = _extract_tiktok_photo_gallery(yt_dlp_mod, ydl, url, opts)
                    extract_ms = int((time.monotonic() - t0) * 1000)
                    if gallery is not None:
                        return {
                            "id": req_id,
                            "ok": True,
                            "pid": pid,
                            "extract_ms": extract_ms,
                            "data": gallery,
                        }
                    return {
                        "id": req_id,
                        "ok": False,
                        "pid": pid,
                        "extract_ms": extract_ms,
                        "error": "TikTok photo extraction requires browser fallback",
                        "error_type": "PhotoExtractionFallbackNeeded",
                        "fallback_platform": "tiktok",
                        "resolved_url": resolved_url,
                        "stderr": "\n".join(logger.errors[-20:]),
                    }

                try:
                    info = ydl.extract_info(url, download=False)
                except Exception as extract_exc:
                    exc_msg = str(extract_exc).strip()
                    # 1. TikTok short links (vt./vm.) redirecting to /photo/ raise Unsupported URL.
                    if _is_tiktok_url_list([url]) and _looks_like_unsupported_url(exc_msg, logger.errors):
                        photo_url = _extract_tiktok_photo_url_from_error(exc_msg, logger.errors)
                        if not photo_url:
                            try:
                                ua = _resolve_ydl_user_agent(yt_dlp_mod, ydl, opts) or "Mozilla/5.0"
                                final_redirect_url, _ = _fetch_html_with_ydl(
                                    yt_dlp_mod,
                                    ydl,
                                    url,
                                    {"User-Agent": ua, "Referer": _TIKTOK_DEFAULT_REFERER},
                                )
                                if _is_tiktok_photo_url(final_redirect_url):
                                    photo_url = final_redirect_url
                            except Exception:
                                pass
                        if photo_url:
                            gallery, resolved_url = _extract_tiktok_photo_gallery(yt_dlp_mod, ydl, photo_url, opts)
                            extract_ms = int((time.monotonic() - t0) * 1000)
                            if gallery is not None:
                                return {
                                    "id": req_id,
                                    "ok": True,
                                    "pid": pid,
                                    "extract_ms": extract_ms,
                                    "data": gallery,
                                }
                            return {
                                "id": req_id,
                                "ok": False,
                                "pid": pid,
                                "extract_ms": extract_ms,
                                "error": "TikTok photo extraction requires browser fallback",
                                "error_type": "PhotoExtractionFallbackNeeded",
                                "fallback_platform": "tiktok",
                                "resolved_url": resolved_url,
                                "stderr": "\n".join(logger.errors[-20:]),
                            }

                    # 2. Instagram /p/ or photo-only /reel/ failing with "No video formats found!".
                    if _is_instagram_url(url) and _extract_instagram_shortcode(url):
                        lower_exc = exc_msg.lower()
                        if (
                            _looks_like_no_video_formats(exc_msg, logger.errors)
                            or _looks_like_unsupported_url(exc_msg, logger.errors)
                            or "login" in lower_exc
                            or "private" in lower_exc
                            or "cookies" in lower_exc
                        ):
                            gallery, saw_login_wall = _extract_instagram_photo_gallery(
                                yt_dlp_mod,
                                ydl,
                                url,
                                opts,
                            )
                            extract_ms = int((time.monotonic() - t0) * 1000)
                            if gallery is not None:
                                return {
                                    "id": req_id,
                                    "ok": True,
                                    "pid": pid,
                                    "extract_ms": extract_ms,
                                    "data": gallery,
                                }
                            return {
                                "id": req_id,
                                "ok": False,
                                "pid": pid,
                                "extract_ms": extract_ms,
                                "error": exc_msg or "Instagram photo extraction requires browser fallback",
                                "error_type": "PhotoExtractionFallbackNeeded",
                                "fallback_platform": "instagram",
                                "resolved_url": url,
                                "login_wall_hint": saw_login_wall,
                                "stderr": "\n".join(logger.errors[-20:]),
                            }
                    raise

                if info is None:
                    raise RuntimeError("yt-dlp returned empty metadata")
                sanitized = ydl.sanitize_info(info)
                fallback_ua = _resolve_ydl_user_agent(yt_dlp_mod, ydl, opts)
                _enrich_info_cookies(
                    sanitized,
                    getattr(ydl, "cookiejar", None),
                    url,
                    opts.get("http_headers"),
                    fallback_ua=fallback_ua,
                )
                _compact_subtitles_payload(sanitized)
        extract_ms = int((time.monotonic() - t0) * 1000)
        return {
            "id": req_id,
            "ok": True,
            "pid": pid,
            "extract_ms": extract_ms,
            "data": sanitized,
        }
    except Exception as exc:
        extract_ms = int((time.monotonic() - t0) * 1000)
        msg = str(exc).strip()
        if not msg and logger.errors:
            msg = logger.errors[-1]
        if not msg:
            msg = type(exc).__name__
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": extract_ms,
            "error": msg,
            "error_type": type(exc).__name__,
            "stderr": "\n".join(logger.errors[-20:]),
        }


_SUBTITLE_EXT_PRIORITY = ("srt", "vtt", "ttml")
_MAX_COMPACT_SUBTITLE_LANGS = 24


def _compact_subtitles_payload(info_dict):
    """Keep a lightweight summary of manual creator `subtitles` while stripping
    massive `automatic_captions` maps so info_json IPC stays fast and compact."""
    if not isinstance(info_dict, dict):
        return

    # Always strip auto-translated captions to avoid bloated payloads (hundreds of languages).
    info_dict.pop("automatic_captions", None)

    raw_subs = info_dict.get("subtitles")
    if isinstance(raw_subs, dict):
        compact_subs = {}
        for raw_lang, raw_tracks in raw_subs.items():
            if len(compact_subs) >= _MAX_COMPACT_SUBTITLE_LANGS:
                break
            if not isinstance(raw_lang, str):
                continue
            lang = raw_lang.strip()
            if not lang or lang.lower() == "live_chat":
                continue
            if not isinstance(raw_tracks, list):
                continue

            best_by_ext = {}
            for track in raw_tracks:
                if not isinstance(track, dict):
                    continue
                track_url = track.get("url")
                if not isinstance(track_url, str):
                    continue
                clean_url = track_url.strip()
                if not (clean_url.startswith("http://") or clean_url.startswith("https://")):
                    continue
                raw_ext = str(track.get("ext") or "").strip().lower()
                if raw_ext not in _SUBTITLE_EXT_PRIORITY:
                    continue
                if raw_ext in best_by_ext:
                    continue
                entry = {
                    "url": clean_url,
                    "ext": raw_ext,
                }
                raw_name = track.get("name")
                if isinstance(raw_name, str) and raw_name.strip():
                    entry["name"] = raw_name.strip()
                best_by_ext[raw_ext] = entry

            if best_by_ext:
                ordered = [
                    best_by_ext[ext]
                    for ext in _SUBTITLE_EXT_PRIORITY
                    if ext in best_by_ext
                ]
                compact_subs[lang] = ordered

        if compact_subs:
            info_dict["subtitles"] = compact_subs
        else:
            info_dict.pop("subtitles", None)

    entries = info_dict.get("entries")
    if isinstance(entries, list):
        for entry in entries:
            if isinstance(entry, dict):
                entry.pop("automatic_captions", None)


_NAVIGATION_ONLY_HEADERS = frozenset({
    "accept",
    "accept-language",
    "accept-encoding",
    "sec-fetch-mode",
    "sec-fetch-dest",
    "sec-fetch-site",
    "sec-fetch-user",
    "upgrade-insecure-requests",
    "cache-control",
})

_STREAM_CHUNK_BYTES = 65536
_STREAM_PROGRESS_INTERVAL_SEC = 0.20


def _sanitize_stream_headers(raw_headers):
    clean = {}
    if isinstance(raw_headers, dict):
        for k, v in raw_headers.items():
            if not isinstance(k, str) or v is None:
                continue
            sk = k.replace("\r", "").replace("\n", "").strip()
            sv = str(v).replace("\r", "").replace("\n", "").strip()
            if not sk or not sv:
                continue
            if sk.lower() in _NAVIGATION_ONLY_HEADERS:
                continue
            clean[sk] = sv
    return clean


def _select_stream_candidates(info_dict, preferred_format_id=None, audio_only=False):
    """Selects direct HTTP(S) media candidates from sanitized yt-dlp info.

    Each tuple is:
      (media_url, headers, expected_size, default_mime, fmt_id, is_explicit_video_only)
    """
    if not isinstance(info_dict, dict):
        return []
    pref_id = str(preferred_format_id or "").strip()
    top_headers = dict(info_dict.get("http_headers") or {})
    formats = info_dict.get("formats")
    ranked = []

    if isinstance(formats, list):
        for idx, fmt in enumerate(formats):
            if not isinstance(fmt, dict):
                continue
            media_url = str(fmt.get("url") or "").strip()
            if not media_url.lower().startswith(("http://", "https://")):
                continue
            protocol = str(fmt.get("protocol") or "").strip().lower()
            if protocol not in ("", "http", "https"):
                continue
            ext = str(fmt.get("ext") or "").strip().lower()
            if ext in ("m3u8", "mpd", "vtt", "srt", "jpg", "jpeg", "png", "webp", "mhtml"):
                continue
            vcodec = str(fmt.get("vcodec") or "").strip().lower()
            acodec = str(fmt.get("acodec") or "").strip().lower()

            if audio_only:
                is_audio_track = (vcodec == "none" and acodec != "none") or ext in ("mp3", "m4a", "aac", "opus", "ogg")
                if not is_audio_track and vcodec != "none":
                    continue
                is_explicit_video_only = False
            else:
                if vcodec == "none":
                    continue
                # Prefer progressive MP4 formats (including TikTok formats where acodec is omitted/None).
                is_explicit_video_only = acodec == "none"

            is_mp4 = ext in ("mp4", "m4v", "mov", "")
            is_preferred_audio = ext in ("m4a", "mp3", "aac", "opus")
            fmt_id = str(fmt.get("format_id") or "").strip()
            matches_preferred = 1 if (pref_id and fmt_id == pref_id) else 0
            try:
                height = int(fmt.get("height") or 0)
            except (TypeError, ValueError):
                height = 0
            try:
                tbr = float(fmt.get("tbr") or fmt.get("abr") or 0.0)
            except (TypeError, ValueError):
                tbr = 0.0
            raw_size = fmt.get("filesize") or fmt.get("filesize_approx")
            try:
                expected_size = int(raw_size) if raw_size is not None else -1
            except (TypeError, ValueError):
                expected_size = -1

            merged_headers = dict(top_headers)
            fmt_headers = fmt.get("http_headers")
            if isinstance(fmt_headers, dict):
                for hk, hv in fmt_headers.items():
                    if hk and hv is not None and str(hv).strip():
                        _set_header_ci(merged_headers, str(hk), str(hv).strip())

            if audio_only:
                score = (
                    matches_preferred,
                    1 if vcodec == "none" else 0,
                    1 if is_preferred_audio else 0,
                    tbr,
                    expected_size,
                    -idx,
                )
                mime_type = (
                    "audio/mpeg" if ext == "mp3"
                    else "audio/mp4" if ext in ("m4a", "aac")
                    else "audio/opus" if ext == "opus"
                    else "audio/mp4"
                )
            else:
                # Always prefer progressive (combined video+audio) formats over explicit video-only
                # formats, even if a preferred video-only format ID was passed on a TikTok task that
                # actually has a combined MP4 stream available.
                score = (
                    0 if is_explicit_video_only else 1,
                    matches_preferred,
                    1 if is_mp4 else 0,
                    height,
                    tbr,
                    expected_size,
                    -idx,
                )
                mime_type = "video/mp4" if is_mp4 else "application/octet-stream"

            ranked.append((score, media_url, merged_headers, expected_size, mime_type, fmt_id, is_explicit_video_only))

    ranked.sort(key=lambda item: item[0], reverse=True)
    candidates = []
    seen_urls = set()
    for _, media_url, headers, expected_size, mime_type, fmt_id, is_explicit_video_only in ranked:
        if media_url in seen_urls:
            continue
        seen_urls.add(media_url)
        candidates.append((media_url, headers, expected_size, mime_type, fmt_id, is_explicit_video_only))

    top_url = str(info_dict.get("url") or "").strip()
    if not candidates and top_url.lower().startswith(("http://", "https://")):
        raw_size = info_dict.get("filesize") or info_dict.get("filesize_approx")
        try:
            expected_size = int(raw_size) if raw_size is not None else -1
        except (TypeError, ValueError):
            expected_size = -1
        candidates.append(
            (
                top_url,
                top_headers,
                expected_size,
                "audio/mp4" if audio_only else "video/mp4",
                str(info_dict.get("format_id") or ""),
                False,
            )
        )

    return candidates


def _build_stream_request(yt_dlp_mod, media_url, headers):
    networking_mod = getattr(yt_dlp_mod, "networking", None)
    net_request_cls = getattr(networking_mod, "Request", None)
    if net_request_cls is not None:
        return net_request_cls(media_url, headers=headers)
    return urllib.request.Request(media_url, headers=headers)


def _safe_unlink(path):
    if not path:
        return
    try:
        if os.path.exists(path):
            os.remove(path)
    except Exception:
        pass


def _stream_single_candidate_to_file(
    yt_dlp_mod,
    ydl,
    req_id,
    media_url,
    raw_headers,
    expected_size,
    default_mime,
    output_path,
    progress_base_bytes=0,
    combined_total_hint=-1,
    emit_final_progress=True,
):
    _safe_unlink(output_path)
    stream_headers = _sanitize_stream_headers(raw_headers)
    stream_headers["Accept"] = "*/*"
    stream_req = _build_stream_request(yt_dlp_mod, media_url, stream_headers)
    resp = ydl.urlopen(stream_req)
    try:
        resp_headers = getattr(resp, "headers", None) or {}
        content_type = ""
        if hasattr(resp_headers, "get"):
            content_type = str(resp_headers.get("Content-Type") or "").strip()
        if "text/html" in content_type.lower():
            raise RuntimeError(f"Unexpected HTML response ({content_type})")

        content_length = -1
        if hasattr(resp_headers, "get"):
            raw_cl = resp_headers.get("Content-Length")
            try:
                if raw_cl is not None:
                    parsed_cl = int(str(raw_cl).strip())
                    if parsed_cl > 0:
                        content_length = parsed_cl
            except (TypeError, ValueError):
                pass

        stream_total = content_length if content_length > 0 else expected_size
        if combined_total_hint > 0:
            reported_total = max(combined_total_hint, progress_base_bytes + max(stream_total, 0))
        elif stream_total > 0:
            reported_total = progress_base_bytes + stream_total
        else:
            reported_total = -1

        resolved_mime = (
            content_type.split(";", 1)[0].strip()
            if content_type
            else default_mime
        ) or default_mime

        downloaded_bytes = 0
        stream_start = time.monotonic()
        last_emit_time = stream_start
        last_emit_bytes = 0
        smoothed_speed = 0.0

        with open(output_path, "wb") as out_file:
            while True:
                chunk = resp.read(_STREAM_CHUNK_BYTES)
                if not chunk:
                    break
                out_file.write(chunk)
                downloaded_bytes += len(chunk)

                now = time.monotonic()
                dt = now - last_emit_time
                if dt >= _STREAM_PROGRESS_INTERVAL_SEC:
                    delta = downloaded_bytes - last_emit_bytes
                    inst_speed = delta / max(dt, 0.001)
                    if smoothed_speed <= 0.0:
                        smoothed_speed = inst_speed
                    else:
                        smoothed_speed = (smoothed_speed * 0.65) + (inst_speed * 0.35)
                    _write_proto(
                        {
                            "id": req_id,
                            "type": "progress",
                            "downloaded_bytes": progress_base_bytes + downloaded_bytes,
                            "total_bytes": reported_total,
                            "speed_bps": int(max(0.0, smoothed_speed)),
                        }
                    )
                    last_emit_time = now
                    last_emit_bytes = downloaded_bytes

            out_file.flush()
            try:
                os.fsync(out_file.fileno())
            except OSError:
                pass

        if downloaded_bytes <= 0:
            raise RuntimeError("Stream worker received 0 bytes")
        if content_length > 0 and downloaded_bytes != content_length:
            raise RuntimeError(
                f"Truncated stream ({downloaded_bytes}/{content_length} bytes)"
            )

        final_total = reported_total if reported_total > 0 else (progress_base_bytes + downloaded_bytes)
        if emit_final_progress:
            total_elapsed = max(time.monotonic() - stream_start, 0.001)
            final_speed = int(max(0.0, downloaded_bytes / total_elapsed))
            _write_proto(
                {
                    "id": req_id,
                    "type": "progress",
                    "downloaded_bytes": progress_base_bytes + downloaded_bytes,
                    "total_bytes": final_total,
                    "speed_bps": final_speed,
                }
            )
        return downloaded_bytes, final_total, resolved_mime
    finally:
        try:
            resp.close()
        except Exception:
            pass


_HTTP_STATUS_RE = re.compile(r"\bHTTP\s+Error\s+(\d{3})\b", re.IGNORECASE)
_URL_IN_ERROR_RE = re.compile(r"https?://[^\s'\"<>]+", re.IGNORECASE)
_DIRECT_CDN_MEDIA_RE = re.compile(
    r"\.(?:mp4|m4v|webm|mov|m4a|mp3|opus|aac|ogg)(?:$|[?#])",
    re.IGNORECASE,
)


def _classify_target_mode(url):
    text = str(url or "").strip()
    lower = text.lower()
    if "/video/tos/" in lower or _DIRECT_CDN_MEDIA_RE.search(text):
        return "directUrl"
    return "sourcePageUrl"


def _has_cookie_in_jar(cookiejar, cookie_name):
    if cookiejar is None or not cookie_name:
        return False
    target = str(cookie_name).strip().lower()
    try:
        for cookie in cookiejar:
            name = str(getattr(cookie, "name", "") or "").strip().lower()
            value = str(getattr(cookie, "value", "") or "").strip()
            if name == target and value:
                return True
    except Exception:
        pass
    return False


def _extract_http_status_from_error(exc, stderr_lines=None):
    for candidate in (exc,):
        code = getattr(candidate, "code", None)
        if isinstance(code, int) and 100 <= code <= 599:
            return code
        exc_info = getattr(candidate, "exc_info", None)
        if isinstance(exc_info, tuple) and len(exc_info) >= 2:
            inner = exc_info[1]
            inner_code = getattr(inner, "code", None) or getattr(inner, "status", None)
            if isinstance(inner_code, int) and 100 <= inner_code <= 599:
                return inner_code
    texts = [str(exc or "")]
    if isinstance(stderr_lines, list):
        texts.extend(str(line or "") for line in stderr_lines[-10:])
    for text in texts:
        match = _HTTP_STATUS_RE.search(text)
        if match:
            try:
                return int(match.group(1))
            except (TypeError, ValueError):
                pass
    return None


def _extract_host_from_error(exc, fallback_url="", stderr_lines=None):
    url_candidates = []
    for obj in (exc,):
        for attr in ("url", "filename"):
            val = getattr(obj, attr, None)
            if isinstance(val, str) and val.strip():
                url_candidates.append(val.strip())
        resp_obj = getattr(obj, "response", None)
        resp_url = getattr(resp_obj, "url", None) if resp_obj is not None else None
        if isinstance(resp_url, str) and resp_url.strip():
            url_candidates.append(resp_url.strip())
        exc_info = getattr(obj, "exc_info", None)
        if isinstance(exc_info, tuple) and len(exc_info) >= 2:
            inner = exc_info[1]
            for attr in ("url", "filename"):
                val = getattr(inner, attr, None)
                if isinstance(val, str) and val.strip():
                    url_candidates.append(val.strip())
            inner_resp = getattr(inner, "response", None)
            inner_resp_url = getattr(inner_resp, "url", None) if inner_resp is not None else None
            if isinstance(inner_resp_url, str) and inner_resp_url.strip():
                url_candidates.append(inner_resp_url.strip())

    for cand in url_candidates:
        host = _extract_host(cand)
        if host:
            return host

    texts = [str(exc or "")]
    if isinstance(stderr_lines, list):
        texts.extend(str(line or "") for line in stderr_lines[-10:])
    for text in texts:
        match = _URL_IN_ERROR_RE.search(text)
        if match:
            host = _extract_host(match.group(0))
            if host:
                return host
    return _extract_host(fallback_url)


def _build_download_format_selector(preferred_format_id, audio_only, allow_video_only=False):
    pref = str(preferred_format_id or "").strip()
    # Keep every selector single-file (no `+` muxing) so yt-dlp never requires FFmpeg.
    if audio_only:
        base = "bestaudio[protocol^=http][ext=m4a]/bestaudio[protocol^=http]/bestaudio"
    elif allow_video_only:
        base = (
            "best[ext=mp4][vcodec!=none][acodec!=none][protocol^=http]/"
            "best[vcodec!=none][acodec!=none][protocol^=http]/"
            "best[vcodec!=none][protocol^=http]/best"
        )
    else:
        base = (
            "best[ext=mp4][vcodec!=none][acodec!=none][protocol^=http]/"
            "best[vcodec!=none][acodec!=none][protocol^=http]/"
            "best[ext=mp4][protocol^=http]/best[protocol^=http]/best"
        )
    if pref and "+" not in pref:
        return f"{pref}/{base}"
    return base


def _resolve_mime_from_ext(ext, audio_only=False):
    clean = str(ext or "").strip().lower().lstrip(".")
    if clean in ("mp4", "m4v", "mov"):
        return "video/mp4"
    if clean == "webm":
        return "audio/webm" if audio_only else "video/webm"
    if clean == "mp3":
        return "audio/mpeg"
    if clean in ("m4a", "aac"):
        return "audio/mp4"
    if clean == "opus":
        return "audio/opus"
    if clean == "ogg":
        return "audio/ogg"
    return "audio/mp4" if audio_only else "video/mp4"


def _move_downloaded_file_to_target(src_path, target_path):
    if not src_path or not os.path.isfile(src_path):
        return False
    if os.path.abspath(src_path) == os.path.abspath(target_path):
        return True
    try:
        os.replace(src_path, target_path)
    except OSError:
        shutil.move(src_path, target_path)
    return os.path.isfile(target_path)


def _handle_download(yt_dlp_mod, req_id, req, pid):
    url = str(req.get("url") or "").strip()
    output_path = str(req.get("output_path") or "").strip()
    preferred_format_id = str(req.get("format_id") or "").strip()
    audio_output_path = str(req.get("audio_output_path") or "").strip()
    preferred_audio_format_id = str(req.get("audio_format_id") or "").strip()
    audio_only = bool(req.get("audio_only", False))

    if not url:
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": 0,
            "error": "URL must not be blank",
            "error_type": "ValueError",
        }
    if not output_path:
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": 0,
            "error": "output_path must not be blank",
            "error_type": "ValueError",
        }
    if yt_dlp_mod is None:
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": 0,
            "error": "yt_dlp module is not loaded in worker",
            "error_type": "ImportError",
        }

    target_mode = _classify_target_mode(url)
    is_tiktok = _is_tiktok_url_list([url])

    # Never download a raw TikTok direct CDN URL in a fresh session without its originating
    # ydl.cookiejar (tt_chain_token / ttwid); callers must pass sourcePageUrl.
    if is_tiktok and target_mode == "directUrl":
        direct_host = _extract_host(url)
        diag = (
            f"[TikTokDownload] worker download rejected targetMode={target_mode} "
            f"formatId={preferred_format_id} hasTtChainToken=False httpStatus=403 host={direct_host}"
        )
        try:
            sys.stderr.write(diag + "\n")
            sys.stderr.flush()
        except Exception:
            pass
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": 0,
            "error": "Refusing direct TikTok CDN URL download without sourcePageUrl session",
            "error_type": "ValueError",
            "stderr": diag,
            "http_status": 403,
            "failed_host": direct_host,
            "has_tt_chain_token": False,
            "target_mode": target_mode,
            "format_id": preferred_format_id or None,
        }

    parent_dir = os.path.dirname(output_path)
    if parent_dir:
        os.makedirs(parent_dir, exist_ok=True)
    if audio_output_path:
        audio_parent = os.path.dirname(audio_output_path)
        if audio_parent:
            os.makedirs(audio_parent, exist_ok=True)

    logger = _StderrLogger()
    opts = _build_ydl_opts(req, logger)
    # Never overwrite yt-dlp's internal TikTok headers/cookies with mismatched WebView headers;
    # only seed cookies cleanly via `cookiefile` and let YoutubeDL preserve its own ydl.cookiejar.
    if is_tiktok:
        opts.pop("http_headers", None)

    opts["noplaylist"] = True
    opts["skip_download"] = False
    opts["overwrites"] = True
    opts["nopart"] = True
    opts["outtmpl"] = output_path.replace("%", "%%")
    opts["format"] = _build_download_format_selector(
        preferred_format_id=preferred_format_id,
        audio_only=audio_only,
        allow_video_only=bool(audio_output_path and not audio_only),
    )
    opts["postprocessors"] = []

    hook_state = {
        "last_emit_time": 0.0,
        "downloaded_bytes": 0,
        "total_bytes": -1,
        "format_id": preferred_format_id,
        "ext": "",
        "vcodec": "",
        "acodec": "",
        "media_url": "",
        "filename": "",
        "info_dict": None,
    }

    def _progress_hook(d):
        if not isinstance(d, dict):
            return
        info = d.get("info_dict")
        if isinstance(info, dict):
            hook_state["info_dict"] = info
            fmt_id_val = str(info.get("format_id") or "").strip()
            if fmt_id_val:
                hook_state["format_id"] = fmt_id_val
            ext_val = str(info.get("ext") or "").strip()
            if ext_val:
                hook_state["ext"] = ext_val
            vcodec_val = str(info.get("vcodec") or "").strip()
            if vcodec_val:
                hook_state["vcodec"] = vcodec_val
            acodec_val = str(info.get("acodec") or "").strip()
            if acodec_val:
                hook_state["acodec"] = acodec_val
            media_url_val = str(info.get("url") or "").strip()
            if media_url_val:
                hook_state["media_url"] = media_url_val

        fn = str(d.get("filename") or "").strip()
        if fn:
            hook_state["filename"] = fn

        status = str(d.get("status") or "").strip().lower()
        try:
            dl_bytes = int(d.get("downloaded_bytes") or 0)
        except (TypeError, ValueError):
            dl_bytes = hook_state["downloaded_bytes"]
        raw_total = d.get("total_bytes")
        if raw_total is None:
            raw_total = d.get("total_bytes_estimate")
        try:
            total_b = int(raw_total) if raw_total is not None else -1
        except (TypeError, ValueError):
            total_b = -1
        try:
            speed_bps = int(max(0.0, float(d.get("speed") or 0.0)))
        except (TypeError, ValueError):
            speed_bps = 0

        hook_state["downloaded_bytes"] = max(0, dl_bytes)
        if total_b > 0:
            hook_state["total_bytes"] = total_b

        now = time.monotonic()
        if status == "downloading":
            if (now - hook_state["last_emit_time"]) >= _STREAM_PROGRESS_INTERVAL_SEC:
                hook_state["last_emit_time"] = now
                _write_proto(
                    {
                        "id": req_id,
                        "type": "progress",
                        "downloaded_bytes": hook_state["downloaded_bytes"],
                        "total_bytes": hook_state["total_bytes"],
                        "speed_bps": speed_bps,
                    }
                )
        elif status == "finished":
            if total_b > 0:
                hook_state["downloaded_bytes"] = max(hook_state["downloaded_bytes"], total_b)
                hook_state["total_bytes"] = max(hook_state["total_bytes"], total_b)
            # Defer final progress emit if paired audio stream still needs to download.
            needs_paired_audio = bool(
                audio_output_path and not audio_only and hook_state["acodec"].lower() == "none"
            )
            if not needs_paired_audio:
                _write_proto(
                    {
                        "id": req_id,
                        "type": "progress",
                        "downloaded_bytes": hook_state["downloaded_bytes"],
                        "total_bytes": hook_state["total_bytes"],
                        "speed_bps": speed_bps,
                    }
                )

    opts["progress_hooks"] = [_progress_hook]

    t0 = time.monotonic()
    last_error = None
    has_tt_chain_token = False
    resolved_format_id = preferred_format_id
    failed_host = _extract_host(url)

    try:
        with contextlib.redirect_stdout(sys.stderr):
            with yt_dlp_mod.YoutubeDL(opts) as ydl:
                if callable(getattr(ydl, "download", None)):
                    _safe_unlink(output_path)
                    _safe_unlink(output_path + ".part")
                    if audio_output_path:
                        _safe_unlink(audio_output_path)
                        _safe_unlink(audio_output_path + ".part")

                    try:
                        ydl.download([url])
                    finally:
                        has_tt_chain_token = _has_cookie_in_jar(
                            getattr(ydl, "cookiejar", None),
                            "tt_chain_token",
                        )
                    resolved_format_id = hook_state["format_id"] or preferred_format_id
                    media_host = _extract_host(hook_state["media_url"]) or _extract_host(url)

                    if not os.path.isfile(output_path):
                        candidates_on_disk = []
                        if hook_state["filename"]:
                            candidates_on_disk.append(hook_state["filename"])
                        if hook_state["ext"]:
                            candidates_on_disk.append(f"{output_path}.{hook_state['ext']}")
                        for cand_path in candidates_on_disk:
                            if _move_downloaded_file_to_target(cand_path, output_path):
                                break

                    if not os.path.isfile(output_path):
                        raise RuntimeError("yt-dlp download completed without writing output file")

                    video_bytes = os.path.getsize(output_path)
                    if video_bytes <= 0:
                        raise RuntimeError("yt-dlp download produced 0 bytes")

                    resolved_mime = _resolve_mime_from_ext(hook_state["ext"], audio_only=audio_only)
                    written_audio_path = None
                    audio_bytes = 0
                    final_total = max(hook_state["total_bytes"], video_bytes)

                    if (
                        audio_output_path
                        and not audio_only
                        and hook_state["acodec"].lower() == "none"
                        and isinstance(hook_state["info_dict"], dict)
                    ):
                        audio_candidates = _select_stream_candidates(
                            hook_state["info_dict"],
                            preferred_format_id=preferred_audio_format_id,
                            audio_only=True,
                        )
                        if audio_candidates:
                            audio_error = None
                            for (
                                a_url,
                                a_headers,
                                a_expected,
                                a_mime,
                                _a_fmt_id,
                                _a_video_only,
                            ) in audio_candidates[:3]:
                                try:
                                    a_hint = (video_bytes + a_expected) if a_expected > 0 else -1
                                    a_bytes, a_total, _ = _stream_single_candidate_to_file(
                                        yt_dlp_mod=yt_dlp_mod,
                                        ydl=ydl,
                                        req_id=req_id,
                                        media_url=a_url,
                                        raw_headers=a_headers,
                                        expected_size=a_expected,
                                        default_mime=a_mime,
                                        output_path=audio_output_path,
                                        progress_base_bytes=video_bytes,
                                        combined_total_hint=a_hint,
                                        emit_final_progress=True,
                                    )
                                    written_audio_path = audio_output_path
                                    audio_bytes = a_bytes
                                    final_total = a_total
                                    audio_error = None
                                    break
                                except Exception as a_exc:
                                    _safe_unlink(audio_output_path)
                                    audio_error = a_exc
                            if audio_error is not None:
                                raise audio_error

                    elapsed_ms = int((time.monotonic() - t0) * 1000)
                    logger.error(
                        f"[TikTokDownload] worker download ok targetMode={target_mode} "
                        f"formatId={resolved_format_id} hasTtChainToken={has_tt_chain_token} "
                        f"httpStatus=200 host={media_host}"
                    )
                    result_payload = {
                        "id": req_id,
                        "ok": True,
                        "pid": pid,
                        "extract_ms": elapsed_ms,
                        "downloaded_bytes": video_bytes + audio_bytes,
                        "total_bytes": final_total,
                        "file_path": output_path,
                        "mime_type": resolved_mime,
                        "format_id": resolved_format_id or None,
                        "has_tt_chain_token": has_tt_chain_token,
                        "target_mode": target_mode,
                        "http_status": 200,
                        "failed_host": media_host or None,
                    }
                    if written_audio_path:
                        result_payload["audio_file_path"] = written_audio_path
                        result_payload["audio_bytes"] = audio_bytes
                    return result_payload

                # Compatibility path for minimal test doubles without YoutubeDL.download():
                # still runs extract_info + urlopen inside the single YoutubeDL session.
                info = ydl.extract_info(url, download=False)
                if info is None:
                    raise RuntimeError("yt-dlp returned empty metadata")
                sanitized = ydl.sanitize_info(info)
                has_tt_chain_token = _has_cookie_in_jar(
                    getattr(ydl, "cookiejar", None),
                    "tt_chain_token",
                )
                fallback_ua = _resolve_ydl_user_agent(yt_dlp_mod, ydl, opts)
                _enrich_info_cookies(
                    sanitized,
                    getattr(ydl, "cookiejar", None),
                    url,
                    opts.get("http_headers"),
                    fallback_ua=fallback_ua,
                )

                candidates = _select_stream_candidates(
                    sanitized,
                    preferred_format_id=preferred_format_id,
                    audio_only=audio_only,
                )
                if not candidates:
                    raise RuntimeError("No downloadable HTTP(S) format found for worker stream")

                audio_candidates = (
                    _select_stream_candidates(
                        sanitized,
                        preferred_format_id=preferred_audio_format_id,
                        audio_only=True,
                    )
                    if (audio_output_path and not audio_only)
                    else []
                )

                for (
                    media_url,
                    raw_headers,
                    expected_size,
                    default_mime,
                    fmt_id,
                    is_explicit_video_only,
                ) in candidates[:5]:
                    _safe_unlink(output_path)
                    if audio_output_path:
                        _safe_unlink(audio_output_path)
                    resolved_format_id = fmt_id or preferred_format_id
                    failed_host = _extract_host(media_url) or _extract_host(url)
                    needs_audio_stream = bool(
                        audio_output_path and is_explicit_video_only and audio_candidates
                    )
                    audio_expected = audio_candidates[0][2] if (needs_audio_stream and audio_candidates[0][2] > 0) else 0
                    combined_hint = (
                        (expected_size + audio_expected)
                        if (needs_audio_stream and expected_size > 0 and audio_expected > 0)
                        else -1
                    )
                    try:
                        video_bytes, video_total, resolved_mime = _stream_single_candidate_to_file(
                            yt_dlp_mod=yt_dlp_mod,
                            ydl=ydl,
                            req_id=req_id,
                            media_url=media_url,
                            raw_headers=raw_headers,
                            expected_size=expected_size,
                            default_mime=default_mime,
                            output_path=output_path,
                            progress_base_bytes=0,
                            combined_total_hint=combined_hint,
                            emit_final_progress=not needs_audio_stream,
                        )

                        written_audio_path = None
                        audio_bytes = 0
                        final_total = video_total

                        if needs_audio_stream:
                            audio_error = None
                            for (
                                a_url,
                                a_headers,
                                a_expected,
                                a_mime,
                                _a_fmt_id,
                                _a_video_only,
                            ) in audio_candidates[:3]:
                                try:
                                    a_hint = (video_bytes + a_expected) if a_expected > 0 else -1
                                    a_bytes, a_total, _ = _stream_single_candidate_to_file(
                                        yt_dlp_mod=yt_dlp_mod,
                                        ydl=ydl,
                                        req_id=req_id,
                                        media_url=a_url,
                                        raw_headers=a_headers,
                                        expected_size=a_expected,
                                        default_mime=a_mime,
                                        output_path=audio_output_path,
                                        progress_base_bytes=video_bytes,
                                        combined_total_hint=a_hint,
                                        emit_final_progress=True,
                                    )
                                    written_audio_path = audio_output_path
                                    audio_bytes = a_bytes
                                    final_total = a_total
                                    audio_error = None
                                    break
                                except Exception as a_exc:
                                    _safe_unlink(audio_output_path)
                                    a_host = _extract_host(a_url)
                                    a_diag = (
                                        f"[TikTokDownload] worker audio candidate fmt={_a_fmt_id} "
                                        f"host={a_host} failed: {type(a_exc).__name__}: {a_exc}"
                                    )
                                    logger.error(a_diag)
                                    audio_error = a_exc
                                    continue
                            if audio_error is not None:
                                raise audio_error

                        elapsed_ms = int((time.monotonic() - t0) * 1000)
                        result_payload = {
                            "id": req_id,
                            "ok": True,
                            "pid": pid,
                            "extract_ms": elapsed_ms,
                            "downloaded_bytes": video_bytes + audio_bytes,
                            "total_bytes": final_total,
                            "file_path": output_path,
                            "mime_type": resolved_mime,
                            "format_id": fmt_id,
                            "has_tt_chain_token": has_tt_chain_token,
                            "target_mode": target_mode,
                            "http_status": 200,
                            "failed_host": failed_host or None,
                        }
                        if written_audio_path:
                            result_payload["audio_file_path"] = written_audio_path
                            result_payload["audio_bytes"] = audio_bytes
                        return result_payload
                    except Exception as candidate_exc:
                        _safe_unlink(output_path)
                        if audio_output_path:
                            _safe_unlink(audio_output_path)
                        try:
                            cand_host = _extract_host(media_url)
                            logger.error(
                                f"[TikTokDownload] worker candidate fmt={fmt_id} host={cand_host} "
                                f"failed: {type(candidate_exc).__name__}: {candidate_exc}"
                            )
                        except Exception:
                            pass
                        last_error = candidate_exc
                        continue

        raise last_error if last_error is not None else RuntimeError("All worker stream candidates failed")
    except Exception as exc:
        _safe_unlink(output_path)
        _safe_unlink(output_path + ".part")
        if audio_output_path:
            _safe_unlink(audio_output_path)
            _safe_unlink(audio_output_path + ".part")
        if hook_state["filename"] and hook_state["filename"] != output_path:
            _safe_unlink(hook_state["filename"])
        extract_ms = int((time.monotonic() - t0) * 1000)
        http_status = _extract_http_status_from_error(exc, logger.errors)
        resolved_host = (
            _extract_host(hook_state["media_url"])
            or _extract_host_from_error(exc, fallback_url=url, stderr_lines=logger.errors)
            or failed_host
        )
        resolved_fmt = hook_state["format_id"] or resolved_format_id
        logger.error(
            f"[TikTokDownload] worker download failed targetMode={target_mode} "
            f"formatId={resolved_fmt} hasTtChainToken={has_tt_chain_token} "
            f"httpStatus={http_status if http_status is not None else -1} host={resolved_host}"
        )
        msg = str(exc).strip()
        if not msg and logger.errors:
            msg = logger.errors[-1]
        if not msg:
            msg = type(exc).__name__
        return {
            "id": req_id,
            "ok": False,
            "pid": pid,
            "extract_ms": extract_ms,
            "error": msg,
            "error_type": type(exc).__name__,
            "stderr": "\n".join(logger.errors[-20:]),
            "http_status": http_status,
            "failed_host": resolved_host or None,
            "has_tt_chain_token": has_tt_chain_token,
            "target_mode": target_mode,
            "format_id": resolved_fmt or None,
        }


def main():
    pid = os.getpid()
    yt_dlp_mod, ytdlp_version, import_error, import_ms = _load_ytdlp_once()

    _write_proto(
        {
            "type": "ready",
            "pid": pid,
            "ytdlp_loaded": yt_dlp_mod is not None,
            "ytdlp_version": ytdlp_version,
            "import_ms": import_ms,
            "import_error": import_error,
        }
    )

    while True:
        raw_line = sys.stdin.readline()
        if not raw_line:
            break
        line = raw_line.strip()
        if not line:
            continue

        req_id = ""
        try:
            req = json.loads(line)
            if not isinstance(req, dict):
                raise ValueError("Request payload must be a JSON object")
            req_id = str(req.get("id") or "")
            action = str(req.get("action") or "").strip().lower()

            if action == "ping":
                _write_proto(
                    {
                        "id": req_id,
                        "ok": True,
                        "pid": pid,
                        "ytdlp_loaded": yt_dlp_mod is not None,
                        "ytdlp_version": ytdlp_version,
                        "extract_ms": 0,
                    }
                )
            elif action == "version":
                if yt_dlp_mod is None or not ytdlp_version:
                    _write_proto(
                        {
                            "id": req_id,
                            "ok": False,
                            "pid": pid,
                            "extract_ms": 0,
                            "error": import_error or "yt_dlp is not installed",
                            "error_type": "ImportError",
                        }
                    )
                else:
                    _write_proto(
                        {
                            "id": req_id,
                            "ok": True,
                            "pid": pid,
                            "version": str(ytdlp_version),
                            "extract_ms": 0,
                        }
                    )
            elif action == "extract":
                response = _handle_extract(yt_dlp_mod, req_id, req, pid)
                _write_proto(response)
            elif action == "download":
                response = _handle_download(yt_dlp_mod, req_id, req, pid)
                _write_proto(response)
            elif action == "shutdown":
                _write_proto({"id": req_id, "ok": True, "pid": pid, "extract_ms": 0})
                break
            else:
                _write_proto(
                    {
                        "id": req_id,
                        "ok": False,
                        "pid": pid,
                        "extract_ms": 0,
                        "error": f"Unknown worker action: {action}",
                        "error_type": "ValueError",
                    }
                )
        except Exception as exc:
            traceback.print_exc(file=sys.stderr)
            _write_proto(
                {
                    "id": req_id,
                    "ok": False,
                    "pid": pid,
                    "extract_ms": 0,
                    "error": f"{type(exc).__name__}: {exc}",
                    "error_type": type(exc).__name__,
                }
            )


if __name__ == "__main__":
    main()
