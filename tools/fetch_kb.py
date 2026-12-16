#!/usr/bin/env python3
"""Fetch the personal timetable from jwglxt and export JSON + ICS.

Auth (in order of preference):
  1. --oauth-url / the newest appId=37 getOauthCodeNew URL found in
     work/logcat.txt or work/capture/*.meta.json -> mints a fresh session,
     same as the official app does. This is the auto-renewal path.
  2. --jsessionid, or the newest captured jwglxt session from work/capture/.

The workbench token inside the OAuth URL lives much longer than JSESSIONID.
When it finally expires, open 个人课表查询 in the app once and rerun.

Usage:
    python3 tools/fetch_kb.py
    python3 tools/fetch_kb.py --xnm 2026 --xqm 3 --week 16
    python3 tools/fetch_kb.py --jsessionid 3FB0...
"""
import argparse
import glob
import json
import os
import re
import sys
import time as time_mod
from datetime import date, datetime, time, timedelta, timezone
from zoneinfo import ZoneInfo

import requests

ENDPOINT = "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html"
OAUTH_RE = re.compile(
    r"https://org\.app\.fjnu\.edu\.cn/workbench/member/app/getOauthCodeNew\?[^\s\"'<>]+"
)
TZ = ZoneInfo("Asia/Shanghai")
WEEKDAY_CN = ["", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"]
UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

PERIODS = {
    "1": ("08:20", "09:05"), "2": ("09:15", "10:00"),
    "3": ("10:20", "11:05"), "4": ("11:15", "12:00"),
    "5": ("14:00", "14:45"), "6": ("14:55", "15:40"),
    "7": ("15:50", "16:35"), "8": ("16:45", "17:30"),
    "9": ("18:30", "19:15"), "10": ("19:25", "20:10"),
    "11": ("20:20", "21:05"), "12": ("21:15", "22:00"),
}


def find_oauth_url() -> str | None:
    def app37(url: str) -> bool:
        return "appId=37" in url

    # A logcat that is currently being written is the freshest source: the URL
    # is logged every time the app opens the timetable page.
    logcat = "work/logcat.txt"
    if os.path.exists(logcat) and time_mod.time() - os.path.getmtime(logcat) < 900:
        urls = [u for u in OAUTH_RE.findall(open(logcat, errors="ignore").read()) if app37(u)]
        if urls:
            return urls[-1]

    # Otherwise the newest captured flow wins.
    metas = sorted(glob.glob("work/capture/*.meta.json"), key=os.path.getmtime, reverse=True)
    for path in metas:
        try:
            url = json.load(open(path)).get("url", "")
        except (json.JSONDecodeError, OSError):
            continue
        if "getOauthCodeNew" in url and app37(url):
            return url

    if os.path.exists("work/oauth37.txt"):
        url = open("work/oauth37.txt").read().strip()
        if app37(url):
            return url
    return None


def find_jsessionid() -> str | None:
    metas = sorted(glob.glob("work/capture/*xskbcx*.meta.json"), key=os.path.getmtime)
    if not metas:
        return None
    headers = json.load(open(metas[-1]))["request_headers"]
    raw = next((v for k, v in headers.items() if k.lower() == "cookie"), "")
    m = re.search(r"JSESSIONID=([^;,\s]+)", raw)
    return m.group(1) if m else None


def session_from_oauth(url: str) -> requests.Session:
    s = requests.Session()
    s.headers.update({"User-Agent": UA})
    r = s.get(url, timeout=20)
    if "jwglxt" not in r.url or "login" in r.url:
        sys.exit("workbench token expired: open 个人课表查询 in the app once, then rerun")
    return s


def session_from_cookie(jsessionid: str) -> requests.Session:
    s = requests.Session()
    s.headers.update({"User-Agent": UA, "Cookie": f"JSESSIONID={jsessionid}"})
    return s


def fetch(s: requests.Session, xnm: str, xqm: str, week: int) -> dict:
    r = s.post(
        ENDPOINT,
        data={"xnm": xnm, "xqm": xqm, "kblx": "1", "doType": "app", "zs": week},
        timeout=20,
    )
    text = r.text
    if text.lstrip().startswith("<"):
        sys.exit("session expired (got HTML); reopen 课表 in the app or refresh the OAuth URL")
    data = json.loads(text)
    if not data.get("xsxx"):
        sys.exit(f"unexpected response: {text[:200]}")
    return data


def parse_weeks(zcd: str) -> list[int]:
    weeks: set[int] = set()
    for token in re.split(r"[,，、]", zcd.replace("周", "")):
        token = token.strip()
        m = re.fullmatch(r"(\d+)-(\d+)([单双])?", token)
        if m:
            a, b, parity = int(m.group(1)), int(m.group(2)), m.group(3)
            for w in range(a, b + 1):
                if parity == "单" and w % 2 == 0:
                    continue
                if parity == "双" and w % 2 == 1:
                    continue
                weeks.add(w)
            continue
        m = re.fullmatch(r"(\d+)([单双])?", token)
        if m:
            weeks.add(int(m.group(1)))
    return sorted(weeks)


def period_times(jcs: str) -> tuple[str, str]:
    a, _, b = jcs.partition("-")
    return PERIODS.get(a, ("08:20", "09:05"))[0], PERIODS.get(b or a, ("09:05", "10:00"))[1]


def build_events(data: dict, week: int) -> list[dict]:
    monday = date.fromisoformat(data["rqazcList"][0]["rq"]) - timedelta(weeks=week - 1)
    events = []
    for c in data.get("kbList") or []:
        try:
            weekday = int(c["xqj"])
            start_hm, end_hm = period_times(c["jcs"])
            start_time = time.fromisoformat(start_hm)
            end_time = time.fromisoformat(end_hm)
        except (KeyError, ValueError):
            continue
        for w in parse_weeks(c.get("zcd", "")):
            day = monday + timedelta(weeks=w - 1, days=weekday - 1)
            events.append({
                "summary": c.get("kcmc", ""),
                "location": c.get("cdmc", ""),
                "teacher": c.get("xm", ""),
                "class": c.get("jxbmc", ""),
                "weeks": c.get("zcd", ""),
                "start": datetime.combine(day, start_time, TZ),
                "end": datetime.combine(day, end_time, TZ),
            })
    return sorted(events, key=lambda e: e["start"])


def write_ics(events: list[dict], path: str) -> None:
    lines = [
        "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//OhMyFuStar//Timetable//CN",
        "CALSCALE:GREGORIAN", "METHOD:PUBLISH", "X-WR-CALNAME:福star 课表",
        "X-WR-TIMEZONE:Asia/Shanghai",
    ]
    for i, e in enumerate(events, 1):
        dtstart = e["start"].astimezone(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        dtend = e["end"].astimezone(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        desc = f"教师: {e['teacher']}\\n班级: {e['class']}\\n周次: {e['weeks']}"
        lines += [
            "BEGIN:VEVENT",
            f"UID:ohmyfustar-{e['start']:%Y%m%d}-{i}@local",
            f"DTSTAMP:{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}",
            f"DTSTART:{dtstart}", f"DTEND:{dtend}",
            f"SUMMARY:{e['summary']}",
            f"LOCATION:{e['location']}",
            f"DESCRIPTION:{desc}",
            "END:VEVENT",
        ]
    lines.append("END:VCALENDAR")
    with open(path, "w", encoding="utf-8", newline="\r\n") as fh:
        fh.write("\n".join(lines) + "\n")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--xnm", default="2026", help="学年，如 2026 表示 2026-2027")
    ap.add_argument("--xqm", default="3", help="3=第1学期, 12=第2学期, 16=第3学期")
    ap.add_argument("--week", type=int, default=16, help="当前周次，用于反推第 1 周周一")
    ap.add_argument("--oauth-url", help="指定 getOauthCodeNew 的完整 URL（自动续期）")
    ap.add_argument("--jsessionid", help="手动指定 JSESSIONID")
    ap.add_argument("--outdir", default="out")
    args = ap.parse_args()

    if args.jsessionid:
        s, mode = session_from_cookie(args.jsessionid), "captured JSESSIONID"
    else:
        url = args.oauth_url or find_oauth_url()
        if not url:
            sid = find_jsessionid()
            if not sid:
                sys.exit("no session or OAuth URL found; open 课表 in the app once")
            s, mode = session_from_cookie(sid), "captured JSESSIONID"
        else:
            s, mode = session_from_oauth(url), "workbench OAuth refresh"

    data = fetch(s, args.xnm, args.xqm, args.week)
    events = build_events(data, args.week)

    os.makedirs(args.outdir, exist_ok=True)
    stem = os.path.join(args.outdir, f"timetable-{args.xnm}-{args.xqm}")
    json.dump(data, open(stem + ".json", "w"), ensure_ascii=False, indent=1)
    write_ics(events, stem + ".ics")

    xs = data["xsxx"]
    print(f"auth: {mode}")
    print(f"{xs.get('XNMC')} 第{xs.get('XQMMC')}学期  {xs.get('XM')}  {xs.get('BJMC')}")
    print(f"courses: {len(data.get('kbList') or [])}, events: {len(events)}")
    for c in data.get("kbList") or []:
        print(f"  {WEEKDAY_CN[int(c['xqj'])]} {c.get('jc', ''):<6} {c.get('kcmc', ''):<14} "
              f"{c.get('zcd', ''):<20} {c.get('cdmc', '')}")
    print(f"\n-> {stem}.json\n-> {stem}.ics")


if __name__ == "__main__":
    main()