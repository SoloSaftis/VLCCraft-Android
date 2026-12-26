#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Builds libaacs.so, which libbluray loads by name. It carries no keys.
set -euo pipefail
cd "$(dirname "$0")"
abi=$1
pin=52084b52b2b63aa34898eaeab08e50257c7fb911     # 0.13.0 development tree
ndk="${ANDROID_NDK:-${ANDROID_HOME:-$PWD/.work/sdk}/ndk/28.2.13676358}"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
case $abi in
    arm64-v8a) target=aarch64-linux-android; tuple=$target ;;
    armeabi-v7a) target=armv7a-linux-androideabi; tuple=arm-linux-androideabi ;;
    x86_64) target=x86_64-linux-android; tuple=$target ;;
    *) echo "Unknown ABI $abi" >&2; exit 2 ;;
esac
git_dir=.work/libaacs.git
if [[ ! -d $git_dir && ! -d .work/libaacs-source ]]; then
    git init -q --bare "$git_dir"
    git -C "$git_dir" fetch -q --depth=1 https://code.videolan.org/videolan/libaacs.git "$pin"
fi
out=.work/aacs/$abi
rm -rf "$out"
mkdir -p "$out/src" "$out/gen"
cp aacs/aacs-config.h "$out/gen/config.h"
if [[ -d .work/libaacs-source ]]; then
    test "$(cat .work/libaacs-source/.source-revision)" = "$pin"
    cp -R .work/libaacs-source/. "$out/src/"
else
    git -C "$git_dir" archive "$pin" | tar -x -C "$out/src"
fi
patch -s -d "$out/src" -p1 < aacs/drive.patch
src=$out/src/src
sed -e 's/@AACS_VERSION_MAJOR@/0/' -e 's/@AACS_VERSION_MINOR@/13/' -e 's/@AACS_VERSION_MICRO@/0/' \
    "$src/libaacs/aacs-version.h.in" > "$src/libaacs/aacs-version.h"
bison -d -p libaacs_yy -o "$out/gen/keydbcfg-parser.c" "$src/file/keydbcfg-parser.y"
flex -t "$src/file/keydbcfg-lexer.l" > "$out/gen/keydbcfg-lexer.c"
root=$PWD
# An APK can only hold lib*.so, but libbluray asks for libaacs.so.0. The player
# loads the file first, then the linker finds it again by this soname.
"$bin/${target}26-clang" -shared -std=gnu17 -O2 -fPIC -fvisibility=hidden -DHAVE_CONFIG_H -D_FILE_OFFSET_BITS=64 \
    -ffile-prefix-map="$root"=. -Wno-deprecated-declarations \
    -Idisc -I"$out/gen" -I"$src" -I"$src/file" -I"$src/libaacs" -I"../contrib/$tuple/include" \
    "$src"/libaacs/{aacs,cci,content_cert,crypto,mk,mkb,mmc,unit_key}.c \
    "$src"/file/{file,filesystem,keydbcfg,dirs_android,file_posix,mmc_device_linux,path}.c \
    "$src"/util/{logging,strutl}.c "$out"/gen/*.c \
    -L"../contrib/$tuple/lib" -lgcrypt -lgpg-error -llog \
    -Wl,-Map,"$out/aacs.map" -Wl,-soname,libaacs.so.0 -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,defs -Wl,-z,max-page-size=16384 \
    -o "$out/libaacs.so"
"$bin/llvm-strip" --strip-unneeded "$out/libaacs.so"
(cd .. && python3 android/redact-build-root.py "android/$out/libaacs.so")
cp "$out/src/COPYING" "$out/libaacs-LICENSE.txt"
