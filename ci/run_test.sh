#!/usr/bin/env bash
# Runs inside the emulator: installs the app, starts its service against the mock relay, checks the answers.
set -u
PKG=org.phonesuite.helper
APK=app/build/outputs/apk/debug/app-debug.apk
mkdir -p ci-out
python3 ci/mock_relay.py & RELAY=$!
sleep 1
adb install -r -g "$APK" || exit 1
adb logcat -c
adb shell am start -n $PKG/.MainActivity --es t_url "http://10.0.2.2:8787"; sleep 4
sleep 40
adb exec-out screencap -p > ci-out/screen.png
adb logcat -d > ci-out/logcat.txt
python3 ci/check_results.py | tee ci-out/result.txt; RES=${PIPESTATUS[0]}
if grep -q "FATAL EXCEPTION" ci-out/logcat.txt; then echo "CRASH:"; grep -A25 "FATAL EXCEPTION" ci-out/logcat.txt | head -60; RES=1; fi
kill $RELAY 2>/dev/null
exit $RES
