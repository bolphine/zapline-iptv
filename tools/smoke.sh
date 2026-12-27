#!/usr/bin/env bash
# Opens an installed-from-APK Zapline Stream on an emulator, once new and once with a library in it, and fails if it crashes.
# usage: tools/smoke.sh app.apk outdir
set -u
APK=$1; OUT=$2; PKG=com.zapline.stream; mkdir -p "$OUT"; bad=0
adb root >/dev/null; adb wait-for-device; adb install -r -g "$APK" || exit 1
look() { # name
  sleep "${2:-12}"; adb exec-out screencap -p > "$OUT/$1.png"
  adb logcat -d -b crash > "$OUT/$1.crash.txt"
  if grep -q "$PKG" "$OUT/$1.crash.txt" || ! adb shell pidof $PKG >/dev/null; then echo "::error::crashed at: $1"; cat "$OUT/$1.crash.txt" | head -80; bad=1; fi
  adb logcat -c -b crash
}
start() { adb shell am force-stop $PKG; adb shell am start -W -n $PKG/com.zapline.iptv.stream.StreamActivity | tail -4; }
adb logcat -c -b crash || true
start; look 1-new
# With an addon, something half watched, something finished and a watchlist, as on a phone in use.
U=$(adb shell stat -c %u /data/data/$PKG | tr -d '\r'); adb shell am force-stop $PKG
NOW=$(date +%s)000; T1='{"id":"tt0141842","type":"series","name":"The Sopranos","year":"1999","genres":["Crime","Drama"],"poster":"https://images.metahub.space/poster/small/tt0141842/img","background":"https://images.metahub.space/background/medium/tt0141842/img"}'
T2='{"id":"tt0099785","type":"movie","name":"Home Alone","year":"1990","genres":["Comedy","Family"],"poster":"https://images.metahub.space/poster/small/tt0099785/img","background":"https://images.metahub.space/background/medium/tt0099785/img"}'
H="[{\"t\":$T1,\"s\":1,\"e\":1,\"en\":\"Pilot\",\"p\":3300000,\"d\":3400000,\"u\":$NOW},{\"t\":$T2,\"s\":-1,\"e\":-1,\"en\":\"\",\"p\":900000,\"d\":6000000,\"u\":$NOW}]"
esc() { python3 -c 'import sys,html;print(html.escape(sys.argv[1]))' "$1"; }
{ echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>"; echo "<string name=\"addons\">https://example.com/manifest.json</string>"; echo "<string name=\"torboxKey\">not-a-real-key</string>"; echo "<string name=\"stream.history\">$(esc "$H")</string>"; echo "<string name=\"stream.watchlist\">$(esc "[$T2,$T1]")</string></map>"; } > "$OUT/stream.xml"
adb push "$OUT/stream.xml" /data/local/tmp/s.xml >/dev/null; adb shell "mkdir -p /data/data/$PKG/shared_prefs; cp /data/local/tmp/s.xml /data/data/$PKG/shared_prefs/stream.xml; chown -R $U:$U /data/data/$PKG/shared_prefs; restorecon -R /data/data/$PKG"
start; look 2-home 20
W=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); X=$((${W%x*}/2)); Y=${W#*x}
for i in 1 2 3; do adb shell input swipe $X $((Y*7/10)) $X $((Y*3/10)) 300; sleep 1; done; look 3-scrolled 4
adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell am start -n $PKG/com.zapline.iptv.stream.StreamActivity >/dev/null; look 4-back 4
[ $bad = 0 ] && echo "No crashes."; exit $bad
