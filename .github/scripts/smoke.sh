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
# Types slowly and checks the result: a slow emulator mixes up long texts.
write_text() {
  for _ in 1 2 3; do
    for ((i = 0; i < ${#1}; i += 6)); do adb shell input text "${1:i:6}"; sleep 0.7; done
    sleep 2; adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb pull /sdcard/ui.xml shots/ui.xml >/dev/null
    [ -n "$(python3 .github/scripts/find_text.py "$1" exact)" ] && return 0
    adb shell input keyevent KEYCODE_MOVE_END
    for _ in $(seq 1 14); do adb shell input keyevent 67 67 67 67 67 67 67 67 67 67; done; sleep 1
  done
  echo "::error::Could not type the link"; return 1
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
for k in $(adb shell ime list -s); do adb shell ime disable "$k"; done # the keyboard would cover the form
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity
sleep 25; shot 0-home-early
sleep 45; shot 1-home
adb shell uiautomator dump /sdcard/ui.xml; adb pull /sdcard/ui.xml shots/ui.xml
EMPTY=$(python3 .github/scripts/find_text.py "لا يوجد محتوى")$(python3 .github/scripts/find_text.py "جاري تجهيز المحتوى")
adb shell am start -W -n $PKG/com.novatv.app.ui.SettingsActivity; sleep 4; shot 2-settings
OK=1
TEST=https://raw.githubusercontent.com/droubyyy-oss/nemostream/main/.github/test-repo/repo.json
tap "المستودعات والإضافات (Repository)" && sleep 6 && shot 3-repos &&
  tap "إضافة Repository جديد" && sleep 2 && write_text "$TEST" &&
  shot 4-add-repo && tap_exact "إضافة" && sleep 20 && shot 5-repo-added &&
  tap "Test repo" && sleep 5 && shot 6-extensions &&
  tap "Arte" && sleep 2 && shot 7-extension-menu && tap_exact "تعطيل" && sleep 4 && shot 8-extension-off && tap "معطّلة" && sleep 2 &&
  tap_exact "تفعيل" && sleep 5 && tap "Arte" && sleep 2 && tap_exact "حذف" && sleep 4 && tap "محذوفة" && sleep 2 &&
  tap_exact "تثبيت من جديد" && sleep 8 && shot 9-extension-back &&
  adb shell input swipe 1200 400 1200 1000 200 && sleep 1 && tap "تشغيل الـ Repository" && sleep 4 && shot 10-repo-off &&
  tap "تشغيل الـ Repository" && sleep 8 && shot 11-repo-on || OK=0
[ $OK = 1 ] || shot failed-step
adb shell am force-stop $PKG; sleep 2
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity; sleep 25; shot 12-home-second-start
adb logcat -d > shots/log.txt
grep -E ' (Home|Cs3) *:|PowerFree' shots/log.txt | tail -60
[ -z "$EMPTY" ] || { echo "::error::The home page is empty"; OK=0; }
if grep -A15 'FATAL EXCEPTION' shots/log.txt; then echo "::error::The app crashed"; exit 1; fi
if grep "ANR in $PKG" shots/log.txt; then echo "::error::The app stopped responding"; exit 1; fi
adb shell pidof $PKG || { echo "::error::The app is not running"; exit 1; }
[ $OK = 1 ]
