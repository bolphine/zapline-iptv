#!/usr/bin/env bash
# Tries an APK of Zapline Stream on an emulator, and fails if anything goes wrong: opening it new and with a library in it,
# an addon that sends an error clip first, a download, and then all of it again without a connection.
# usage: tools/smoke.sh app.apk outdir
set -u
APK=$1; OUT=$2; PKG=com.zapline.stream; HERE=$(cd "$(dirname "$0")" && pwd); mkdir -p "$OUT"; bad=0
fail() { echo "::error::$1"; bad=1; }
command -v ffmpeg >/dev/null || { sudo apt-get update -qq; sudo apt-get install -y -qq ffmpeg >/dev/null; }
F=$(mktemp -d); v() { ffmpeg -v error -y -f lavfi -i "testsrc2=size=320x180:rate=10:duration=$1" -f lavfi -i "sine=duration=$1" -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 20 -b:v 130k -c:a aac -b:a 32k "$F/$2"; }
v 600 film.mkv; v 5 clip.mkv; SIZE=$(stat -c %s "$F/film.mkv"); echo "film: $SIZE bytes"
python3 "$HERE/smoke_server.py" "$F" "$OUT/asked.txt" & SERVER=$!; trap 'kill $SERVER' EXIT

adb root >/dev/null; adb wait-for-device; adb install -r -g "$APK" || exit 1
look() { # name, seconds to wait first
  sleep "${2:-12}"; adb exec-out screencap -p > "$OUT/$1.png"
  adb logcat -d -b crash > "$OUT/$1.crash.txt"
  if grep -q "$PKG" "$OUT/$1.crash.txt" || ! adb shell pidof $PKG >/dev/null; then fail "crashed at: $1"; head -80 "$OUT/$1.crash.txt"; fi
  adb logcat -c -b crash
}
start() { adb shell am force-stop $PKG; adb shell am start -W -n $PKG/com.zapline.iptv.stream.StreamActivity | tail -4; }
# Where a word or a button's description is on the screen: "x y", or nothing.
where() { for _ in 1 2 3 4 5; do adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb shell cat /sdcard/ui.xml > "$OUT/ui.xml"
  python3 - "$1" "$OUT/ui.xml" <<'P' && return 0
import re, sys, html
s = open(sys.argv[2], errors="replace").read()
for n in re.findall(r"<node [^>]*>", s):
    a = {k: html.unescape(v) for k, v in re.findall(r'([\w-]+)="([^"]*)"', n)}
    if sys.argv[1] == a.get("content-desc") or sys.argv[1] in a.get("text", ""):
        x, y, z, w = map(int, re.findall(r"\d+", a["bounds"])); print((x + z) // 2, (y + w) // 2); sys.exit(0)
sys.exit(1)
P
  sleep 2; done; return 1; }
see() { where "$1" >/dev/null || fail "$2: \"$1\" isn't on the screen"; }
tap() { local p; p=$(where "$1") && adb shell input tap $p || fail "no \"$1\" to tap"; }
# How far season $1 episode $2 was watched: "position duration", in ms.
place() { adb shell cat /data/data/$PKG/shared_prefs/stream.xml | python3 -c "
import sys, re, html, json
m = re.search(r'name=\"stream.history\">(.*?)</string>', sys.stdin.read(), re.S)
print(*next(((w['p'], w['d']) for w in json.loads(html.unescape(m[1])) if (w['s'], w['e']) == ($1, $2)), (0, 0)))"; }
# The emulator's own pop-ups get in the way.
adb shell settings put secure immersive_mode_confirmations confirmed; adb shell settings put global hide_error_dialogs 1
adb logcat -c -b crash || true
start; look 1-new

# With an addon, something half watched, something finished, a watchlist and two downloads to fetch (one of which
# gets the clip first), as on a phone in use.
U=$(adb shell stat -c %u /data/data/$PKG | tr -d '\r'); adb shell am force-stop $PKG
NOW=$(date +%s)000; T1='{"id":"tt0141842","type":"series","name":"The Sopranos","year":"1999","genres":["Crime","Drama"],"poster":"https://images.metahub.space/poster/small/tt0141842/img","background":"https://images.metahub.space/background/medium/tt0141842/img"}'
T2='{"id":"tt0099785","type":"movie","name":"Home Alone","year":"1990","genres":["Comedy","Family"],"poster":"https://images.metahub.space/poster/small/tt0099785/img","background":"https://images.metahub.space/background/medium/tt0099785/img"}'
H="[{\"t\":$T1,\"s\":1,\"e\":1,\"en\":\"Pilot\",\"p\":120000,\"d\":600000,\"u\":$NOW},{\"t\":$T2,\"s\":-1,\"e\":-1,\"en\":\"\",\"p\":5900000,\"d\":6000000,\"u\":1700000000000}]"
OWN="/storage/emulated/0/Android/data/$PKG/files/Movies/The Sopranos S01E02.mkv"; SHARED="/storage/emulated/0/Movies/Zapline/Home Alone (1990).mkv"; X="\"v\":2,\"label\":\"720p\",\"rel\":\"x\",\"src\":\"x\",\"rt\":10,\"id\":-1"
D="[{\"key\":\"tt0141842:1:2\",\"t\":$T1,\"s\":1,\"e\":2,\"en\":\"46 Long\",\"at\":1,\"file\":\"$OWN\",\"url\":\"http://10.0.2.2:8123/film.mkv\",$X},{\"key\":\"tt0099785\",\"t\":$T2,\"s\":-1,\"e\":-1,\"at\":2,\"file\":\"$SHARED\",\"url\":\"http://10.0.2.2:8123/clip.mkv\",$X}]"
esc() { python3 -c 'import sys,html;print(html.escape(sys.argv[1]))' "$1"; }
{ echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>"; echo "<string name=\"addons\">http://10.0.2.2:8123/manifest.json</string>"; echo "<string name=\"torboxKey\">not-a-real-key</string>"; echo "<string name=\"downloads\">$(esc "$D")</string>"; echo "<string name=\"stream.history\">$(esc "$H")</string>"; echo "<string name=\"stream.watchlist\">$(esc "[$T2,$T1]")</string></map>"; } > "$OUT/stream.xml"
adb push "$OUT/stream.xml" /data/local/tmp/s.xml >/dev/null; adb shell "mkdir -p /data/data/$PKG/shared_prefs; cp /data/local/tmp/s.xml /data/data/$PKG/shared_prefs/stream.xml; chown -R $U:$U /data/data/$PKG/shared_prefs; restorecon -R /data/data/$PKG"
start; look 2-home 20
W=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); CX=$((${W%x*}/2)); Y=${W#*x}
for i in 1 2 3; do adb shell input swipe $CX $((Y*7/10)) $CX $((Y*3/10)) 300; sleep 1; done; look 3-scrolled 4
adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell am start -n $PKG/com.zapline.iptv.stream.StreamActivity >/dev/null; look 4-back 4

# The addon's best version is a five-second clip: the same episode has to play from the next one, where it was.
start >/dev/null; sleep 12; tap "Play The Sopranos"; look 5-after-the-clip 40; read -r P L <<< "$(place 1 1)"; echo "S01E01 is at $P of $L"
grep -q "^/clip.mkv" "$OUT/asked.txt" || fail "the clip wasn't tried, so this shows nothing"
[ "$P" -gt 125000 ] && [ "$L" -gt 590000 ] || fail "S01E01 didn't carry on after the clip"
[ "$(place 1 2)" = "0 0" ] || fail "it went on to the next episode"
adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell input keyevent KEYCODE_BACK; sleep 1

for i in $(seq 40); do A=$(adb shell stat -c %s "'$OWN'" 2>/dev/null | tr -d '\r'); B=$(adb shell stat -c %s "'$SHARED'" 2>/dev/null | tr -d '\r'); [ "$A" = "$SIZE" ] && [ "$B" = "$SIZE" ] && break; sleep 3; done
[ "$A" = "$SIZE" ] || fail "the download inside the app isn't there ($A)"; [ "$B" = "$SIZE" ] || fail "the download in the Movies folder isn't there ($B)"
sleep 20; adb shell "find /data/data/$PKG/files/offline /data/data/$PKG/files/titles -type f | head -30"

# On a plane.
adb shell cmd connectivity airplane-mode enable; adb shell svc wifi disable; adb shell svc data disable; sleep 5; : > "$OUT/asked.txt"
start; look 6-offline 6; see "No connection" "without a connection"; tap "Play The Sopranos S01E02"; look 7-offline-playing 30
# The battery dies: no goodbye.
adb shell "kill -9 \$(pidof $PKG)"; sleep 2; read -r P L <<< "$(place 1 2)"; echo "S01E02 is at $P of $L"; [ "$P" -gt 9000 ] && [ "$L" -gt 590000 ] || fail "the place in S01E02 was lost"
start; look 8-offline-again 6; see "Home Alone" "the download in the Movies folder"; tap "Play Home Alone"; look 9-shared-playing 30
adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell input keyevent KEYCODE_BACK; sleep 1
# Ten minutes of a film that's said to last 103: a file on the phone plays all the same.
read -r P L <<< "$(place -1 -1)"; echo "Home Alone is at $P of $L"; [ "$P" -gt 9000 ] && [ "$L" -lt 700000 ] || fail "the download in the Movies folder didn't play"
[ -s "$OUT/asked.txt" ] && fail "it asked the internet for something: $(head -3 "$OUT/asked.txt")"
adb shell cmd connectivity airplane-mode disable; adb shell svc wifi enable; adb shell svc data enable; start >/dev/null; look 10-online 25; where "No connection" >/dev/null && fail "it still says there's no connection"
[ $bad = 0 ] && echo "No crashes, and everything worked."; exit $bad
