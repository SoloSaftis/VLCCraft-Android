#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
work="$PWD/android/.work"
mkdir -p "$work"
export JAVA_HOME="${JAVA_HOME:-$work/jdk}"
export PATH="$JAVA_HOME/bin:$PWD/extras/tools/build/bin:$PATH"
# VLC stores who built it and on which computer. Keep personal names out of the app.
export VLC_COMPILE_BY=vlccraft VLC_COMPILE_HOST=localhost
export MAKEFLAGS="-j${JOBS:-5}"
export ANDROID_NDK="${ANDROID_NDK:-$work/sdk/ndk/28.2.13676358}"
pin=a8d53a9151d7e4a9a5dfd0a5eb1cd92669afdc21
jni="$work/libvlcjni"
if [[ -f $jni/.source-revision ]]; then
    test "$(cat "$jni/.source-revision")" = "$pin"
else
    if [[ ! -d $jni/.git ]]; then
        git init -q "$jni"
        git -C "$jni" fetch --depth=1 https://code.videolan.org/videolan/libvlcjni.git "$pin"
        git -C "$jni" checkout -q --detach "$pin"
    fi
    test "$(git -C "$jni" rev-parse HEAD)" = "$pin"
    git -C "$jni" diff --exit-code HEAD -- buildsystem libvlc/jni
fi
test -f src/libvlc.h
[[ ! -f android/inventory.py ]] || python3 android/inventory.py --check
if [[ ${1:-} == --host ]]; then
    (cd extras/tools && ./bootstrap && make)
    ./bootstrap
    exit
fi
if [[ ! -x $ANDROID_NDK/ndk-build ]] ||
   ! grep -q '^Pkg.Revision = 28.2.13676358$' "$ANDROID_NDK/source.properties"; then
    echo 'Set ANDROID_NDK to the accepted, installed Android NDK r28c.' >&2
    exit 2
fi
# The fork links Cast against protobuf-lite. Querying both variants at
# once fails with pkgconf. Also expand the filename argument to find.
builder="$jni/buildsystem/craft-build.sh"
# Keep the VLC PCM visualizer in Android's static plugin list.
sed -e '/^    visual$/d' -e 's/ls \*.pc  |/ls *.pc | grep -vx protobuf.pc |/' \
    -e 's/find $1 -name .[$]2./find "$1" -name "$2"/' \
    -e 's/APP_STL="\$VLC_APP_STL"/APP_LDFLAGS="$APP_LDFLAGS" APP_STL="$VLC_APP_STL"/' \
    "$jni/buildsystem/build-libvlc.sh" >"$builder"
abis=(arm64-v8a armeabi-v7a)
case ${1:-} in
    --emulator) abis=(x86_64) ;;
    arm64-v8a|armeabi-v7a|x86_64) abis=("$1") ;;
esac
for abi in "${abis[@]}"; do
    # Running from the fork root forces the upstream helper to use this VLC tree.
    android/stage-dvd.sh "$abi"
    export APP_LDFLAGS="-Wl,-Map,$work/engine-$abi.map"
    bash "$builder" -a "$abi" --release --license g
    lib="$jni/libvlc/jni/libs/$abi/libvlc.so"
    test -s "$lib"
    if [[ $abi == arm64-v8a ]]; then
        readelf -lW "$lib" | python3 -c '
import sys
align = [int(line.split()[-1], 0) for line in sys.stdin if line.strip().startswith("LOAD ")]
if not align or min(align) < 16384:
    sys.exit("Invalid arm64 load alignment")'
    fi
    # Other checkouts link to these files. Replace them only when complete.
    ready=$(mktemp -d "$work/engine.XXXXXXXX")
    cp "$lib" "$(dirname "$lib")/libc++_shared.so" "$ready/"
    python3 android/redact-build-root.py "$ready/libvlc.so"
    if grep -aFq "$HOME/" "$ready/libvlc.so"; then
        echo "Private path in $abi engine" >&2
        exit 1
    fi
    mkdir -p "$work/engine/$abi"
    mv -f "$ready"/* "$work/engine/$abi/"
    rmdir "$ready"
done
