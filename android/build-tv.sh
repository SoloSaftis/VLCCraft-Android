#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$PWD/.work/jdk}"
sdk="${ANDROID_HOME:-$PWD/.work/sdk}"
export PATH="$JAVA_HOME/bin:$sdk/build-tools/35.0.0:$PATH"
platform="$sdk/platforms/android-35/android.jar"
abis=(arm64-v8a armeabi-v7a)
case ${1:-} in
    --emulator) abis=(x86_64) ;;
    arm64-v8a|armeabi-v7a|x86_64) abis=("$1") ;;
esac
adapter=tv/standard/DiscActivity.java
dvd_adapter=tv/standard/DvdActivity.java
vendor=
jars=()
classpath="$platform"
out=.work/tv
if [[ -n ${VLCCRAFT_BD_SDK:-} && -n ${VLCCRAFT_DVD_SDK:-} ]]; then
    echo "Select one vendor SDK per build" >&2
    exit 2
fi
if [[ -n ${VLCCRAFT_DVD_SDK:-} ]]; then
    vendor=$(realpath "$VLCCRAFT_DVD_SDK")
    dvd_adapter="$vendor/DvdActivity.java"
elif [[ -n ${VLCCRAFT_BD_SDK:-} ]]; then
    vendor=$(realpath "$VLCCRAFT_BD_SDK")
    adapter="$vendor/DiscActivity.java"
fi
if [[ -n $vendor ]]; then
    [[ -f $adapter && -f $dvd_adapter ]] || { echo "Missing disc SDK adapter source" >&2; exit 1; }
    out=.work/tv-sdk
    shopt -s nullglob
    for jarfile in "$vendor"/libs/*.jar; do
        jars+=("$jarfile")
        classpath+=":$jarfile"
    done
    shopt -u nullglob
fi
if [[ ${2:-} != --package-only ]]; then ./build-engine.sh "$@"; fi
./build-bridge.sh "$@"
for abi in "${abis[@]}"; do ./build-aacs.sh "$abi"; done
mkdir -p "$out"
tmp=$(mktemp -d "$out/build.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/res/drawable-nodpi" "$tmp/res/drawable-xhdpi" "$tmp/assets"
cp ../share/icons/256x256/vlccraft.png "$tmp/res/drawable-nodpi/tiger.png"
cp ../COPYING ../COPYING.GPLv3 ../COPYING.LIB ../CREDITS.md "$tmp/assets/"
python3 picture-weights.py "$tmp/assets/liveaction"
mv "$tmp/assets/liveaction/picture-NOTICE.txt" "$tmp/assets/"
# libssh2 in the engine carries its own OpenSSL libcrypto.
cp ../contrib/src/openssl/LICENSE.txt "$tmp/assets/openssl-LICENSE.txt"
# The desktop's offline disc names. TheDiscDb index paths are MIT licensed.
cp ../modules/access/bluray-episodes/src/{movie_extras.tsv,movie_index.tsv,TheDiscDb.LICENSE} "$tmp/assets/"
cp ".work/aacs/${abis[0]}/libaacs-LICENSE.txt" "$tmp/assets/"
if [[ ${VLCCRAFT_OBJECTS:-0} == 1 ]]; then
    if [[ ${2:-} != --package-only ]]; then
        for abi in "${abis[@]}"; do ./build-objects.sh "$abi"; done
    fi
    cp .work/oadec/LICENSE "$tmp/assets/oadec-LICENSE.txt"
    cp ".work/objects/${abis[0]}/oadec-NOTICE.txt" "$tmp/assets/"
fi
python3 -B notices.py "$tmp/assets" "${abis[@]}" > "$tmp/assets/THIRD-PARTY-NOTICES.txt"
java -Djava.awt.headless=true tv/Banner.java "$tmp/res/drawable-nodpi/tiger.png" "$tmp/res/drawable-xhdpi/banner.png"
aapt2 compile --dir "$tmp/res" -o "$tmp/res.zip"
aapt2 link -I "$platform" --manifest tv/AndroidManifest.xml -A "$tmp/assets" --java "$tmp" -o "$tmp/base.apk" "$tmp/res.zip"
# Every class of the app. Files with a main method are host tests or the banner generator.
mapfile -t sources < <(grep -L 'static void main(' core/*.java tv/*.java)
javac --release 11 -cp "$classpath" "$adapter" "$dvd_adapter" -d "$tmp/classes" "${sources[@]}" "$tmp/io/github/solosaftis/vlccraft/R.java"
jar cf "$tmp/code.jar" -C "$tmp/classes" .
d8 --min-api 26 --lib "$platform" --output "$tmp" "$tmp/code.jar" "${jars[@]}"
for abi in "${abis[@]}"; do
    python3 - "$tmp" "$abi" "$vendor" <<'PY'
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
import os, sys, shutil, subprocess
root, abi = Path(sys.argv[1]), sys.argv[2]
shutil.copyfile(root/'base.apk', root/'player.apk')
with ZipFile(root/'player.apk','a',compression=ZIP_DEFLATED) as z:
    z.write(root/'classes.dex','classes.dex')
    libs = {name: Path('.work', 'bridge' if name == 'libcraft.so' else 'engine', abi, name)
            for name in ['libvlc.so', 'libc++_shared.so', 'libcraft.so']}
    libs['libaacs.so'] = Path('.work', 'aacs', abi, 'libaacs.so')
    if os.environ.get('VLCCRAFT_OBJECTS') == '1':
        libs['libcraftobjects.so'] = Path('.work', 'objects', abi, 'libcraftobjects.so')
    if sys.argv[3]:
        native = Path(sys.argv[3]) / 'jniLibs'
        if native.exists():
            extra = list((native / abi).glob('lib*.so'))
            if not extra:
                sys.exit('Missing SDK libraries for ' + abi)
            for library in extra:
                if library.name in libs:
                    sys.exit('SDK library collision: ' + library.name)
                libs[library.name] = library
    for name, library in libs.items():
        with library.open("rb") as stream:
            header = stream.read(20)
        expected = {'armeabi-v7a': (1,40), 'arm64-v8a': (2,183), 'x86_64': (2,62)}
        if header[:4] != b'\x7fELF' or (header[4], int.from_bytes(header[18:20], 'little')) != expected[abi]:
            sys.exit('Wrong native architecture for ' + name)
        if abi == 'arm64-v8a':
            headers = subprocess.check_output(['readelf','-lW',library],text=True)
            if min(int(l.split()[-1],16) for l in headers.splitlines() if l.strip().startswith('LOAD ')) < 16384:
                sys.exit('Invalid 16 KB alignment')
        z.write(library, f'lib/{abi}/{name}')
with ZipFile(root/'player.apk') as z:
    for item in z.namelist():
        prefix = os.fsencode(Path.home()) + b'/'
        with z.open(item) as stream:
            carry = b''
            while data := stream.read(1024 * 1024):
                if prefix in carry + data:
                    sys.exit('Build path found in ' + item)
                carry = data[-len(prefix):]
PY
    zipalign -f -P 16 4 "$tmp/player.apk" "$tmp/aligned.apk"
    if [[ -n ${VLCCRAFT_UNSIGNED_DIR:-} ]]; then
        cp "$tmp/aligned.apk" "$VLCCRAFT_UNSIGNED_DIR/$abi.apk"
    else
        ./sign-test.sh "$tmp/aligned.apk" "$out/VLCCraft-$abi.apk"
    fi
done
