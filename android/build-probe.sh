#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$PWD/.work/jdk}"
sdk="${ANDROID_HOME:-$PWD/.work/sdk}"
export PATH="$JAVA_HOME/bin:$sdk/build-tools/35.0.0:$PATH"
platform="$sdk/platforms/android-35/android.jar"
out=.work/probe
mkdir -p "$out"
tmp=$(mktemp -d "$out/build.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/res/drawable-nodpi" "$tmp/res/drawable-xhdpi" "$tmp/assets"
cp ../COPYING ../COPYING.GPLv3 ../COPYING.LIB ../CREDITS.md "$tmp/assets/"
cp ../share/icons/256x256/vlccraft.png "$tmp/res/drawable-nodpi/tiger.png"
java -Djava.awt.headless=true tv/Banner.java "$tmp/res/drawable-nodpi/tiger.png" "$tmp/res/drawable-xhdpi/banner.png" 'VLCCraft USB test'
aapt2 compile --dir "$tmp/res" -o "$tmp/res.zip"
javac --release 11 -cp "$platform" -d "$tmp/classes" usb/{AndroidOpticalPipe,OpticalProbe}.java probe/ProbeActivity.java probe/DiscProvider.java
jar cf "$tmp/code.jar" -C "$tmp/classes" .
d8 --min-api 26 --lib "$platform" --output "$tmp" "$tmp/code.jar"
aapt2 link -I "$platform" --manifest probe/AndroidManifest.xml -A "$tmp/assets" -o "$tmp/base.apk" "$tmp/res.zip"
python3 - "$tmp" <<'PY'
from zipfile import ZipFile
from pathlib import Path
import sys
root = Path(sys.argv[1])
with ZipFile(root/'base.apk', 'a') as archive:
    archive.write(root/'classes.dex', 'classes.dex')
PY
zipalign -f 4 "$tmp/base.apk" "$tmp/aligned.apk"
./sign-test.sh "$tmp/aligned.apk" "$out/VLCCraft-USB-test.apk"
