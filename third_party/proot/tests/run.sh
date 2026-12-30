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
#  5. rtnl-test: unit test of the NETLINK_ROUTE answers
#     (src/extension/netlink/rtnl.c), then netlink natively and in each proot
#     mode above with PROOT_NETLINK=emulate (as on Android, which denies
#     netlink), also with -i as Selkie passes it, and by default (the host
#     allows netlink, so proot passes it through); the outputs must match.
#     With Go and iproute2 on the machine, also Go's net.Interfaces() from a
#     static binary and `ip addr`.
#  6. link2symlink stat: compare link counts and device/inode identity across
#     stat variants, including statx, file descriptors and the ENOSYS fallback,
#     and a tar roundtrip.
#  7. Hostname from raw uname and libc gethostname, with and without a
#     configured name. Other uname fields must match the host.
#  8. new-mount-api: open_tree, move_mount, fspick and mount_setattr give ENOSYS
#     in each proot mode, and with PROOT_NO_SECCOMP=1 (the ptrace-only path).
#  9. statx-fd: statx on file descriptors, natively, under proot, and under
#     proot with statx answered by SIGSYS (android-seccomp --statx-trap).
# 10. evdev: a controller described in a file and served on a socket, as
#     Selkie does, is an input device to a program under proot in each mode
#     (stat, ioctls, events, rumble, a forked child), and is no device without
#     PROOT_EVDEV.
# 11. tracer-pid: /proc/<pid>/status says "TracerPid: 0" for the processes of a
#     proot, by every name of the file, in each mode, and --sysvipc gives a
#     semaphore and a shared memory segment a parent and child both use.
# 12. unix-dgram: sendto and sendmsg to a socket's path without connecting
#     first, as sd_notify does, natively and in each proot mode, also as Selkie
#     runs proot and to a socket whose host path is too long for sun_path.
# 13. uevent: a NETLINK_KOBJECT_UEVENT socket opens and stays silent where the
#     host refuses it, as Android does (libudev's monitor, so KWin).
# 14. exec32 (x86_64 only): a 32-bit program starts, reads a file of the rootfs
#     and executes itself, and doesn't start without PROOT_LOADER_32.
# 15. chromium: the dumpable flag, a hard-linked program that executes itself
#     through /proc/self/exe, and stat through /proc/self/fd, natively and in
#     each proot mode, also as Selkie runs proot (droidc #344).
# 16. guest-sigsys: a program with a seccomp filter and SIGSYS handler of its
#     own, as Firefox's tabs have, keeps the handler when Android's policy
#     traps the calls libc makes at a thread's start, natively (the kernel is
#     the reference) and in each proot mode (Selkie #355).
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

echo "== rtnl-test"
"$CC" -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all -Wall -Wextra -Werror -I"$SRC" \
  -o "$WORK/rtnl-test" "$HERE/rtnl-test.c" "$SRC/extension/netlink/rtnl.c"
"$WORK/rtnl-test" || rc=1

echo "== openat2-resolve (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/openat2-resolve" "$HERE/openat2-resolve.c"
mkdir "$WORK/native"
"$WORK/openat2-resolve" "$WORK/native" || rc=1
"$CC" -O2 -Wall -Wextra -Werror -o "$WORK/android-seccomp" "$HERE/android-seccomp.c"

echo "== tracer-pid (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/tracer-pid" "$HERE/tracer-pid.c"
"$WORK/tracer-pid" --sysvipc || rc=1
echo "== unix-dgram (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/unix-dgram" "$HERE/unix-dgram.c"
mkdir "$WORK/dgram"
"$WORK/unix-dgram" "$WORK/dgram" || rc=1
echo "== fail-log (the log names the call the seccomp policy refused)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/fail-log" "$HERE/fail-log.c"
: > "$WORK/fail.log"
PROOT_FAIL_LOG="$WORK/fail.log" "$WORK/android-seccomp" --io-setup-trap "$PROOT" -w / -r / "$WORK/fail-log" || rc=1
if grep -q 'io_setup#[0-9]*(0x1234, ' "$WORK/fail.log" && ! grep -q 'readlinkat' "$WORK/fail.log"; then
	echo "ok   log line: $(grep io_setup "$WORK/fail.log" | head -1)"
