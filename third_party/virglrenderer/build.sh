#!/usr/bin/env bash
# Build virglrenderer's Venus render server for Selkie.
#
#   third_party/virglrenderer/build.sh <outdir> <abi>      abi: arm64-v8a | x86_64
#
# Outputs <outdir>/libvirgl_test_server.so and <outdir>/libvirgl_render_server.so: stripped
# executables, named as libraries so Android unpacks them next to the app's other native code.
# Everything is downloaded at build time (see source.env); patches/ go on top. See README.md.
# Needs meson, ninja, pkg-config, git, curl and the NDK. Environment overrides:
#   NDK          Android NDK root (default /opt/android-ndk)
#   VIRGL_API    Android API level (default 29, Selkie's minimum)
set -euo pipefail

usage() { echo "usage: $0 <outdir> <arm64-v8a|x86_64>" >&2; exit 2; }
[[ $# -eq 2 ]] || usage
OUTDIR=$(mkdir -p "$1" && cd "$1" && pwd)
ABI=$2
HERE=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=source.env
. "$HERE/source.env"
API=${VIRGL_API:-29}
NDK=${NDK:-${ANDROID_NDK_ROOT:-/opt/android-ndk}}

case $ABI in
  arm64-v8a) TRIPLE=aarch64-linux-android; CPU=aarch64 ;;
  x86_64) TRIPLE=x86_64-linux-android; CPU=x86_64 ;;
  *) usage ;;
esac
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
[[ -x $TC/$TRIPLE$API-clang ]] || { echo "no $TRIPLE$API-clang in the NDK at $NDK" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# What a tree holds, whatever archive it came in: every file's digest, in name order.
tree_digest() { (cd "$1" && find . -type f | LC_ALL=C sort | xargs -d '\n' sha256sum | sha256sum | cut -c1-64); }

# --- sources -----------------------------------------------------------------
mkdir "$WORK/virgl"
for url in $VIRGL_URLS; do
  if curl -fsSL --retry 2 -o "$WORK/virgl.tar.bz2" "$url" &&
     tar -xjf "$WORK/virgl.tar.bz2" -C "$WORK/virgl" --strip-components=1 2>/dev/null &&
     [[ $(tree_digest "$WORK/virgl") == "$VIRGL_TREE_SHA256" ]]; then
    VIRGL_FROM=$url
    break
  fi
  echo "not usable: $url" >&2
  rm -rf "$WORK/virgl"; mkdir "$WORK/virgl"
done
[[ -n ${VIRGL_FROM:-} ]] || { echo "no source for virglrenderer $VIRGL_VERSION matched its digest" >&2; exit 1; }
echo "virglrenderer $VIRGL_VERSION from $VIRGL_FROM"
for p in "$HERE"/patches/*.patch; do
  echo "applying $(basename "$p")"
  patch -d "$WORK/virgl" -p1 --no-backup-if-mismatch < "$p" >/dev/null
done

git init -q "$WORK/epoxy"
git -C "$WORK/epoxy" fetch -q --depth 1 https://github.com/anholt/libepoxy "$EPOXY_COMMIT"
git -C "$WORK/epoxy" -c advice.detachedHead=false checkout -q FETCH_HEAD
[[ $(git -C "$WORK/epoxy" rev-parse HEAD) == "$EPOXY_COMMIT" ]] || { echo "libepoxy is not at $EPOXY_COMMIT" >&2; exit 1; }

# --- toolchain ---------------------------------------------------------------
PREFIX=$WORK/prefix
cat > "$WORK/pkg-config" <<PC
#!/bin/sh
# Only what this build made: nothing of the build machine's is for Android.
PKG_CONFIG_LIBDIR=$PREFIX/lib/pkgconfig exec pkg-config "\$@"
PC
chmod +x "$WORK/pkg-config"
cat > "$WORK/cross.txt" <<CROSS
[binaries]
c = '$TC/$TRIPLE$API-clang'
cpp = '$TC/$TRIPLE$API-clang++'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
pkg-config = '$WORK/pkg-config'
[host_machine]
system = 'android'
cpu_family = '$CPU'
cpu = '$CPU'
endian = 'little'
CROSS

# --- build -------------------------------------------------------------------
meson setup "$WORK/build-epoxy" "$WORK/epoxy" --cross-file "$WORK/cross.txt" --prefix "$PREFIX" --libdir lib \
  --buildtype release -Ddefault_library=static -Dglx=no -Dx11=false -Degl=yes -Dtests=false >/dev/null
ninja -C "$WORK/build-epoxy" install >/dev/null

# Venus only: no GL platform, libvulkan loaded at run time (Android's own), one process per client.
meson setup "$WORK/build" "$WORK/virgl" --cross-file "$WORK/cross.txt" --prefix /nonexistent --libdir lib \
  --buildtype release -Ddefault_library=static -Dvenus=true -Dvulkan-dload=true -Dplatforms=egl \
  -Dtests=false >/dev/null
ninja -C "$WORK/build" vtest/virgl_test_server server/virgl_render_server

"$TC/llvm-strip" -o "$OUTDIR/libvirgl_test_server.so" "$WORK/build/vtest/virgl_test_server"
"$TC/llvm-strip" -o "$OUTDIR/libvirgl_render_server.so" "$WORK/build/server/virgl_render_server"
ls -l "$OUTDIR"/libvirgl_*.so
