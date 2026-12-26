#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Requires rustup target add --toolchain nightly <Rust target below>.
set -euo pipefail
cd "$(dirname "$0")"
abi=${1:-}
case "$abi" in
    --sources) target= ;;
    arm64-v8a) target=aarch64-linux-android ;;
    armeabi-v7a) target=armv7-linux-androideabi ;;
    x86_64) target=x86_64-linux-android ;;
    *) echo "Usage: $0 --sources|arm64-v8a|armeabi-v7a|x86_64" >&2; exit 2 ;;
esac
sdk="${ANDROID_HOME:-$PWD/.work/sdk}"
ndk="${ANDROID_NDK:-$sdk/ndk/28.2.13676358}"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
cc="$bin/${target/armv7-/armv7a-}26-clang"

repo=.work/oadec
pin=2f6a5920a507216b60b0590f6ab2bc2bc1c8908e
url=https://github.com/blast1see/oadec
mkdir -p .work
if [[ -f $repo/.source-revision ]]; then
    test "$(cat "$repo/.source-revision")" = "$pin"
    export CARGO_NET_OFFLINE=true
else
    if [[ ! -e $repo ]]; then
        tmp=$(mktemp -d .work/oadec.XXXXXXXX)
        trap 'rm -rf "$tmp"' EXIT
        git clone --no-checkout "$url" "$tmp"
        git -C "$tmp" checkout --detach "$pin"
        mv -T "$tmp" "$repo"
    fi
    if [[ $(git -C "$repo" rev-parse HEAD) != "$pin" ]] || ! git -C "$repo" diff --quiet HEAD --; then
        echo "Expected clean oadec revision $pin in $repo. Existing checkout left intact." >&2
        exit 1
    fi
fi
if [[ $abi == --sources ]]; then
    exec cargo +nightly fetch --locked --manifest-path objects/Cargo.toml
fi
[[ -x $cc ]] || { echo "Missing NDK compiler: $cc" >&2; exit 1; }
out=".work/objects/$abi"
mkdir -p "$out"
key=${target^^}
export "CARGO_TARGET_${key//-/_}_LINKER=$cc"
export "CC_${target//-/_}=$cc" "AR_${target//-/_}=$bin/llvm-ar"
flags=("-Clink-arg=-Wl,-z,max-page-size=16384" "-Clink-arg=-Wl,-soname,libcraftobjects.so"
       "--remap-path-prefix=$HOME=/build" "--remap-path-prefix=$PWD=/src/android")
printf -v encoded '%s\x1f' "${flags[@]}"
export CARGO_ENCODED_RUSTFLAGS=${encoded%$'\x1f'}
cargo +nightly build --locked --manifest-path objects/Cargo.toml --release --target "$target" \
    --target-dir "$PWD/.work/objects-target"
lib="$out/libcraftobjects.so"
"$bin/llvm-strip" --strip-unneeded -o "$lib" ".work/objects-target/$target/release/libcraftobjects.so"
python3 - "$lib" "$abi" <<'PY'
import subprocess, sys
lib, abi = sys.argv[1:]
with open(lib, 'rb') as f:
    header = f.read(20)
if header[:4] != b'\x7fELF' or int.from_bytes(header[18:20], 'little') != {
        'armeabi-v7a': 40, 'arm64-v8a': 183, 'x86_64': 62}[abi]:
    sys.exit('Invalid object renderer architecture for ' + abi)
headers = subprocess.check_output(['readelf', '-lW', lib], text=True)
loads = [int(row.split()[-1], 16) for row in headers.splitlines() if row.strip().startswith('LOAD ')]
if not loads or min(loads) < 16384:
    sys.exit('Object renderer requires 16 KB alignment')
PY
cat > "$out/oadec-NOTICE.txt" <<NOTICE
libcraftobjects.so includes oadec by blast1see.
$url/tree/$pin
License: GPL-3.0-only (see oadec-LICENSE.txt).
NOTICE
