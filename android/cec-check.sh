#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Query the system service. Only request activation when explicitly selected.
set -euo pipefail
if [[ $# -gt 1 || ( $# -eq 1 && $1 != --activate ) ]]; then
    echo 'Usage: ANDROID_SERIAL=... android/cec-check.sh [--activate]' >&2
    exit 2
fi
adb get-state >/dev/null
if [[ ${1:-} == --activate ]]; then
    adb shell cmd hdmi_control onetouchplay
fi
adb shell dumpsys hdmi_control | awk '
    /mIsCecAvailable:|mSystemAudioActivated:|mActiveSource:|isActiveSource\(\):/ {print}
    /message=<Active Source>/ {last=$0}
    END { if (last) print last }'
adb shell dumpsys SurfaceFlinger | awk '/activeMode=/{print;next} /isOpaque=true.*dataspace=BT2020/ {print substr($0,1,139)}'
adb shell dumpsys media.audio_flinger | awk '
    /^  Standby:/ {active=($2=="no")}
    active && /^  HAL format:/ {print}
    /^  ENCODER FORMAT:/ {print}'
