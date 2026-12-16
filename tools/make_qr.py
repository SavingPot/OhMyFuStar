#!/usr/bin/env python3
"""Generate a QR code for the newest workbench OAuth URL (appId=37).

Usage:
    python3 tools/make_qr.py

The QR contains the workbench token: keep it on screen, do not screenshot
or share it.
"""
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch_kb import find_oauth_url  # noqa: E402


def main() -> None:
    url = find_oauth_url()
    if not url:
        sys.exit(
            "没有找到换票 URL：先在手机上打开一次「个人课表查询」，再运行本脚本"
        )
    try:
        import qrcode
    except ImportError:
        sys.exit(
            "缺少 qrcode，用项目虚拟环境运行：\n"
            "  .venv-tools/bin/python tools/make_qr.py"
        )

    os.makedirs("out", exist_ok=True)
    path = os.path.abspath(os.path.join("out", "token-qr.png"))
    code = qrcode.QRCode(box_size=12, border=4)
    code.add_data(url)
    code.make()
    code.make_image().save(path)

    print(f"二维码已生成：{path}")
    print("用 App 扫码导入；二维码含 token，勿截图外传。")

    for opener in ("xdg-open", "open"):
        try:
            subprocess.Popen(
                [opener, path],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            break
        except FileNotFoundError:
            continue


if __name__ == "__main__":
    main()