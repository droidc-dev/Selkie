#!/usr/bin/env bash
# Runs on the CI emulator: installs an APK that carries one Linux app, starts it from its icon, and waits for the
# app to show its first window. usage: one-app.sh <apk-dir> <out-dir>
set -u
APKS=${1:?apk dir} OUT=${2:?out dir}
PKG=$(sed -n 's/^applicationId=//p' one-app/modrinth.properties)
SAYS=$(sed -n 's/^says=//p' one-app/modrinth.properties)
mkdir -p "$OUT"

adb shell settings put global settings_enable_monitor_phantom_procs false
adb shell settings put system accelerometer_rotation 0
adb shell wm size 1280x800
adb shell wm density 160
adb install -r "$APKS"/*.apk || exit 1
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb logcat -c
adb logcat -v threadtime >"$OUT/logcat.txt" &
LOGCAT=$!

shot() { adb exec-out screencap -p >"$OUT/$1.png"; }
own() { adb shell run-as "$PKG" "$@"; }
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1
start=$SECONDS rc=1
while ((SECONDS - start < 2400)); do
  sleep 20
  shot now
  if [[ ! -f $OUT/opened.png ]] && adb shell dumpsys activity activities | grep -q "topResumedActivity.*$PKG.*AppActivity"; then
    echo "installed after $((SECONDS - start)) s"; cp "$OUT/now.png" "$OUT/opened.png"
  fi
  said=$(tesseract "$OUT/now.png" - 2>/dev/null)
  if grep -q "didn't work" <<<"$said"; then break; fi
  if grep -qF "$SAYS" <<<"$said"; then echo "the app is there after $((SECONDS - start)) s"; rc=0; break; fi
done
shot final
echo "--- the screen says"
tesseract "$OUT/final.png" - 2>/dev/null | grep -v '^[[:space:]]*$' || true
# The app has to be running, not only Selkie's window for it.
adb shell ps -A -o PID,USER,RSS,ARGS | tee "$OUT/ps.txt" | grep squashfs-root || { echo "the app isn't running" >&2; rc=1; }
for log in desktop droidc user-services host-link; do own cat "cache/$log.log" >"$OUT/$log.log" 2>&1 || true; done
own du -sm files cache | tee "$OUT/du.txt"
kill "$LOGCAT"
if ((rc)); then
  grep -E " OneApp |AndroidRuntime" "$OUT/logcat.txt" | tail -n 40
  for log in desktop droidc host-link; do echo "--- $log"; tail -n 40 "$OUT/$log.log"; done
fi
exit "$rc"
