# portal

The Android half of droidc's portals. A Linux app asks xdg-desktop-portal for a file, the printer, the
camera and so on; droidc's backend (`crates/xdg-desktop-portal-droidc`) turns that into a line from
`droidc host-link`; this library answers it with Android's own picker, print screen, permission prompts and
capture. Selkie uses it, and an APK that carries one Linux app can too: nothing here knows Selkie.

## For an app that carries one Linux app

`Portals` does all of it:

```kotlin
val portals = Portals(context, run = containerRun, l2s = prootL2s, host = object : Portals.Host {
    override val log = File(filesDir, "portal.log")
    override fun send(line: String) = hostLink.write(line)
    override fun cameraIn(width: Int, height: Int, fps: Int) = Command(argv, env) // droidc camera-in
})
portals.start()
hostLink.onLine { line -> if (!portals.onLine(line)) other(line) }
```

- Run `droidc host-link` with `DROIDC_HOST_ANSWERS` set to `PortalAsks.ANSWERS`. `run` is the container's `/run` on Android's side.
- Declare in the manifest only the permissions the app needs: `CAMERA`, the two location ones, `SET_WALLPAPER`.
  Android's answer to its own prompt is the app's answer. Without the permission, the answer is no.
- Screen sharing needs `screenIn`, and a foreground service of the `mediaProjection` type that `sharingScreen` starts.

`sample/` is such an app, with a shell script in the Linux app's place. Its test goes the whole way round: the
script asks for a file, Android's picker opens, and the script reads the file picked.

## For an app with rules of its own

Selkie runs many containers and doesn't trust all of them, so it takes the parts and keeps the decisions:
`FilePicker.ask`, `GuestPrint.show`, `GuestWallpaper.apply`, `OpenUri.open`, `ScreenShareActivity.ask`,
`GuestCamera` with `CameraGate`, and `PortalAsks` for the questions, which Selkie shows on its own page.

What the container writes under `/run` may be a link to anywhere, so files there are only opened through
`FilePicker`'s functions, which follow none.