else
	echo "FAIL the log does not name io_setup:"; cat "$WORK/fail.log"; rc=1
fi
echo "== fail-log (a call PRoot does not translate is logged only with <log>.every)"
: > "$WORK/fail.log"
PROOT_FAIL_LOG="$WORK/fail.log" "$PROOT" -w / -r / "$WORK/fail-log" plain || rc=1
if grep -q io_setup "$WORK/fail.log"; then echo "FAIL logged without the switch"; rc=1; else echo "ok   not logged without the switch"; fi
: > "$WORK/fail.log.every"
PROOT_FAIL_LOG="$WORK/fail.log" "$PROOT" -w / -r / "$WORK/fail-log" plain || rc=1
if grep -q 'io_setup#[0-9]*(0x1234, .*\[exit\]' "$WORK/fail.log"; then
	echo "ok   log line: $(grep io_setup "$WORK/fail.log" | head -1)"
else
	echo "FAIL not logged with the switch:"; cat "$WORK/fail.log"; rc=1
fi
rm -f "$WORK/fail.log.every"
echo "== proc-root (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/proc-root" "$HERE/proc-root.c"
"$WORK/proc-root" || rc=1

echo "== hostname (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/hostname" "$HERE/hostname.c"
host_name=$(uname -n)
"$WORK/hostname" "$host_name" > "$WORK/uts.native" || rc=1

echo "== new-mount-api (built; it has no native run: the kernel answers these calls itself)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/new-mount-api" "$HERE/new-mount-api.c"
echo "== statx-fd (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/statx-fd" "$HERE/statx-fd.c"
mkdir "$WORK/statx-native"
"$WORK/statx-fd" "$WORK/statx-native" || rc=1

echo "== link2symlink stat (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/link2symlink-stat" "$HERE/link2symlink-stat.c"
if "$WORK/link2symlink-stat" --null-probe; then export SELKIE_STATX_NULL_SUPPORTED=1; fi
mkdir "$WORK/stat-native"
"$WORK/link2symlink-stat" "$WORK/stat-native" || rc=1

echo "== chromium (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/chromium" "$HERE/chromium.c"
mkdir "$WORK/chromium-native"
"$WORK/chromium" "$WORK/chromium-native" || rc=1

echo "== guest-sigsys (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/guest-sigsys" "$HERE/guest-sigsys.c"
"$WORK/guest-sigsys" || rc=1
# proot's exit status doesn't always tell that a signal ended the program, so its last line must.
guest_sigsys() {
  local name=$1; shift
  echo "== guest-sigsys ($name)"
  "$@" /guest-sigsys --proot | tee "$WORK/guest-sigsys.out" || rc=1
  grep -q '^guest-sigsys: all passed$' "$WORK/guest-sigsys.out" || { echo "FAIL: it did not finish"; rc=1; }
}

# Interface order within a dump, and IPv6 addresses within a link, may differ: compare sorted.
echo "== netlink (native)"
"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/netlink" "$HERE/netlink.c"
"$WORK/netlink" > "$WORK/netlink.out" || { cat "$WORK/netlink.out"; rc=1; }
sort "$WORK/netlink.out" > "$WORK/netlink.native"
cat "$WORK/netlink.native"
# Compare stdin, sorted, with the native output file $1.
same() {
  if sort | diff -u "$1" -; then echo "same as native"; else echo "FAIL: differs from native"; return 1; fi
}

