#!/usr/bin/env bash
# Host tests of Selkie's proot patches (see ../README.md, "Tests").
#
#   third_party/proot/tests/run.sh <outdir> [<glibc-2.43-rootfs>]
#
# <outdir> is what `build.sh <outdir> host` wrote (proot, proot-loader and the
# proot-src tarball). Runs, on the machine's own kernel:
#  1. openat2-how-test: unit test of the openat2 argument checks
#     (src/syscall/openat2.h in the patched tree);
#  2. openat2-resolve natively (the kernel is the reference), then under proot,
#     with and without --link2symlink (Selkie always passes it), in a rootfs
#     that is not "/" so untranslated paths would fail;
#  3. given a rootfs with glibc >= 2.43 and GNU tar (Fedora 44 or later), the
#     tar repro from Selkie #195 under proot --link2symlink.
set -euo pipefail
OUT=$(cd "${1:?usage: $0 <outdir> [rootfs]}" && pwd)
ROOTFS=${2:-}
HERE=$(cd "$(dirname "$0")" && pwd)
CC=${CC:-gcc}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
export PROOT_LOADER=$OUT/proot-loader PROOT_TMP_DIR=$WORK
PROOT=$OUT/proot
rc=0

echo "== openat2-how-test"
mkdir "$WORK/src"
tar -xzf "$OUT"/proot-src-*.tar.gz -C "$WORK/src"
SRC=$(echo "$WORK"/src/proot-src-*/proot/src)
"$CC" -O2 -Wall -Wextra -Werror -I"$SRC" -o "$WORK/how-test" "$HERE/openat2-how-test.c"
"$WORK/how-test" || rc=1

echo "== openat2-resolve (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/openat2-resolve" "$HERE/openat2-resolve.c"
mkdir "$WORK/native"
"$WORK/openat2-resolve" "$WORK/native" || rc=1

for l2s in "" "--link2symlink"; do
  echo "== openat2-resolve (proot ${l2s:-without --link2symlink})"
  R=$WORK/rootfs${l2s:+-l2s}
  mkdir -p "$R/proc" "$R/tmp/s"
  cp "$WORK/openat2-resolve" "$R/"
  "$PROOT" $l2s -w / -r "$R" -b /proc /openat2-resolve /tmp/s --proot || rc=1
done

if [[ -n $ROOTFS ]]; then
  echo "== tar in a glibc 2.43 guest (Selkie #195)"
  mkdir -p "$WORK/mk/d/e"
  echo hi > "$WORK/mk/d/f"
  ln "$WORK/mk/d/f" "$WORK/mk/d/e/g"
  ln -s ../f "$WORK/mk/d/e/link"
  tar -czf "$ROOTFS/tmp/selkie-t.tgz" -C "$WORK/mk" d
  cp "$HERE/tar-repro.sh" "$ROOTFS/tmp/selkie-tar-repro.sh"
  "$PROOT" --link2symlink -w / -r "$ROOTFS" -b /proc -b /dev \
      /bin/sh /tmp/selkie-tar-repro.sh /tmp/selkie-t.tgz || rc=1
fi

[[ $rc == 0 ]] && echo "all proot host tests passed" || echo "proot host tests FAILED"
exit $rc
