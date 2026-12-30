#!/usr/bin/env bash
# 在模擬器（或手機）上確認螢幕即時翻譯蓋上去之後看不到原文。用法：overlay-test.sh <debug.apk> <test.apk> <輸出資料夾>
set -euo pipefail
pkg=tw.jptranslator.beta
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
sleep 10
adb install -r -g "$1" > /dev/null
adb install -r "$2" > /dev/null
adb shell appops set $pkg SYSTEM_ALERT_WINDOW allow
log=$(adb shell am instrument -w $pkg.test/tw.jptranslator.OverlayCheck)
echo "$log"
mkdir -p "$3"
adb pull "/sdcard/Android/data/$pkg/files/overlay" "$3" > /dev/null || true
[[ "$log" == *"OVERLAY OK"* ]]
