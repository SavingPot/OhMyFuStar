"""mitmproxy addon: save fustar-related traffic with full request context.

Usage:
    mitmdump -s tools/capture.py --listen-port 8080 -w work/flows.mitm

For each matching response, writes:
    work/capture/<ts>-<host>-<path>.meta.json   request/response metadata
    work/capture/<ts>-<host>-<path>.<ext>       response body

Only hosts related to the app are captured; note the capture contains the
account's cookies and tokens, so work/ stays git-ignored.
"""
import json
import os
import re
import time
from urllib.parse import urlparse

from mitmproxy import http

WANTED = re.compile(r"(fjnu\.edu\.cn|systoon\.com|zhengtoon\.com|toon\.)", re.I)
OUT_DIR = os.path.join("work", "capture")
os.makedirs(OUT_DIR, exist_ok=True)


def _ext_for(content_type: str) -> str:
    if "json" in content_type:
        return "json"
    if "html" in content_type:
        return "html"
    if "javascript" in content_type:
        return "js"
    return "txt"


def response(flow: http.HTTPFlow) -> None:
    host = flow.request.pretty_host
    if not WANTED.search(host):
        return
    print(f"[{time.strftime('%H:%M:%S')}] {flow.request.method} {flow.request.pretty_url} -> {flow.response.status_code}")

    ct = flow.response.headers.get("content-type", "")
    ts = int(time.time() * 1000)
    safe = re.sub(r"[^A-Za-z0-9._-]+", "_", host + urlparse(flow.request.pretty_url).path)[:110]
    stem = os.path.join(OUT_DIR, f"{ts}-{safe}")

    meta = {
        "method": flow.request.method,
        "url": flow.request.pretty_url,
        "request_headers": dict(flow.request.headers),
        "request_body": flow.request.get_text(strict=False)[:20000],
        "status": flow.response.status_code,
        "response_headers": dict(flow.response.headers),
    }
    with open(stem + ".meta.json", "w", encoding="utf-8") as fh:
        json.dump(meta, fh, ensure_ascii=False, indent=1)

    if any(k in ct for k in ("json", "html", "javascript", "text/plain", "xml")):
        ext = _ext_for(ct)
        with open(f"{stem}.{ext}", "wb") as fh:
            fh.write(flow.response.content)
        print(f"    saved {os.path.basename(stem)}.{{meta.json,{ext}}}")