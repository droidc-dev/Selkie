# One Linux app as an APK

An experiment for droidc-dev/droidc#412 (step 7) and droidc-dev/droidc#64: an AppImage, unchanged, as an
Android app of its own. It is Selkie underneath, with one container and one window.

- **`<app>.properties`** names the Android app and the AppImage for each ABI, with its checksum.
- **`base/`** is the Linux system under it: what an AppImage expects a distribution to have (the C library, GL,
  fonts, GTK and WebKit, D-Bus, PipeWire and the portal), from Ubuntu's packages. The APK carries it as an
  OCI image layout in its assets.
- **`app/`** is the code that only such an APK has: `OneAppActivity`, which is what its icon opens.

The first start installs the system from the APK (`droidc switch oci:<dir>`), then downloads the AppImage from
its own maker, checks it and unpacks it. So an APK from here has nothing of the app's in it. After that the icon
opens the app.

The image came with the APK, which Android checked, so Selkie takes it as trusted, by its digest. Everything the
app asks Android for goes through the portals as in any container of Selkie's.

## Building one

`.github/workflows/one-app.yml` does, and runs the app in its system and on the emulator. By hand:

```sh
docker build -t one-app-base -f one-app/base/Containerfile one-app/base
mkdir -p out/assets && skopeo copy --dest-compress-format zstd docker-daemon:one-app-base:latest oci:out/assets/image
./gradlew -Pselkie.oneApp=one-app/modrinth.properties -Pselkie.oneApp.image=out/assets \
  -Pselkie.oneApp.abi=arm64-v8a :app:assembleDebug
```

with the native binaries in place, as for Selkie, from an engine that knows `oci:`.

## What it isn't yet

It is as big as it is because the system isn't trimmed to the app, its question pages say Selkie, and it doesn't
update itself. The Modrinth App is here because it is a real AppImage with a web view, a sign-in and file
dialogs. Its name and logo are Modrinth's, so an APK of it is for our own test only.
