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
TEST=https://raw.githubusercontent.com/droubyyy-oss/nemostream/main/.github/test-repo/repo.json
# Adds the link the way the app stores it: typing long texts on a slow emulator is not reliable.
D=/data/data/$PKG/shared_prefs
adb shell am force-stop $PKG; sleep 1
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><string name="links">[&quot;%s&quot;]</string></map>\n' "$TEST" > shots/links.xml
adb push shots/links.xml $D/aljoud_power_links.xml
adb shell "chown \$(stat -c %u:%g $D) $D/aljoud_power_links.xml; chmod 660 $D/aljoud_power_links.xml; restorecon $D/aljoud_power_links.xml"
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity; sleep 75
adb shell am start -W -n $PKG/com.novatv.app.ui.SettingsActivity; sleep 4
tap "المستودعات والإضافات (Repository)" && sleep 6 && shot 5-repo-added &&
  tap "Test repo" && sleep 5 && shot 6-extensions &&
  tap "Arte" && sleep 2 && shot 7-extension-menu && tap_exact "تعطيل" && sleep 4 && shot 8-extension-off && tap "معطّلة" && sleep 2 &&
  tap_exact "تفعيل" && sleep 5 && tap "Arte" && sleep 2 && tap_exact "حذف" && sleep 4 && tap "محذوفة" && sleep 2 &&
  tap_exact "تثبيت من جديد" && sleep 8 && shot 9-extension-back &&
  adb shell input swipe 1200 400 1200 1000 200 && sleep 1 && tap "تشغيل الـ Repository" && sleep 4 && shot 10-repo-off &&
  tap "تشغيل الـ Repository" && sleep 8 && shot 11-repo-on || OK=0
[ $OK = 1 ] || shot failed-step
# Search with one letter: what the app has itself must show at once, even with extensions running.
adb shell am start -W -n $PKG/com.novatv.app.ui.SearchActivity; sleep 3
adb shell input text a; sleep 4; shot 13-search
adb logcat -d | grep -E ' Search *: on the device: [1-9]' || { echo "::error::Search found nothing on the device"; OK=0; }
adb shell input text n; sleep 15; shot 14-search-extensions
# Every extension of the test repo must have started.
adb logcat -d > shots/log.txt
for e in Arte IPTV Nebula SimklProvider TV YouTube; do
  grep -q "STARTED $e:" shots/log.txt || { echo "::error::$e did not start"; OK=0; }
done
adb shell am force-stop $PKG; sleep 2
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity; sleep 25; shot 12-home-second-start
# The lists of the last time are there at once, extensions' channels are in Live TV, and Movies can be searched.
adb shell input swipe 1400 850 1400 250 300; sleep 2; adb shell input swipe 1400 850 1400 250 300; sleep 3; shot 20-home-scrolled
adb shell am start -W -n $PKG/com.novatv.app.ui.LiveTvActivity; sleep 12; shot 21-live
adb shell am start -W -n $PKG/com.novatv.app.ui.SeriesActivity; sleep 6; shot 22-series
adb shell am start -W -n $PKG/com.novatv.app.ui.MoviesActivity; sleep 6; shot 23-movies
adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb pull /sdcard/ui.xml shots/ui.xml >/dev/null
XY=$(python3 .github/scripts/find_text.py btnMovieSearchToggle id); [ -n "$XY" ] && adb shell input tap $XY; sleep 2
adb shell input text the; sleep 20; shot 24-movies-search
adb logcat -d > shots/log.txt
grep -E ' (Section|Live) *: ' shots/log.txt | tail -20
grep -qE ' Home *: from the last time: [1-9]' shots/log.txt || { echo "::error::The saved lists were not used"; OK=0; }
grep -qE ' Live *: [0-9]+ channels, [1-9]' shots/log.txt || { echo "::error::No channels of extensions"; OK=0; }
grep -qE ' Section *: search: [1-9]' shots/log.txt || { echo "::error::Search in Movies found nothing"; OK=0; }
adb logcat -d > shots/log.txt
grep -E ' (Home|Cs3|Download) *:|PowerFree' shots/log.txt | tail -60
[ -z "$EMPTY" ] || { echo "::error::The home page is empty"; OK=0; }
if grep -A15 'FATAL EXCEPTION' shots/log.txt; then echo "::error::The app crashed"; exit 1; fi
if grep "ANR in $PKG" shots/log.txt; then echo "::error::The app stopped responding"; exit 1; fi
adb shell pidof $PKG || { echo "::error::The app is not running"; exit 1; }
# A crash on purpose: it must be shown at the next start, and kept in Settings.
# From the home page alone: with other pages open Android goes back to one of those instead.
adb shell am force-stop $PKG; sleep 2
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity; sleep 20
adb shell am crash $PKG; sleep 4
adb shell am start -W -n $PKG/com.novatv.app.ui.SplashActivity; sleep 25; shot 15-crash-message
tap_exact "نسخ" || { echo "::error::No crash message"; OK=0; }
sleep 1; shot 16-copied
adb shell am start -W -n $PKG/com.novatv.app.ui.CrashLogsActivity; sleep 4; shot 17-crash-log
tap "كراش 1" && sleep 2 && shot 18-crash-menu && tap_exact "عرض كامل" && sleep 2 && shot 19-crash-text || OK=0
[ $OK = 1 ]
