# Selkie

Selkie is an Android app that runs unmodified **bootc container images** (first target: Bluefin LTS
arm64 on a Samsung Galaxy Tab S11, Android 16) under [proot](https://proot-me.github.io/), without root.

The engine is **droidc**, a separate static Rust binary (`keplersj/droidc`). Selkie launches it as a
subprocess and talks to it with newline-delimited JSON on stdout; Selkie itself is the Kotlin / Jetpack
Compose frontend: image picker, progress, status, a Termux-based terminal, a foreground service that
keeps everything alive, and the proot launch logic.

License: MIT (see `LICENSE`). Bundled proot is GPL-2.0-or-later; see About in the app.

## How it works (short)

1. `droidc switch <ref>` pulls the image, verifies its signature, unpacks it to `filesDir/droidc/deployments/<id>/rootfs`.
2. `droidc shell-spec --json` says how to enter it; Selkie adds Android binds and runs `libproot.so`.
3. The shell is `droidc supervise -- /bin/bash -l` inside the guest, in a Termux `TerminalView`.
4. The desktop is `droidc supervise --session` inside the guest, drawn by Selkie's own Wayland compositor
   (`native/selkie-compositor`) into a full-screen `SurfaceView`. How the session starts comes from the
   image's `containers.droidc.session.*` labels, or from the session settings screen for images without
   them (Bluefin LTS today: GNOME, shown through `droidc bridge`).

See [docs/architecture.md](docs/architecture.md).

The New Container and Change Image pickers use Pinniped OS's signed catalog for droidc-tuned
images, with a built-in list when the catalog is unavailable or fails verification. For catalog
images, choose the recommended floating tag or a listed release tag. droidc checks the selected
image's signature separately before installing it.

## Download

- **Latest `main`:** the [`latest` prerelease](https://github.com/droidc-dev/Selkie/releases/tag/latest) is replaced on every push to `main` that passes CI (unit tests and the emulator E2E). Grab `selkie-latest.apk` from it, and `selkie-watch-latest.apk` for a paired Wear OS watch; no GitHub login needed. It is signed with the public MVP test key, for testing only.
- **Versioned releases:** `v*` releases on the [Releases](https://github.com/droidc-dev/Selkie/releases) page, tagged and published by semantic-release once `main` passes CI. They carry `selkie-<version>.apk` and `selkie-watch-<version>.apk`, signed with Selkie's private release key.

> **Moving from `latest` to a versioned release is one-way.** Releases carry a proof of key rotation
> from the MVP key, so a release installs over a `latest` build and keeps your containers. (Android
> refuses the first ones, v0.35.4 to v0.37.0, over `latest`; take a newer one.) After that, a `latest`
> build won't install over the release: going back means uninstalling, which deletes every container. See [docs/signing.md](docs/signing.md).

## Building

Requirements: JDK 21, Android SDK (platform 36, build-tools 36.0.0). The Gradle wrapper is included.

Native binaries are **not committed**. The APK needs `libdroidc.so` (Android/bionic build), `libdroidc-guest.so` (static musl build), `libcgshim.so`, `libifshim.so` and `libusbshim.so` (glibc LD_PRELOAD shims), `libproot.so`, `libproot-loader.so`
and `libselkie_compositor.so` for `arm64-v8a` and `x86_64`:

```
third_party/bin/<abi>/libdroidc.so
third_party/bin/<abi>/libdroidc-guest.so
third_party/bin/<abi>/libcgshim.so
third_party/bin/<abi>/libifshim.so
third_party/bin/<abi>/libusbshim.so
third_party/bin/<abi>/libproot.so
third_party/bin/<abi>/libproot-loader.so
third_party/bin/<abi>/libselkie_compositor.so
```

or any other directory with that layout via `-Pselkie.nativeBinDir=<dir>`. Gradle copies them into
`app/src/main/jniLibs/` (git-ignored) and fails with a clear message if any is missing.
`-Pselkie.allowMissingNative=true` permits a compile-only build with no binaries (the app won't run).

- CI verifies the signed droidc OCI index pinned in `droidc.digest` and pulls both builds and all
  guest shims for each ABI (see `.github/workflows/android.yml` and `docs/architecture.md`):
  - `libdroidc.so`: Android/bionic build (`cargo ndk -t arm64-v8a -t x86_64 build --release --bin droidc`, NDK r27c), run by Selkie. Android's app seccomp filter kills static musl binaries with SIGSYS (legacy syscalls such as `mkdir`, `rename`, `poll` on x86_64), so the app-side engine must be a bionic binary.
  - `libdroidc-guest.so`: static musl build (`cargo zigbuild --release --bin droidc --target {aarch64,x86_64}-unknown-linux-musl`), bound into the guest as `/usr/bin/droidc`; inside proot syscalls are handled by proot, so musl is fine there.
- `libcgshim.so`: droidc's `crates/cgshim` built for the guest's glibc (Rust, `cargo zigbuild --release --target {aarch64,x86_64}-unknown-linux-gnu.2.28 -p cgshim` in droidc). Bound into the guest as `/usr/lib/droidc/cgshim.so`; `droidc supervise --systemd auto|on` uses it to run the image's own `systemd --user`. Selkie runs each container's `droidc user-services --systemd auto` keeper, which terminals and the desktop share.
- `libifshim.so`: droidc's `crates/ifshim`, built the same way (`-p ifshim`). Bound into the guest as `/usr/lib/droidc/ifshim.so`; `droidc supervise` preloads it into everything it starts, so `getifaddrs` and `if_nameindex` (Node's `os.networkInterfaces()`, Python's `socket.if_nameindex()`, `hostname -I`) work although Android denies netlink to apps. Programs that ask netlink directly (Go's `net.Interfaces()`, other static binaries, `ip addr`) are answered by Selkie's proot patch `0005-netlink-route-emulation.patch` instead; listing sockets (`ss`) still doesn't work.
- `libusbshim.so`: droidc's `crates/usbshim` (`-p usbshim`). Bound into the guest as `/usr/lib/droidc/usbshim.so`; `droidc supervise` preloads it, so `fastboot`, `adb` and other usbfs programs reach the USB devices the person allowed in Android (see "USB devices" in `docs/architecture.md`).
- `libbufshim.so` (optional): droidc's `crates/bufshim` (`-p bufshim`). When the engine build has it, it is bound into the guest as `/usr/lib/droidc/bufshim.so` and preloaded like the others. It stands in for `/dev/udmabuf`, which lets gamescope (`--backend wayland`) start on software Vulkan and present to Selkie's compositor (see "Nested compositors" in `native/selkie-compositor/README.md`).
- `libprocshim.so` (optional): droidc's `crates/procshim` (`-p procshim`). When the engine build has it, it is bound into the guest as `/usr/lib/droidc/procshim.so` and preloaded like the others. The guest's portals learn from it which Flatpak calls them, which Chromium's and Electron's sandbox and GTK 4's image loaders need.
- `libportal.so` (optional): no library, but upstream's portal frontend with all it needs, packed (droidc's `bundles/portal`); the name is what Android unpacks. It is bound into the guest as `/usr/lib/droidc/portal.tar.zst`, and droidc uses it where the image has no `xdg-desktop-portal`.
- compositor: `cd native/selkie-compositor && cargo ndk --platform 29 -t arm64-v8a -t x86_64 build --release --lib`
  (pure Rust, no C dependencies; `cargo test` runs its protocol tests on Linux). See its README. CI also
  builds it for `armeabi-v7a`, for the watch app only, which shows the screen of an image that brings one;
  without it there the watch's container is a terminal.
- proot: `third_party/proot/build.sh <outdir> <abi>` (NDK; separate workflow `.github/workflows/proot.yml`, artifact `proot-android`).
- GPU render server (optional, experimental): `third_party/virglrenderer/build.sh <outdir> <abi>` builds `libvirgl_test_server.so` and `libvirgl_render_server.so` (NDK, meson; workflow `.github/workflows/virglrenderer.yml`, artifact `virglrenderer-android`). With them in the APK, guest Vulkan programs can reach the device's GPU through Mesa's Venus driver (see "GPU" in `docs/architecture.md`).

```
./gradlew assembleRelease testReleaseUnitTest      # APK + JVM tests
./gradlew assembleDebug assembleDebugAndroidTest   # for the emulator tests
```

The libs are shipped with legacy packaging (`useLegacyPackaging`, `extractNativeLibs="true"`) so they are
extracted to `nativeLibraryDir`, the only place a modern targetSdk app may exec binaries from.

Signing uses the public MVP test key; see [docs/signing.md](docs/signing.md).

## Root mode (optional)

On a rooted device (Magisk, KernelSU, APatch) Home shows a **Root mode** switch: Linux then runs
natively through `droidc enter` (namespaces + chroot) instead of proot, with the image's real file
owners, so it is much faster and `sudo` works. Off by default; see [docs/architecture.md](docs/architecture.md).

## Tests

- JVM unit tests: NDJSON parser/status models, droidc argv, proot argv, guest file generation, phantom-process decision logic.
- `native/selkie-compositor`: `cargo test` drives the compositor with a real Wayland client.
- `app/src/androidTest`: `DesktopE2ETest` (installs Bluefin LTS, opens the GNOME desktop from the home screen,
  checks frames reach the screen and that Super toggles the overview; screenshots in the `gui-results`
  artifact of the `emulator-gui` CI job), `SmokeTest` (Compose launch) and `EngineE2ETest` (real engine: switch CentOS Stream 10, run commands under proot, upgrade, second switch, rollback, unpack-time metric). Run in CI on an x86_64 emulator (API 34). The emulator cannot cover the Tab S11's arm64 CPU or Mali GPU.

## First run on the device

Android 12+ kills proot's children unless Developer options → **Disable child process restrictions** is on.
Selkie explains this on first run (Samsung: Settings → About tablet → Software information → tap Build number 7 times).

Android controls CPU scheduling separately from the foreground service. On some devices, Selkie and its
guest can be placed in a slower background CPU group when another app has focus, even while sessions
keep running. For CPU-heavy work, keep Selkie focused if possible. The session notification warns when
Selkie's own CPU group is reported as `/background`; it does not measure every guest process.

## Dependencies

| Dependency | Why |
|---|---|
| AndroidX core-ktx, activity-compose, lifecycle-runtime-compose | Standard Compose activity + lifecycle-aware state |
| Compose BOM (ui, material3, material-icons-core) | The UI toolkit; Material 3 widgets |
| kotlinx-coroutines-android | Flows for droidc events, service scope |
| kotlinx-serialization-json | Parsing droidc NDJSON and status records |
| Termux `terminal-view` + `terminal-emulator` (JitPack, Apache-2.0) | Mature terminal emulator/view with PTY JNI; reimplementing would be pointless |
| JUnit, coroutines-test | JVM unit tests |
| androidx.test (ext-junit, runner, rules), compose ui-test | Instrumented / UI smoke tests |