# Selkie also sets PROOT_L2S_DIR, a host directory outside the rootfs. It is bound here at its own
# path, because link2symlink's files must be reachable from the guest (Selkie #168).
for mode in plain l2s l2s-dir android; do
  echo "== openat2-resolve (proot, $mode)"
  R=$WORK/rootfs-$mode
  mkdir -p "$R/proc" "$R/tmp/s"
  cp "$WORK/openat2-resolve" "$R/"
  cp "$WORK/proc-root" "$R/"
  cp "$WORK/link2symlink-stat" "$R/"
  mkdir "$R/tmp/stat"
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
  echo "== link2symlink stat (proot, $mode)"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /link2symlink-stat /tmp/stat || rc=1
  cp "$WORK/tracer-pid" "$R/"
  echo "== tracer-pid (proot, $mode, --sysvipc)"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" --sysvipc /tracer-pid --proot --sysvipc || rc=1
  cp "$WORK/unix-dgram" "$R/"
  mkdir "$R/tmp/dgram"
  echo "== unix-dgram (proot, $mode)"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /unix-dgram /tmp/dgram || rc=1
  cp "$WORK/chromium" "$R/"
  mkdir "$R/tmp/chromium"
  echo "== chromium (proot, $mode)"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /chromium /tmp/chromium || rc=1
  cp "$WORK/guest-sigsys" "$R/"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    guest_sigsys "proot, $mode" "${run[@]}" "${args[@]}"
  cp "$WORK/new-mount-api" "$R/"
  echo "== new-mount-api (proot, $mode)"
  PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /new-mount-api || rc=1
  cp "$WORK/netlink" "$R/"
  echo "== netlink (proot, $mode, PROOT_NETLINK=emulate)"
  PROOT_NETLINK=emulate PROOT_L2S_DIR=$([[ $mode == l2s-dir ]] && echo "$WORK/l2s") \
    "${run[@]}" "${args[@]}" /netlink | same "$WORK/netlink.native" || rc=1
done

R=$WORK/rootfs-plain
cp "$WORK/hostname" "$R/"
echo "== hostname (proot, with and without overrides)"
env -u PROOT_HOSTNAME "$PROOT" -w / -r "$R" /hostname "$host_name" \
  | diff -u "$WORK/uts.native" - || rc=1
PROOT_HOSTNAME=selkie "$PROOT" -i 1000:1000 -w / -r "$R" /hostname selkie \
  | diff -u "$WORK/uts.native" - || rc=1
PROOT_NO_SECCOMP=1 PROOT_HOSTNAME=work "$PROOT" -0 -w / -r "$R" /hostname work \
  | diff -u "$WORK/uts.native" - || rc=1

# A host path longer than sun_path's 108 bytes behind a short guest path.
long="$WORK/$(printf 'long-%.0s' {1..24})"
unix_dgram() {
  local name=$1; shift
  echo "== unix-dgram ($name)"
  rm -rf "$R/tmp/dgram" "$long" && mkdir "$R/tmp/dgram" "$long"
  "$@" -w / -r "$R" -b /proc /unix-dgram /tmp/dgram || rc=1
  echo "== unix-dgram ($name, a host path too long for sun_path)"
  "$WORK/unix-dgram" --host "$long" "$(command -v env)" "$@" \
    -w / -r "$R" -b /proc -b "$long:/run" /unix-dgram --at /run/notify || rc=1
}
unix_dgram "proot" "$PROOT"
unix_dgram "proot -i 1000:1000 --link2symlink, as Selkie runs it" "$PROOT" -i 1000:1000 --link2symlink
unix_dgram "proot, PROOT_NETLINK=emulate, as on Android" env PROOT_NETLINK=emulate "$PROOT" -i 1000:1000 --link2symlink
unix_dgram "proot, PROOT_NO_SECCOMP=1" env PROOT_NO_SECCOMP=1 "$PROOT"
if compgen -G "$WORK/proot-*-??????" > /dev/null; then echo "FAIL: proot left links behind"; rc=1; fi

echo "== new-mount-api (proot, PROOT_NO_SECCOMP=1)"
PROOT_NO_SECCOMP=1 "$PROOT" -w / -r "$R" /new-mount-api || rc=1

echo "== link2symlink stat (proot -i 1000:1000)"
mkdir "$R/tmp/stat-id"
"$PROOT" -i 1000:1000 --link2symlink -w / -r "$R" -b /proc \
  /link2symlink-stat /tmp/stat-id || rc=1

echo "== chromium (proot -i 1000:1000 --sysvipc --link2symlink, as Selkie runs it)"
mkdir "$R/tmp/chromium-id" "$R/tmp/chromium-ptrace"
"$PROOT" -i 1000:1000 --sysvipc --link2symlink -w / -r "$R" -b /proc /chromium /tmp/chromium-id || rc=1
echo "== chromium (proot --link2symlink, PROOT_NO_SECCOMP=1)"
PROOT_NO_SECCOMP=1 "$PROOT" --link2symlink -w / -r "$R" -b /proc /chromium /tmp/chromium-ptrace || rc=1

