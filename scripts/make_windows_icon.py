#!/usr/bin/env python3
"""Build a PNG-compressed Windows .ico from the Android launcher icon.

Windows Vista+ accepts PNG-encoded ICO entries, so no image library is needed.
Source: app/src/main/res/mipmap-xxxhdpi/ic_launcher.png (192x192, from the AntiGem fork).
"""
from pathlib import Path
import struct
import sys

root = Path(__file__).resolve().parent.parent
source = root / "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png"
target = root / "desktop/desktopApp/resources/windows/antigem.ico"

png = source.read_bytes()
if png[:8] != b"\x89PNG\r\n\x1a\n":
    sys.exit(f"Not a PNG: {source}")
width, height = struct.unpack(">II", png[16:24])
if not (1 <= width <= 256 and 1 <= height <= 256):
    sys.exit(f"Unsupported icon size {width}x{height} (must be <= 256)")

# ICONDIR: reserved=0, type=1 (icon), count=1
header = struct.pack("<HHH", 0, 1, 1)
# ICONDIRENTRY: width, height, colors, reserved, planes, bpp, bytes-in-res, offset
entry = struct.pack(
    "<BBBBHHII",
    width if width < 256 else 0,
    height if height < 256 else 0,
    0, 0, 1, 32, len(png), 6 + 16,
)
target.parent.mkdir(parents=True, exist_ok=True)
target.write_bytes(header + entry + png)
print(f"Wrote {target} ({width}x{height}, {len(png)} bytes)")
