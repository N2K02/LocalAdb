#!/usr/bin/env bash
# Starts the R8-minified release twice from cold, then walks through its pages.
set -euo pipefail
PKG=dev.n2k02.localadb
python3 scripts/reliability_smoke.py self-test
adb install -r smoke-release.apk
for attempt in 1 2; do
  adb shell am force-stop "$PKG" || true
  adb logcat -c
  python3 scripts/reliability_smoke.py start "$PKG" ui-tour "cold-$attempt"
  if ! adb shell pidof "$PKG" >/dev/null || adb logcat -d -b crash | grep -q "Process: $PKG"; then
    echo "::error::The minified release died on cold start $attempt"
    adb logcat -d -b crash | tail -80
    exit 1
  fi
done
python3 scripts/frame_report.py --self-test
adb shell dumpsys gfxinfo "$PKG" reset >/dev/null
python3 scripts/ui_tour.py "$PKG" scripts/ui_tour.txt
adb shell dumpsys gfxinfo "$PKG" framestats > ui-tour/navigation-framestats.txt
python3 scripts/frame_report.py ui-tour/navigation-framestats.txt > ui-tour/navigation-frame-report.json
cat ui-tour/navigation-frame-report.json
PYTHONPATH=scripts python3 scripts/live_updater_ui.py
python3 scripts/reliability_smoke.py tap "$PKG" Settings
python3 scripts/reliability_smoke.py appearance "$PKG" ui-tour settings-dark-large "Settings"
python3 scripts/reliability_smoke.py tap "$PKG" Home
PYTHONPATH=scripts python3 scripts/live_adb.py
PYTHONPATH=scripts python3 scripts/live_reboot.py
