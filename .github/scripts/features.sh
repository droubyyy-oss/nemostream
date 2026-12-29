#!/usr/bin/env bash
# Downloads, FFmpeg sound, spare servers, Stalker, the owner's messages and the versions page, against a server of our own.
set -uo pipefail
PKG=com.droubyyy.aljoudplus
D=/data/data/$PKG/shared_prefs
mkdir -p shots work
OK=1
fail() { echo "::error::$1"; OK=0; T=$(date +%s); shot "failed-$T"; cp shots/ui.xml "shots/failed-$T.xml" 2>/dev/null; }
shot() { adb exec-out screencap -p > "shots/$1.png"; }
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml shots/ui.xml >/dev/null; }
# tap TEXT [exact|id]: waits up to 20 seconds for it
tap() {
  for _ in 1 2 3 4 5 6 7; do
    dump; XY=$(python3 .github/scripts/find_text.py "$1" ${2:-})
    if [ -n "$XY" ]; then adb shell input tap $XY; return 0; fi
    sleep 2
  done
  fail "Not on the screen: $1"; return 1
}
seen() { for _ in 1 2 3 4 5 6 7; do dump; [ -n "$(python3 .github/scripts/find_text.py "$1")" ] && return 0; sleep 2; done; fail "Not shown: $1"; return 1; }
# said PATTERN WHAT [SECONDS]: waits for a line of the app's log
said() {
  for _ in $(seq "${3:-30}"); do adb logcat -d | grep -E "$1" > work/hit.txt && { tail -1 work/hit.txt; return 0; }; sleep 1; done
  fail "$2"; return 1
}
open() { adb shell am start -W -n "$PKG/com.novatv.app.ui.$1" >/dev/null; sleep "${2:-4}"; }
prefs() {
  adb push "$1" "$D/$2.xml" >/dev/null
  adb shell "chown \$(stat -c %u:%g $D) $D/$2.xml; chmod 660 $D/$2.xml; restorecon $D/$2.xml"
}
playlists() { # the active one's number
  python3 - "$1" <<'P'
import json, sys
from xml.sax.saxutils import escape
lists = [
    {"type": "xtream", "name": "Test X", "server": "http://10.0.2.2:8098", "username": "user", "password": "pass", "url": "", "expiry": 0, "status": "Active", "backups": ["http://10.0.2.2:8099"]},
    {"type": "stalker", "name": "Test S", "server": "http://10.0.2.2:8099", "username": "00:1A:79:12:34:56", "password": "", "url": "", "expiry": 0, "status": "Active", "backups": []},
]
open("work/pl.xml", "w").write('<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><string name="list">%s</string><int name="activeIdx" value="%s" /></map>\n' % (escape(json.dumps(lists), {'"': "&quot;"}), sys.argv[1]))
P
  prefs work/pl.xml aljoud_playlist
}
serve() { python3 .github/scripts/fake_tv.py 8099 work/movie.mkv work/app.json >> shots/server.txt 2>&1 & SERVER=$!; sleep 1; }

