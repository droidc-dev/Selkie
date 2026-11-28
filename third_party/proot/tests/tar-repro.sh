#!/bin/sh
# The repro from Selkie #195, run inside a guest: GNU tar with the
# CVE-2025-45582 fix opens each member's parent with
# openat2(RESOLVE_BENEATH), which glibc >= 2.43 no longer emulates.
#   tar-repro.sh [<archive with a hard link and a symlink>]
# Prints TAR-REPRO-OK and exits 0 when extraction works.
set -eu
echo "glibc: $(getconf GNU_LIBC_VERSION 2>/dev/null || echo unknown)"
tar --version | head -n 1
cd "$(mktemp -d)"
# One command per line: set -e ignores a failure inside an && list.
mkdir d
echo hi > d/f
tar czf t.tgz d
rm -r d
tar xzf t.tgz
[ "$(cat d/f)" = hi ]
if [ -n "${1:-}" ]; then
  # d/f, d/e/g (a hard link to d/f) and d/e/link -> ../f
  mkdir x && tar xzf "$1" -C x
  [ "$(cat x/d/e/g)" = hi ] && [ "$(readlink x/d/e/link)" = ../f ] && [ "$(cat x/d/e/link)" = hi ]
fi
echo TAR-REPRO-OK