guest_sigsys "proot -i 1000:1000 --sysvipc --link2symlink, as Selkie runs it" \
  "$PROOT" -i 1000:1000 --sysvipc --link2symlink -w / -r "$R" -b /proc
guest_sigsys "proot, PROOT_NO_SECCOMP=1" env PROOT_NO_SECCOMP=1 "$PROOT" -w / -r "$R" -b /proc

echo "== link2symlink stat (statx ENOSYS fallback)"
mkdir "$R/tmp/stat-fallback"
PROOT_NO_SECCOMP=1 "$WORK/android-seccomp" --statx-enosys "$PROOT" --link2symlink \
  -w / -r "$R" -b /proc /link2symlink-stat /tmp/stat-fallback || rc=1

cp "$WORK/statx-fd" "$R/"
mkdir -p "$R/tmp/statx"
echo "== statx-fd (proot)"
"$PROOT" -w / -r "$R" -b /proc /statx-fd /tmp/statx || rc=1
echo "== statx-fd (proot --link2symlink)"
"$PROOT" --link2symlink -w / -r "$R" -b /proc /statx-fd /tmp/statx || rc=1
echo "== statx-fd (proot, statx answered with SIGSYS, Selkie #340)"
"$WORK/android-seccomp" --statx-trap "$PROOT" -w / -r "$R" -b /proc /statx-fd /tmp/statx || rc=1
echo "== statx-fd (proot --link2symlink, statx answered with SIGSYS)"
"$WORK/android-seccomp" --statx-trap "$PROOT" --link2symlink -w / -r "$R" -b /proc /statx-fd /tmp/statx || rc=1
echo "== statx-fd (proot, statx answered with SIGSYS, PROOT_NO_SECCOMP=1)"
PROOT_NO_SECCOMP=1 "$WORK/android-seccomp" --statx-trap "$PROOT" -w / -r "$R" -b /proc /statx-fd /tmp/statx || rc=1

"$CC" -static -O2 -Wall -Wextra -Werror -o "$WORK/evdev" "$HERE/evdev.c"
cp "$WORK/evdev" "$R/"
mkdir -p "$R/dev/input" "$WORK/input"
# The test's own host plays Selkie; $1 names the mode and the rest is the launcher before proot's own arguments.
evdev() {
  local name=$1; shift
  echo "== evdev ($name)"
  "$WORK/evdev" host "$WORK/input" -- env PROOT_EVDEV="$WORK/input" "$@" \
    -w / -r "$R" -b /proc -b "$WORK/input:/dev/input" /evdev client || rc=1
}
evdev "proot" "$PROOT"
evdev "proot -i 1000:1000 --link2symlink, as Selkie runs it" "$PROOT" -i 1000:1000 --link2symlink
evdev "proot -0" "$PROOT" -0
evdev "proot, PROOT_NO_SECCOMP=1" env PROOT_NO_SECCOMP=1 "$PROOT"
evdev "proot, creat and openat2 blocked by seccomp" "$WORK/android-seccomp" "$PROOT"
evdev "proot, statx answered with SIGSYS" "$WORK/android-seccomp" --statx-trap "$PROOT"
evdev "proot, statx answered with SIGSYS, PROOT_NO_SECCOMP=1" env PROOT_NO_SECCOMP=1 "$WORK/android-seccomp" --statx-trap "$PROOT"
echo "== evdev (proot without PROOT_EVDEV: the description is a plain file, and the client must say so)"
if "$WORK/evdev" host "$WORK/input" -- env -u PROOT_EVDEV "$PROOT" -w / -r "$R" -b /proc \
    -b "$WORK/input:/dev/input" /evdev client > "$WORK/evdev.off" 2>&1; then
  echo "FAIL: the client passed with the emulation off"; rc=1
fi

echo "== link2symlink tar roundtrip"
mkdir "$WORK/tar" "$WORK/tar-l2s"
PROOT_L2S_DIR="$WORK/tar-l2s" "$PROOT" --link2symlink -r / -w "$WORK/tar" /bin/sh -ec '
  mkdir source extracted
  printf "hard link\n" > source/a
  ln source/a source/b
  tar -cf links.tar -C source .
  tar -xf links.tar -C extracted
  test "$(stat -c %h extracted/a)" = 2
  test "$(stat -c %d:%i extracted/a)" = "$(stat -c %d:%i extracted/b)"
