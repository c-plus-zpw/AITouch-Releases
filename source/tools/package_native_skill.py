#!/usr/bin/env python3
"""Build the minimized aitouch skill package from the native helpers."""
from __future__ import annotations

import hashlib
import shutil
import stat
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "skill" / "aitouch-skill"
DIST = ROOT / "dist"
VERSION = "v47"

FILES = [
    ("SKILL.md", "SKILL.md", 0o644),
    ("aitouch", "aitouch", 0o755),
    ("aitouch-x86_64", "aitouch-x86_64", 0o755),
    ("aitouch-aarch64", "aitouch-aarch64", 0o755),
]


def digest(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def main() -> int:
    DIST.mkdir(parents=True, exist_ok=True)
    for local, _, _ in FILES:
        p = SRC / local
        if not p.is_file():
            print(f"missing: {p}", file=sys.stderr)
            return 1

    zip_path = DIST / f"aitouch-skill-{VERSION}.zip"
    txt_path = DIST / f"aitouch-skill-{VERSION}.txt"
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for local, arcname, mode in FILES:
            path = SRC / local
            zi = zipfile.ZipInfo(f"skills/aitouch/{arcname}", date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = (stat.S_IFREG | mode) << 16
            zi.create_system = 3
            z.writestr(zi, path.read_bytes())
    shutil.copyfile(zip_path, txt_path)

    print(f"zip: {zip_path} {zip_path.stat().st_size} bytes sha256={digest(zip_path)}")
    print(f"txt: {txt_path} {txt_path.stat().st_size} bytes sha256={digest(txt_path)}")
    for local, arcname, _ in FILES:
        p = SRC / local
        print(f"{arcname}: {p.stat().st_size} bytes sha256={digest(p)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
