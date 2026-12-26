#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Supply the upstream DVD module only to the Android out-of-tree build.
set -euo pipefail
cd "$(dirname "$0")/.."
case "$1" in
    armeabi-v7a) target=arm-linux-androideabi ;;
    arm64-v8a) target=aarch64-linux-android ;;
    x86_64) target=x86_64-linux-android ;;
    *) exit 2 ;;
esac
pin=53e81c5d2dfab87729c031eb99066e35636e8e72
cache=android/.work/vlc-$pin
dest=build-android-$target/modules/access
mkdir -p "$cache" "$dest"
for file in dvdnav.c disc_helper.h dvd_description.h; do
    if [[ ! -f $cache/$file ]]; then
        curl -fsSL --retry 2 "https://raw.githubusercontent.com/videolan/vlc/$pin/modules/access/$file" -o "$cache/$file.tmp"
        mv "$cache/$file.tmp" "$cache/$file"
    fi
done
(cd "$cache" && sha256sum -c <<'HASH'
4c1e717ca50509105e096ed77d161f38343e586359ef584aa5917f2dbb6a936b  dvdnav.c
ac2fac0e8331ab776d8e57847a2c67b6b1d035da81bafb6ed809db3c4e34eef1  disc_helper.h
35ae1c4febbaaaf28f8c498fa083c64bdbd73327b68da825b856f515ed672125  dvd_description.h
HASH
)
# Keep the matching probe helper private to dvdnav.c.
sed -e 's|"../demux/|"../../../modules/demux/|g' \
    -e 's|"dvd_description.h"|"../../../android/.work/vlc-53e81c5d2dfab87729c031eb99066e35636e8e72/dvd_description.h"|' \
    -e "s|\"disc_helper.h\"|\"../../../$cache/disc_helper.h\"|" "$cache/dvdnav.c" > "$dest/dvdnav.c.tmp"
patch -s --no-backup-if-mismatch "$dest/dvdnav.c.tmp" android/dvdnav-menu-button.patch
if ! cmp -s "$dest/dvdnav.c.tmp" "$dest/dvdnav.c"; then
    mv "$dest/dvdnav.c.tmp" "$dest/dvdnav.c"
else
    rm "$dest/dvdnav.c.tmp"
fi
