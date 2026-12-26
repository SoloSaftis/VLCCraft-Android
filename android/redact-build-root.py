"""Replace absolute source prefixes in ELF data strings without moving offsets."""
import os
from pathlib import Path
import re
import subprocess
import sys

path = Path(sys.argv[1])
data = path.read_bytes()
sections = subprocess.check_output(['readelf', '-SW', path], text=True)
sections = re.findall(r'\s\.(?:rodata|data)\s+PROGBITS\s+\w+\s+(\w+)\s+(\w+)', sections)
root = os.getcwdb() + b'/'
if len(root) < 9 or not Path('src/libvlc.h').exists():
    sys.exit('Run from a VLC checkout')
# A worktree can borrow the contrib libraries of the main checkout.
roots = {root} | {os.fsencode(p.resolve().parents[1]) + b'/'
                  for p in Path('contrib').glob('*-linux-android*') if p.is_symlink()}
clean = data
for offset, size in sections:
    start = int(offset, 16)
    end = start + int(size, 16)
    for prefix in sorted(roots, key=len, reverse=True):
        clean = clean[:start] + clean[start:end].replace(prefix, b'/src/'.ljust(len(prefix), b'/')) + clean[end:]
if os.fsencode(Path.home()) + b'/' in clean or os.getcwdb() in clean:
    sys.exit('Unrecognized build path outside the permitted string replacements')
if clean != data:
    path.write_bytes(clean)
