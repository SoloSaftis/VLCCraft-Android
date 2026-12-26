#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
adb=(adb)
if [[ $# == 1 ]]; then adb+=(-s "$1"); fi
device() { "${adb[@]}" "$@"; }
property() { device shell getprop "ro.$1" | tr -d '\r'; }
device get-state >/dev/null
api=$(property build.version.sdk)
if [[ ! $api =~ ^[0-9]+$ ]] || (( api < 26 )); then
    echo "VLCCraft requires Android API 26 or newer. Device reported API '${api}'." >&2
    exit 1
fi
abis=$(property product.cpu.abilist)
printf 'Model %s, Android %s, supported ABIs %s\n' "$(property product.model)" "$(property build.version.release)" "$abis"
IFS=, read -ra supported <<<"$abis"
for abi in "${supported[@]}"; do
    case "$abi" in
        arm64-v8a|armeabi-v7a|x86_64) ;;
        *) continue ;;
    esac
    apk=".work/tv/VLCCraft-$abi.apk"
    if [[ -s $apk ]]; then
        device install --no-incremental -r "$apk"
        device shell am start -W -n io.github.solosaftis.vlccraft/.TV
        exit
    fi
done
echo "No APK built for $abis" >&2
exit 1
