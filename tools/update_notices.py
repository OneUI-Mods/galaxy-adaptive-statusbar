#!/usr/bin/env python3
"""解決済みの配布依存と確認済みの台帳から、同梱する帰属表示を生成する。"""
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets"
LEGAL = ASSETS / "legal"
OUTPUT = LEGAL / "THIRD-PARTY-NOTICES.txt"


def render(rows):
    items = json.loads((LEGAL / "libraries.json").read_text())
    components = {
        item["id"] + ":" + item["version"]: item for item in items if ":" in item["id"]
    }
    if set(rows) != components.keys():
        raise SystemExit("配布依存と libraries.json が一致しません。")
    lines = [
        "Galaxy Adaptive Bar — Open-source notices",
        "",
        "Runtime components and their bundled license files",
        "Copyright belongs to the respective authors, including Google / The Android Open",
        "Source Project, JetBrains, the Guava authors and other contributors.",
        "",
    ]
    for coordinate in sorted(components):
        item = components[coordinate]
        lines.append(coordinate)
        license_name = item["license"].replace("Apache License 2.0", "Apache-2.0")
        lines.append(f'  {license_name}  ·  {item["asset"]}')
        notice = item.get("notice", "")
        if notice.startswith("legal/"):
            notice = (ASSETS / notice).read_text()
        # 共通の帰属文と座標は上記にまとめ、固有の著作者表示と配布元だけを追記する。
        for line in notice.splitlines():
            if line and line != coordinate and not line.startswith("Copyright belongs to the respective authors"):
                lines.append("  " + line)
    for item in items:
        if item.get("reference"):
            lines.extend(["", (ASSETS / item["notice"]).read_text().strip()])
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="書き換えずに差分を検出する")
    args = parser.parse_args()
    rows = (ROOT / "app/build/runtime-dependencies.txt").read_text().splitlines()
    notices = render(rows)
    if args.check:
        if notices != OUTPUT.read_text():
            raise SystemExit("THIRD-PARTY-NOTICES.txt を再生成してください。")
    else:
        OUTPUT.write_text(notices)


if __name__ == "__main__":
    main()
