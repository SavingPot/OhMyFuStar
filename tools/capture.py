"""mitmproxy addon: log fustar-related traffic, save text bodies.

Usage:
    mitmproxy -s tools/capture.py --listen-port 8080
    # or: mitmdump -s tools/capture.py --listen-port 8080 -w work/flows.mitm

Bodies go to work/capture/<timestamp>-<host>-<path>.{json,html,txt}
Only hosts related to the app are kept; everything else just shows in the log.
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
    if not any(k in ct for k in ("json", "html", "javascript", "text/plain", "xml")):
        return
    safe = re.sub(r"[^A-Za-z0-9._-]+", "_", host + urlparse(flow.request.pretty_url).path)[:120]
    name = f"{int(time.time() * 1000)}-{safe}.{_ext_for(ct)}"
    with open(os.path.join(OUT_DIR, name), "wb") as fh:
        fh.write(flow.response.content)
    print(f"    saved work/capture/{name}")