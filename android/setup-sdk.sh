#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
cd "$(dirname "$0")"
if [[ ${1:-} != --accepted-sdk-terms ]]; then
    echo 'Read https://developer.android.com/studio/terms and only after accepting run with --accepted-sdk-terms.' >&2
    exit 2
fi
mkdir -p .work/sdk/licenses
cd .work
install_archive() (
    set -eu
    archive=$1.zip
    path=sdk/$2
    if [[ -f "$path/source.properties" ]]; then
        grep -Eq "^Pkg.Revision *= *$4$" "$path/source.properties"
        return
    fi
    if [[ ! -f $archive ]]; then
        curl -fLsS --retry 3 "https://dl.google.com/android/repository/$archive" -o "$archive.part"
        mv "$archive.part" "$archive"
    fi
    echo "$3  $archive" | sha256sum -c -
    tmp=$(mktemp -d sdk/unpack.XXXXXXXX)
    trap 'rm -rf "$tmp"' EXIT
    unzip -q "$archive" -d "$tmp"
    grep -Eq "^Pkg.Revision *= *$4$" "$tmp"/*/source.properties
    mkdir -p "$(dirname "$path")"
    mv -T "$tmp"/* "$path"
)
install_archive platform-35_r02 platforms/android-35 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0 2
install_archive build-tools_r35_linux build-tools/35.0.0 bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88 '35\.0\.0'
install_archive platform-tools_r37.0.3-linux platform-tools 214548146cadb2ca3508143d8a1d4be4c59de5bb837253e3ede89ed74cf450d1 '37\.0\.3'
install_archive android-ndk-r28c-linux ndk/28.2.13676358 dfb20d396df28ca02a8c708314b814a4d961dc9074f9a161932746f815aa552f '28\.2\.13676358'
license=efa68a6b3c661d18699d5c026771d5911cdc2f83
grep -qsFx "$license" sdk/licenses/android-sdk-license || echo "$license" >>sdk/licenses/android-sdk-license
