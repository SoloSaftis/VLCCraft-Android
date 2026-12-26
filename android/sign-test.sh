#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
set -euo pipefail
input=$1
apk=$2
umask 077
keys="${XDG_RUNTIME_DIR:?}/vlccraft-probe"
mkdir -p "$keys"
if [[ ! -f "$keys/test.p12" ]]; then
    openssl rand -hex 24 > "$keys/pass"
    keytool -genkeypair -keystore "$keys/test.p12" -storepass:file "$keys/pass" \
        -alias test -keyalg RSA -keysize 3072 -validity 365 -dname CN=SoloSaftis
fi
apksigner sign --ks "$keys/test.p12" --ks-pass "file:$keys/pass" --out "$apk" "$input"
apksigner verify --verbose --print-certs "$apk"
aapt dump badging "$apk" | grep -E "package:|native-code|leanback-launchable"
