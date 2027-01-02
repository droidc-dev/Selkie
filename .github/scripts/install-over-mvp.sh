#!/usr/bin/env bash
# Runs on a CI emulator: installs an MVP-signed APK (as `latest` is), then the same app signed by
# sign-rotated.sh (as a release is) over it, and checks that Android accepts it and keeps the app's
# data. Then checks that the MVP-signed APK can't go back over it. See docs/signing.md (#416).
# usage: install-over-mvp.sh <mvp-signed.apk> <rotated.apk>
set -euo pipefail
mvp=${1:?MVP-signed apk}; rotated=${2:?rotated apk}
pkg=io.github.keplersj.selkie
marker=/data/data/$pkg/files/containers/install-over-mvp

fail() { echo "::error::$*" >&2; exit 1; }
# Android drops a package's uid and first install time with its data, so they tell an update from a reinstall.
identity() { adb shell dumpsys package "$pkg" | tr -d '\r' | { grep -oE '(userId|appId|firstInstallTime)=.*' || true; } | sort -u; }
signature() { adb shell dumpsys package "$pkg" | tr -d '\r' | sed -nE 's/.*(signatures:\[[^]]*\]).*/\1/p' | sort -u; }

echo "Android $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb uninstall "$pkg" >/dev/null 2>&1 || true
adb install "$mvp"

# Release builds aren't debuggable, so run-as can't write the file. Not every image allows root.
adb root || true
sleep 3 # adbd restarts as root
adb wait-for-device
rooted=false
if [ "$(adb shell id -u | tr -d '\r')" = 0 ]; then
  rooted=true
  adb shell "mkdir -p ${marker%/*} && echo kept > $marker"
else
  echo "No root on this image: checking the uid and first install time only"
fi
check_kept() {
  [ "$(identity)" = "$before" ] || fail "$1: the app was reinstalled, not updated: $(identity)"
  if $rooted; then
    [ "$(adb shell cat "$marker" | tr -d '\r')" = kept ] || fail "$1: the app's files are gone"
  fi
}
before=$(identity)
old=$(signature)
if [ -z "$before" ] || [ -z "$old" ]; then fail "couldn't read the installed package's state"; fi
echo "$before"

adb install -r "$rotated" || fail "Android refused a release-signed APK over an MVP-signed one"
check_kept "release over MVP"
new=$(signature)
[ "$new" != "$old" ] || fail "the signer didn't change: $new"
echo "Installed over the MVP build, data kept. Signer $old -> $new"

if adb install -r "$mvp"; then
  fail "an MVP-signed APK went back over a release"
fi
check_kept "MVP over release"
echo "The MVP build was refused over the release, data kept"
