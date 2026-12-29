#!/usr/bin/env bash
# Starts the R8-minified release twice from cold, then walks through its pages.
set -euo pipefail
PKG=dev.n2k02.localadb
adb install -r smoke-release.apk
for attempt in 1 2; do
  adb shell am force-stop "$PKG" || true
  adb logcat -c
  adb shell am start -W -n "$PKG/.MainActivity"
  sleep 5
  if ! adb shell pidof "$PKG" >/dev/null || adb logcat -d -b crash | grep -q "Process: $PKG"; then
    echo "::error::The minified release died on cold start $attempt"
    adb logcat -d -b crash | tail -80
    exit 1
  fi
done
python3 scripts/ui_tour.py "$PKG" scripts/ui_tour.txt
PYTHONPATH=scripts python3 scripts/live_adb.py
PYTHONPATH=scripts python3 scripts/live_reboot.py
