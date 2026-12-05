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
#     without and with --link2symlink (Selkie always passes it), also with
#     PROOT_L2S_DIR as Selkie sets it, and with creat(2) and openat2(2) blocked
#     by seccomp as Android does on x86_64 (android-seccomp.c), in a rootfs
#     that is not "/" so untranslated paths would fail;
#  3. given a rootfs with glibc >= 2.43 and GNU tar (Fedora 44 or later), the
#     tar repro from Selkie #195 under proot --link2symlink, then again under
#     android-seccomp.
#  4. proc-root natively and in each proot mode above, checking traced and
#     untraced processes, readlink, followed opens and no-follow opens.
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
"$CC" -O2 -Wall -Wextra -Werror -o "$WORK/android-seccomp" "$HERE/android-seccomp.c"

echo "== proc-root (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/proc-root" "$HERE/proc-root.c"
"$WORK/proc-root" || rc=1

# Selkie also sets PROOT_L2S_DIR, a host directory outside the rootfs. It is bound here at its own
# path, because link2symlink's files must be reachable from the guest (Selkie #168).
for mode in plain l2s l2s-dir android; do
  echo "== openat2-resolve (proot, $mode)"
  R=$WORK/rootfs-$mode
  mkdir -p "$R/proc" "$R/tmp/s"
  cp "$WORK/openat2-resolve" "$R/"
  cp "$WORK/proc-root" "$R/"
  args=(-w / -r "$R" -b /proc)
  run=("$PROOT")
  case $mode in
    l2s) args+=(--link2symlink) ;;
    android) args+=(--link2symlink); run=("$WORK/android-seccomp" "$PROOT") ;;
    l2s-dir) mkdir -p "$WORK/l2s"; args+=(--link2symlink -b "$WORK/l2s") ;;
  esac
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /openat2-resolve /tmp/s --proot || rc=1
  echo "== proc-root (proot, $mode)"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /proc-root || rc=1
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

  # Android's app seccomp policy blocks creat(2), which makes the archive, and openat2(2) on x86_64.
  echo "== tar again, with creat(2) and openat2(2) blocked by seccomp as on x86_64 Android"
  "$WORK/android-seccomp" "$PROOT" --link2symlink -w / -r "$ROOTFS" -b /proc -b /dev \
      /bin/sh /tmp/selkie-tar-repro.sh /tmp/selkie-t.tgz || rc=1
fi

[[ $rc == 0 ]] && echo "all proot host tests passed" || echo "proot host tests FAILED"
exit $rc
