# usage: launch.sh <log>  (extra.sh from stdin)
S=/tmp/claude-1000/s/419762521903/scratchpad/spike; A=~/Android/Sdk/platform-tools/adb; T=10.20.242.8:5555; PKG=dev.selkie.armv7spike
$A -s $T shell "run-as $PKG sh -c 'cat > files/extra.sh'"
$A -s $T shell am force-stop $PKG; $A -s $T logcat -c; $A -s $T shell am start -n $PKG/.Main >/dev/null
timeout 480 sh -c "$A -s $T logcat -v raw -s SPIKE:* | tee $S/$1 | grep -m1 -qE '^(DONE|FAILED)'"; echo waited=$?
