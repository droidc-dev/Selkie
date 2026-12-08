cd "$FILES" || exit 1
rm -rf alpine debian alpine.tar.gz debian.tar.gz stx trace.txt; mkdir -p tmp
export HOME="$FILES" TMPDIR="$FILES/tmp" PATH=/system/bin
export PROOT_LOADER="$NATIVE/libproot-loader.so" PROOT_TMP_DIR="$FILES/tmp"
D="$NATIVE/libdroidc.so"
d() { "$D" --root "$FILES/droidc" --dns 1.1.1.1 "$@" 2>&1; echo "droidc exit=$?"; }
echo "== version"; d --version; d --json version
[ -d droidc/deployments ] || [ -f deployed ] || { echo "== switch"; d switch docker.io/library/debian:trixie-slim --insecure-allow-unsigned --links link2symlink | tail -4; touch deployed; }
echo "== status"; d status | head -30
echo "== sizes"; du -sk droidc; df /data | tail -1
[ -f extra.sh ] && . ./extra.sh
