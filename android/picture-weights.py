#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""Pack the desktop LiveActionSR constants for the picture engine: little-endian floats, pass by pass."""
import re, struct, sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
out = Path(sys.argv[1])
out.mkdir(parents=True, exist_ok=True)
for header, name, groups in (("liveaction_weights.h", "balanced", 4), ("liveaction_quality.h", "quality", 8)):
    text = re.sub(r"/\*.*?\*/", "", (root / "modules/video_output" / header).read_text(), flags=re.S)
    passes = [[float(v) for v in re.findall(r"(-?\d[\d.]*e[+-]\d+)f", block)] for block in re.findall(r"\{(.*?)\}", text, flags=re.S)]
    stride = 1 + groups * 36
    expected = [groups * 10] + [stride * groups] * 5 + [stride]
    if [len(p) for p in passes] != [n * 4 for n in expected]:
        sys.exit(f"Unexpected layout in {header}")
    data = b"".join(struct.pack(f"<{len(p)}f", *p) for p in passes)
    (out / f"{name}.bin").write_bytes(data)

notice = []
for title, path in (("LiveActionSR", root / "extras/dvd-sr/LICENSE.LiveActionSR"),
                    ("AMD FidelityFX Super Resolution 1.0 and Snapdragon Game Super Resolution 1", root / "android/tv/picture-licenses.txt")):
    notice.append(f"{title}\n\n{path.read_text().strip()}\n")
(out / "picture-NOTICE.txt").write_text("\n\n".join(notice))
