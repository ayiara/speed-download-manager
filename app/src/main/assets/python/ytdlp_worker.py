#!/usr/bin/env python3
"""Persistent on-demand yt-dlp worker for Speed Download Manager.

Imports yt_dlp once at startup, reads newline-delimited JSON requests from stdin,
executes yt_dlp.YoutubeDL.extract_info(..., download=False) in-process, and writes
a single JSON response line per request to stdout. All yt-dlp/stray logs are routed
strictly to stderr so the stdout JSON protocol stays uncorrupted.
"""

import contextlib
import json
import math
import os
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
        for fallback_url in ("https://www.tiktok.com/", "https://m.tiktok.com/", "https://api.tiktokv.com/"):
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
                jar_sources.append(f"{c_name}={c_value}")
    except TypeError:
        pass

    return _merge_cookie_strings(*jar_sources)


def _enrich_info_cookies(info_dict, cookiejar, req_url, user_headers):
    if not isinstance(info_dict, dict):
        return

    user_cookie = _get_header_ci(user_headers, "Cookie")
    webpage_url = info_dict.get("webpage_url")
    original_url = info_dict.get("original_url")
    top_url = info_dict.get("url")
    base_candidate_urls = [webpage_url, original_url, req_url, top_url]
    formats = info_dict.get("formats")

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
            for header_name in ("User-Agent", "Referer"):
                if _get_header_ci(fmt_headers, header_name) is not None:
                    continue
                inherited_value = _get_header_ci(info_headers, header_name)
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
                _enrich_info_cookies(entry, cookiejar, req_url, user_headers)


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
                info = ydl.extract_info(url, download=False)
                if info is None:
                    raise RuntimeError("yt-dlp returned empty metadata")
                sanitized = ydl.sanitize_info(info)
                _enrich_info_cookies(
                    sanitized,
                    getattr(ydl, "cookiejar", None),
                    url,
                    opts.get("http_headers"),
                )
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
