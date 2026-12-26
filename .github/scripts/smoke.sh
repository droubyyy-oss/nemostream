#!/usr/bin/env bash
# Opens the app, Settings, the repos and one repo's extensions on an emulator; fails if the app crashes.
set -uo pipefail
PKG=com.droubyyy.aljoudplus
mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; }
# A button whose whole text is $1, on the screen as it is.
tap_exact() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb pull /sdcard/ui.xml shots/ui.xml >/dev/null
  XY=$(python3 .github/scripts/find_text.py "$1" exact)
  [ -n "$XY" ] && adb shell input tap $XY
}
# Scrolls until the text is on the screen and taps it.
tap() {
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    adb shell uiautomator dump /sdcard/ui.xml >> shots/dump.txt 2>&1
    adb pull /sdcard/ui.xml shots/ui.xml >/dev/null
    XY=$(python3 .github/scripts/find_text.py "$1")
    if [ -n "$XY" ]; then adb shell input tap $XY; return 0; fi
    adb shell input swipe 1200 800 1200 350 400; sleep 2
  done
  shot not-found; adb shell dumpsys activity activities | grep -m3 -i resumed > shots/activity.txt
  echo "::error::Not found: $1"; return 1
}
# The emulator's own launcher often hangs; its message would cover the app.
adb shell settings put global hide_error_dialogs 1
adb install -r -g dist/*.apk || exit 1
adb root; sleep 5; adb wait-for-device
adb logcat -c
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity
sleep 25; shot 0-home-early
sleep 45; shot 1-home
adb shell uiautomator dump /sdcard/ui.xml; adb pull /sdcard/ui.xml shots/ui.xml
EMPTY=$(python3 .github/scripts/find_text.py "لا يوجد محتوى")$(python3 .github/scripts/find_text.py "جاري تجهيز المحتوى")
adb shell am start -W -n $PKG/com.novatv.app.ui.SettingsActivity; sleep 4; shot 2-settings
OK=1
tap "المستودعات والإضافات (Repository)" && sleep 6 && shot 3-repos &&
  tap "إضافة مثبّتة" && sleep 4 && shot 4-extensions &&
  tap "مثبّتة" && sleep 2 && shot 5-delete-question &&
  tap_exact "حذف" && sleep 4 && tap "محذوفة" && sleep 1 && shot 6-deleted || OK=0
adb shell am force-stop $PKG; sleep 2
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity; sleep 25; shot 7-home-second-start
adb logcat -d > shots/log.txt
grep -E ' (Home|Cs3) *:|PowerFree' shots/log.txt | tail -40
[ -z "$EMPTY" ] || { echo "::error::The home page is empty"; OK=0; }
if grep -A15 'FATAL EXCEPTION' shots/log.txt; then echo "::error::The app crashed"; exit 1; fi
if grep "ANR in $PKG" shots/log.txt; then echo "::error::The app stopped responding"; exit 1; fi
adb shell pidof $PKG || { echo "::error::The app is not running"; exit 1; }
[ $OK = 1 ]