# A picture with AC3 sound: the emulator has no decoder of its own for it.
ffmpeg -v error -y -f lavfi -i testsrc=s=640x360:r=25 -f lavfi -i sine=f=440 -t 60 -c:v libx264 -pix_fmt yuv420p -g 25 -c:a ac3 -b:a 192k work/movie.mkv || exit 1
echo '{"maintenance":{"on":true,"message":"back soon"},"notice":{"id":5,"title":"T","message":"hello users","button":"","url":""},"whatsapp":"+970 1"}' > work/app.json
serve
adb shell settings put global hide_error_dialogs 1
# Android's own "Viewing full screen" message covers the player and takes the touches.
adb shell settings put secure immersive_mode_confirmations confirmed
adb install -r -g dist/*.apk || exit 1
adb root; sleep 5; adb wait-for-device; adb logcat -G 8M; adb logcat -c
open SplashActivity 12; adb shell am force-stop $PKG

echo "== the owner's messages"
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><string name="url">http://10.0.2.2:8099/app.json</string></map>\n' > work/remote.xml
prefs work/remote.xml aljoud_remote; playlists 0
open SplashActivity 8; seen "back soon"; shot 30-maintenance
sed -i 's/"on":true/"on":false/' work/app.json; kill $SERVER; serve
tap "إعادة المحاولة" exact; seen "hello users"; shot 31-notice

echo "== spare server"
said ' Servers *: moved to a spare' "Did not move to the spare server"

echo "== download"
adb shell am force-stop $PKG; open MoviesActivity 6
tap "Test Movie" && sleep 4; shot 32-details
tap "تحميل" exact
said ' Offline *: Test Movie: state 3' "The movie was not downloaded" 60
open SeriesActivity 5; tap "Test Series" && sleep 4 && tap "تحميل" exact && sleep 1 && shot 33-episodes && tap "كل حلقات"
said ' Offline *: .*الحلقة 2: state 3' "The episodes were not downloaded" 60
kill $SERVER; sleep 1   # from here on there is nothing to stream from
open DownloadsActivity 4; shot 34-downloads
tap "Test Movie" exact && sleep 1 && tap "تشغيل" exact && sleep 9; shot 35-playing
said ' Audio *: decoder ffmpeg' "FFmpeg did not play the AC3 sound"
adb shell dumpsys media_session | grep -m3 -i "state=" || true

echo "== sliding for the volume"
vol() { adb shell cmd media_session volume --stream 3 --get | grep -oE 'volume is [0-9]+' | grep -oE '[0-9]+'; }
adb shell cmd media_session volume --stream 3 --set 5 >/dev/null; A=$(vol)
W=$(adb exec-out screencap -p | python3 -c "import sys,struct;d=sys.stdin.buffer.read(24);print(*struct.unpack('>II',d[16:24]))"); set -- $W
adb shell input swipe $(($1*3/4)) $(($2*7/10)) $(($1*3/4)) $(($2*4/10)) 2500 & sleep 1.8; shot 36-volume; wait $!; B=$(vol); echo "volume $A -> $B"
[ "${B:-0}" -gt "${A:-0}" ] || fail "Sliding did not change the volume"
adb shell input swipe $(($1/4)) $(($2*4/10)) $(($1/4)) $(($2*7/10)) 2500 & sleep 1.8; shot 37-brightness; wait $!

echo "== Stalker"
adb shell am force-stop $PKG; serve; playlists 1; adb logcat -c
open LiveTvActivity 8; said ' Live *: subscription: 2 channels' "The portal's channels did not come"
tap "Portal Channel 2" && sleep 6; shot 38-stalker-live
grep -q 'action=create_link.*ch%2F2_' shots/server.txt || fail "The portal was not asked for the channel's address"
said ' Audio *: decoder ffmpeg' "The portal's channel does not play"
open SeriesActivity 6; tap "Portal Show" && sleep 4 && shot 39-stalker-series && for _ in 1 2 3; do adb shell input swipe 2000 780 2000 200 500; sleep 1; done; shot 39b-episodes; dump; cp shots/ui.xml shots/39b.xml; tap "الحلقة 2" && sleep 6; shot 40-stalker-episode
grep -q 'action=create_link.*series=2' shots/server.txt || fail "The portal was not asked for the episode"

echo "== versions: once two with code 100 are published this also installs one over the other"
adb shell am force-stop $PKG; adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
open VersionsActivity 10; shot 41-versions; said ' Update *: [1-9][0-9]* versions' "The versions were not read"
MINE=$(adb shell dumpsys package $PKG | grep -m1 -oE 'versionName=[0-9.]+' | cut -d= -f2)
OTHER=$(adb logcat -d | grep -oE ' versions: .*' | tail -1 | sed 's/ versions: //; s/, /\n/g' | grep -vx "$MINE" | head -1)
echo "installed $MINE, trying $OTHER"
tap "الإصدار $OTHER" && sleep 1 && shot 42-version-asked && tap "تنزيل وتثبيت" exact
if said " Update *: ready: v$OTHER, code" "The other version was not downloaded" 90; then
  if adb logcat -d | grep -qE " ready: v$OTHER, code 100,"; then
    sleep 4; shot 43-installer; tap "Update" exact; sleep 15
    NOW=$(adb shell dumpsys package $PKG | grep -m1 -oE 'versionName=[0-9.]+' | cut -d= -f2); echo "now $NOW"
    [ "$NOW" = "$OTHER" ] || fail "Version $OTHER was not installed over $MINE"
    adb shell ls $D/aljoud_playlist.xml || fail "The data is gone"
  else
    said ' Update *: saved to Downloads' "The old version was not saved"; sleep 2; shot 43-old-version
    adb shell ls -l /sdcard/Download/ | tee work/dl.txt; grep -q "v$OTHER.apk" work/dl.txt || fail "Not in Downloads"
  fi
fi
open AppsActivity 5; shot 44-apps
adb logcat -d > shots/features-log.txt
if grep -A15 'FATAL EXCEPTION' shots/features-log.txt; then echo "::error::The app crashed"; exit 1; fi
[ $OK = 1 ]
