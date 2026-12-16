#!/usr/bin/env python3
"""Probe the workbench token: is the getOauthCodeNew URL still able to mint
a jwglxt session?

Each run appends one line to work/token-probe.log:
    <iso time>  ok|expired|error  <http status>  <elapsed ms>  <final path>

Usage:
    python3 tools/token_probe.py             # single probe (cron/systemd friendly)
    python3 tools/token_probe.py --loop      # keep running, default every hour
    python3 tools/token_probe.py --loop --interval 600

Exit codes: 0 = token valid, 2 = expired, 1 = error.
Do not log the full URL: it contains the token.
"""
import argparse
import os
import sys
import time
from datetime import datetime

import requests

from fetch_kb import UA, find_oauth_url

LOG = "work/token-probe.log"
LOGIN_MARKERS = ("login_slogin", "auth_wapLogin", "login")


def probe(url: str) -> tuple[str, int, int, str]:
    start = time.time()
    try:
        r = requests.get(url, timeout=25, allow_redirects=True, headers={"User-Agent": UA})
    except requests.RequestException as exc:
        return "error", 0, int((time.time() - start) * 1000), type(exc).__name__

    elapsed = int((time.time() - start) * 1000)
    path = "/".join(r.url.split("/")[3:])[:100]
    if "xskbcxMobile_cxTimeTableIndex" in r.url:
        return "ok", r.status_code, elapsed, path
    if any(m in r.url for m in LOGIN_MARKERS) or "login" in r.text[:2000].lower():
        return "expired", r.status_code, elapsed, path
    return "unknown", r.status_code, elapsed, path


def log_line(state: str, status: int, elapsed: int, detail: str) -> None:
    os.makedirs(os.path.dirname(LOG), exist_ok=True)
    line = f"{datetime.now().astimezone().isoformat(timespec='seconds')}  {state:<7} {status:>3}  {elapsed:>5}ms  {detail}"
    with open(LOG, "a", encoding="utf-8") as fh:
        fh.write(line + "\n")
    print(line)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--loop", action="store_true", help="probe forever")
    ap.add_argument("--interval", type=int, default=3600, help="seconds between probes in loop mode")
    args = ap.parse_args()

    url = find_oauth_url()
    if not url:
        print("no appId=37 getOauthCodeNew URL found; open 课表 in the app once")
        return 1

    while True:
        state, status, elapsed, detail = probe(url)
        log_line(state, status, elapsed, detail)
        if not args.loop:
            return 0 if state == "ok" else 2 if state == "expired" else 1
        try:
            time.sleep(args.interval)
        except KeyboardInterrupt:
            return 0


if __name__ == "__main__":
    sys.exit(main())