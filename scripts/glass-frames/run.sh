#!/usr/bin/env bash
# One build's frame captures (android-glass-ui PERFORMANCE.md → Measuring, step 3).
# Usage: run.sh <label> <apk|-> <sample query> <blur on|off> <gestures>
#   e.g. run.sh B app-preview.apk "screen=home&state=setup" on 6
# Appends one JSON line per gesture to results.jsonl; table.py summarises it.
# Set ADB_SERIAL; override launch/swipe_up/restore in measure.env to drive the device another way.
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
PKG=dev.camilo.st2mode.preview
launch() { adb -s "$ADB_SERIAL" shell am start -W -a android.intent.action.VIEW \
  -d "'moonmode-sample://sample?$1&theme=dark&blur=$2'" $PKG >/dev/null; }
swipe_up() { adb -s "$ADB_SERIAL" shell input swipe 360 1200 360 500 650; }  # 720x1600 screen
restore() { for _ in 1 2; do adb -s "$ADB_SERIAL" shell input swipe 360 400 360 1500 150; sleep .5; done; }
[ -f "$D/measure.env" ] && source "$D/measure.env"
label=$1 apk=$2 query=$3 blur=$4 n=$5
A="adb -s $ADB_SERIAL"
if [ "$apk" != "-" ]; then
  $A install -r -d "$apk" >/dev/null
  $A shell cmd package compile -m speed -f $PKG >/dev/null
fi
$A shell am force-stop $PKG
launch "$query" "$blur"; sleep 3
swipe_up; sleep 1; restore; sleep 1   # warm-up gesture, excluded
mkdir -p "$D/raw"
for i in $(seq 1 "$n"); do
  $A shell dumpsys gfxinfo $PKG reset >/dev/null
  swipe_up; sleep 1
  raw="$D/raw/$label-$i-$(date +%s).txt"
  $A shell dumpsys gfxinfo $PKG framestats > "$raw"
  python3 -I "$D/parse.py" "$raw" "$label" >> "$D/results.jsonl"
  restore; sleep 1
done
