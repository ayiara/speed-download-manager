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
