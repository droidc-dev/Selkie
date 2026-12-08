# armv7 spike (droidc-dev/Selkie#329)

Throwaway; not for merge. Results are on the issue. Everything was built in a throwaway container with NDK r28c.

- `droidc-arm-platform.patch`: the engine change needed to accept `armv7l`, against droidc d38f478.
- `build-rust.sh`: engine, shims and compositor for armv7 (Rust 1.100.1, zig, cargo-zigbuild).
- `build-apk.sh`, `AndroidManifest.xml`, `Main.java`: the test app. It runs `assets/spike/run.sh` in the app sandbox; put
  `lib*.so` in `lib/`.
- `run.sh`: proot with Alpine and Debian rootfs tarballs. `run-engine.sh`: the engine deploys Debian.
  `run-supervise.sh` (sent as `extra.sh` with `launch.sh`): a supervised shell in that deployment.
- `stx.c`: shows the statx bug fixed by `third_party/proot/patches/0008-statx-seccomp-trap-dirfd.patch`.