' || rc=1

echo "== netlink (proot -i 1000:1000 --link2symlink, PROOT_NETLINK=emulate)"
PROOT_NETLINK=emulate "$PROOT" -i 1000:1000 --link2symlink -w / -r "$R" -b /proc /netlink \
  | same "$WORK/netlink.native" || rc=1
"$CC" -static -O2 -Wall -Wextra -Werror -o "$R/uevent" "$HERE/uevent.c"
echo "== uevent (the host refuses it)"
if "$WORK/android-seccomp" --no-uevent "$R/uevent" > /dev/null 2>&1; then echo "FAIL: the test host didn't refuse it"; rc=1; fi
# seccomp's refusal comes before proot can change the call, unless proot runs without seccomp itself.
# (Android's own comes from SELinux, inside the call, so proot is always first there.)
echo "== uevent (proot, PROOT_NO_SECCOMP=1 PROOT_NETLINK=emulate, the host refuses it)"
PROOT_NO_SECCOMP=1 PROOT_NETLINK=emulate "$WORK/android-seccomp" --no-uevent "$PROOT" -w / -r "$R" -b /proc /uevent || rc=1
echo "== uevent (proot -i 1000:1000 --link2symlink, PROOT_NETLINK=emulate)"
PROOT_NETLINK=emulate "$PROOT" -i 1000:1000 --link2symlink -w / -r "$R" -b /proc /uevent || rc=1
echo "== netlink (proot, default: the host allows netlink)"
"$PROOT" -w / -r "$R" -b /proc /netlink | same "$WORK/netlink.native" || rc=1

if [[ $(uname -m) == x86_64 ]]; then
  "$CC" -m32 -static -nostdlib -ffreestanding -fno-pie -no-pie -fno-stack-protector -O2 -Wall -Wextra -Werror \
    -o "$R/exec32" "$HERE/exec32.c"
  echo "a 32-bit program read this" > "$R/exec32.txt"
  exec32() {
    local name=$1; shift
    echo "== exec32 ($name)"
    if [[ $("$@" -w / -r "$R" /exec32 | grep -c "a 32-bit program read this") == 2 ]]; then echo "ok   ran twice"
    else echo "FAIL: a 32-bit program did not run"; rc=1; fi
  }
  exec32 "proot" env PROOT_LOADER_32="$OUT/proot-loader32" "$PROOT"
  exec32 "proot -i 1000:1000 --link2symlink, as Selkie runs it" \
    env PROOT_LOADER_32="$OUT/proot-loader32" "$PROOT" -i 1000:1000 --link2symlink
  exec32 "proot, PROOT_NO_SECCOMP=1" env PROOT_NO_SECCOMP=1 PROOT_LOADER_32="$OUT/proot-loader32" "$PROOT"
  echo "== exec32 (proot without PROOT_LOADER_32: the test must notice)"
  if env -u PROOT_LOADER_32 "$PROOT" -w / -r "$R" /exec32 > /dev/null 2>&1; then echo "FAIL: it ran"; rc=1; fi
fi

if command -v go > /dev/null; then
  echo "== Go net.Interfaces(), static (native, then proot with PROOT_NETLINK=emulate)"
  CGO_ENABLED=0 go build -o "$R/interfaces" "$HERE/interfaces.go"
  "$R/interfaces" | sort > "$WORK/interfaces.native" || rc=1
  cat "$WORK/interfaces.native"
  PROOT_NETLINK=emulate "$PROOT" -w / -r "$R" -b /proc /interfaces | same "$WORK/interfaces.native" || rc=1
fi

if command -v ip > /dev/null; then
  # Names, families and addresses; the emulation can't know routes' metrics or qdiscs.
  ip_addr() { "$@" ip -o addr | awk '{ print $2, $3, $4 }'; }
  echo "== ip addr (native, then proot -r / with PROOT_NETLINK=emulate)"
  ip_addr env | sort > "$WORK/ip.native"
  cat "$WORK/ip.native"
  ip_addr env PROOT_NETLINK=emulate "$PROOT" -r / | same "$WORK/ip.native" || rc=1
fi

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
