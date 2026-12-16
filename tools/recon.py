#!/usr/bin/env python3
"""Static recon for a packed hybrid APK: manifest, dex stats, keyword scan.

Usage: python3 tools/recon.py [apk_path]
"""
import logging
import re
import struct
import sys
import zipfile

logging.disable(logging.CRITICAL)

from lxml import etree
from androguard.core.apk import APK
from androguard.core.dex import DEX

APK_PATH = sys.argv[1] if len(sys.argv) > 1 else "work/fustar.apk"
CN_KEYS = ["课表", "课程", "周次", "节次", "教学楼", "调课", "排课", "学期"]
EN_KEYS = ["timetable", "schedule", "curriculum", "course", "kebiao", "kcb"]


def main() -> None:
    apk = APK(APK_PATH)
    print("== APK ==")
    print("package:", apk.get_package())
    print("version:", apk.get_androidversion_name(), apk.get_androidversion_code())
    print("sdk:", apk.get_min_sdk_version(), "->", apk.get_target_sdk_version())
    print("main activity:", apk.get_main_activity())
    print("activities:", len(apk.get_activities()))

    xml = apk.get_android_manifest_xml()
    with open("notes/AndroidManifest.xml", "w") as fh:
        fh.write(etree.tostring(xml, pretty_print=True, encoding="unicode"))
    print("manifest -> notes/AndroidManifest.xml")

    zf = zipfile.ZipFile(APK_PATH)
    dex_names = [n for n in zf.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
    print("\n== DEX ==")
    for name in dex_names:
        raw = zf.read(name)
        d = DEX(raw)
        classes = len(list(d.get_classes()))
        print(f"{name}: {len(raw):,} bytes, {classes} classes, "
              f"{len(list(d.get_methods()))} methods, {len(list(d.get_strings()))} strings")
        if len(raw) > 10_000_000 and classes < 100:
            print("  !! large dex with almost no classes -> packed/encrypted payload")

    print("\n== keyword scan: dex strings ==")
    for name in dex_names:
        d = DEX(zf.read(name))
        for s in d.get_strings():
            if 0 < len(s) <= 200 and (
                any(k in s for k in CN_KEYS) or any(k in s.lower() for k in EN_KEYS)
            ):
                print(f"[{name}] {s}")

    print("\n== keyword scan: resources.arsc (utf-8 + utf-16le) ==")
    arsc = apk.get_file("resources.arsc")
    for k in CN_KEYS:
        for enc in ("utf-8", "utf-16le"):
            if k.encode(enc) in arsc:
                print(f"hit: {k} ({enc})")

    print("\n== dex header sanity ==")
    raw = zf.read(dex_names[0])
    print("file size:", len(raw), "| header file_size:", struct.unpack_from("<I", raw, 32)[0])


if __name__ == "__main__":
    main()