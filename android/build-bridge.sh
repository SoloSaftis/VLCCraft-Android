#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-$PWD/.work/sdk}"
ndk="${ANDROID_NDK:-$sdk/ndk/28.2.13676358}"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
export PATH="${JAVA_HOME:-$PWD/.work/jdk}/bin:$PATH"
out=.work/bridge
mkdir -p "$out"
javac --release 11 -cp "$sdk/platforms/android-35/android.jar" -h "$out" -d "$out" core/*.java
abis=(arm64-v8a armeabi-v7a)
case ${1:-} in
    --emulator) abis=(x86_64) ;;
    arm64-v8a|armeabi-v7a|x86_64) abis=("$1") ;;
esac
for abi in "${abis[@]}"; do
    target=aarch64-linux-android
    if [[ $abi == x86_64 ]]; then target=x86_64-linux-android; fi
    if [[ $abi == armeabi-v7a ]]; then target=armv7a-linux-androideabi; fi
    cc="$bin/${target}26-clang"
    mkdir -p "$out/$abi"
    # config.c and control.c also use the engine internals that libvlc.so exports.
    objects=()
    for source in player media config control broadcast extras window timeline; do
        "$cc" -std=gnu17 -Wall -Werror -fPIC -I../include -I"$out" -c "core/$source.c" -o "$out/$abi/$source.o"
        objects+=("$out/$abi/$source.o")
    done
    # The engine keeps its option category names private.
    "$cc" -std=gnu17 -Wall -fPIC -fvisibility=hidden '-DN_(text)=text' -I../include -c ../src/config/cat.c -o "$out/$abi/cat.o"
    objects+=("$out/$abi/cat.o")
    "$bin/llvm-nm" -u "${objects[@]}" | awk '/ U libvlc_/ {print $NF}' | while read -r symbol; do
        grep -Fxq "$symbol" ../lib/libvlc.sym || { echo "Missing export $symbol"; exit 1; }
    done
    tuple=${target/armv7a-/arm-}
    udf="../contrib/contrib-android-$tuple/bluray/contrib/libudfread/src"
    "$cc" -std=c17 -Wall -Werror -fPIC -I"$udf" -I"$out" -c core/volume.c -o "$out/$abi/volume.o"
    contrib="../contrib/$tuple"
    "$cc" -std=gnu17 -Wall -Werror -fPIC -D_FILE_OFFSET_BITS=64 -I"$contrib/include" -I"$out" -c core/scan.c -o "$out/$abi/scan.o"
    objects+=("$out/$abi/scan.o")
    "$cc" -std=c17 -Wall -Werror -fPIC -I"$contrib/include" -I"$udf" -I"$out" -c core/disc.c -o "$out/$abi/disc.o"
    objects+=("$out/$abi/volume.o" "$out/$abi/disc.o")
    for unit in drive usb cdda jni; do
        "$cc" -std=gnu17 -Wall -Werror -fPIC -D_FILE_OFFSET_BITS=64 -I"../contrib/$tuple/include" -I"$out" -c "disc/$unit.c" -o "$out/$abi/disc-$unit.o"
        objects+=("$out/$abi/disc-$unit.o")
    done
    if [[ ${1:-} != --objects ]]; then
        lib=.work/engine/$abi
        "$cc" -shared -Wl,-Map,"$out/$abi/bridge.map" -Wl,-z,defs,-z,max-page-size=16384 -o "$out/$abi/libcraft.so" "${objects[@]}" -L"$lib" -lvlc "$contrib"/lib/lib{bluray,xml2,freetype,png16,z,iconv,charset}.a -Wl,--exclude-libs,ALL -Wl,--gc-sections -landroid -llog -lm -ldl
        "$bin/llvm-strip" --strip-unneeded "$out/$abi/libcraft.so"
        (cd .. && python3 android/redact-build-root.py "android/$out/$abi/libcraft.so")
    fi
done
