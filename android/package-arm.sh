#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Combine verified TV packages from the same build, without mixing revisions.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$PWD/.work/jdk}"
export PATH="$JAVA_HOME/bin:${ANDROID_HOME:-$PWD/.work/sdk}/build-tools/35.0.0:$PATH"
tmp=$(mktemp -d .work/tv/arm.XXXXXXXX)
trap 'rm -r -- "$tmp"' EXIT
cert() { apksigner verify --print-certs "$1" | grep '^Signer #1 certificate SHA-256 digest:'; }
first=.work/tv/VLCCraft-armeabi-v7a.apk
second=.work/tv/VLCCraft-arm64-v8a.apk
signer=$(cert "$first")
[[ -n $signer && $signer == "$(cert "$second")" ]] || exit 1
python3 - "$tmp/arm.apk" "$first" "$second" <<'PY'
from zipfile import ZipFile
import sys
def common(z):
    return {p:z.read(p) for p in z.namelist() if not p.startswith(('lib/','META-INF/'))}
with ZipFile(sys.argv[2]) as a, ZipFile(sys.argv[3]) as b, ZipFile(sys.argv[1],'w') as out:
    if common(a) != common(b):
        sys.exit('ARM packages differ in code or resources. Rebuild both.')
    for n in common(a):
        out.writestr(a.getinfo(n),a.read(n))
    for z, abi in [(a,'armeabi-v7a'),(b,'arm64-v8a')]:
        for p in z.namelist():
            if p.startswith('lib/'):
                if not p.startswith('lib/'+abi+'/'):
                    sys.exit('Wrong native library directory')
                out.writestr(z.getinfo(p),z.read(p))
PY
zipalign -f -P 16 4 "$tmp/arm.apk" "$tmp/aligned.apk"
./sign-test.sh "$tmp/aligned.apk" "$tmp/test.apk"
[[ $signer == "$(cert "$tmp/test.apk")" ]] || exit 1
zipalign -c -P 16 4 "$tmp/test.apk"
python3 check-compat.py --arm-apk "$tmp/test.apk"
mv "$tmp/test.apk" .work/tv/VLCCraft-Android-TV.apk
