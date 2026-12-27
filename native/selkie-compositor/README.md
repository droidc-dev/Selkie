# selkie-compositor

Selkie's in-app Wayland compositor (Rust, `wayland-server` pure-Rust backend, no C dependencies).
Guest programs under proot connect to `$XDG_RUNTIME_DIR/wayland-0`, which is Selkie's
`run/user/<uid>/wayland-0` on the host, and their full-screen toplevel is drawn into the Android
`Surface` of `DesktopScreen`.

Clients are either a nested session compositor (KWin, cosmic-comp, gamescope, weston, ...) or
`droidc bridge`, which presents a headless one (gnome-shell). See droidc's `docs/design-mvp.md`,
"Graphical session".

Supported: `wl_compositor`, `wl_subcompositor` (accepted, not composited), `wl_shm` (argb8888,
xrgb8888), `wl_output`, `wl_seat` (pointer, keyboard with a bundled US keymap or one built from the platform's
hardware keyboard layout by `keymap::build` and `Command::Keymap`, touch), `xdg_wm_base`
(toplevels full screen at the view size; popups are dismissed), `wl_data_device_manager` (text
selection shared with the platform through `ClipboardSink` and `Command::Clipboard`; drag and drop
is cancelled), `zwp_text_input_manager_v3` (the focused field's state goes to `TextInputSink`, the
platform's input method answers with `Command::TextInput`).
One toplevel is shown at a time: the most recently mapped. Buffers are copied on commit; frame
callbacks complete after the frame is on screen, so clients pause while the app has no surface.

**Trying it where nothing can be installed.** `tools/wl-probe.py` is a Wayland client in Python's
standard library alone: one fullscreen window with a ring at the edge, a dot wherever a finger is or
was, and a bar the scroll axis moves; it prints every touch and pointer event. Set as a container's
session (`droidc session set --renderer wayland --exec '["python3","/path/wl-probe.py"]' --form-factors
watch`), it shows whether the compositor, touch and a watch's crown work on a device. Checked against
the headless build at 384x384 (`tap`, `move`, `scroll`).

**Nested compositors.** KWin and gamescope refuse a host without `wp_presentation`,
`wp_single_pixel_buffer_manager_v1`, `zwp_pointer_constraints_v1` and
`zwp_relative_pointer_manager_v1`, and gamescope also wants `wp_viewporter`, `wl_seat` version 8 and
`zwp_linux_dmabuf_v1`, the only kind of buffer it sends. KWin 6.8 sends no other kind either, and
wants version 4 of it. All are offered (`src/server/nested.rs`),
with `zxdg_decoration_manager_v1` so libdecor draws no title bar:

- gamescope shows each of its planes as a synchronized subsurface of a toplevel that holds one black
  pixel. A toplevel with subsurfaces is drawn with them into one output-sized frame, and a
  synchronized subsurface changes with its parent's commit.
- dma-bufs are read through `mmap`, one copy a frame: one linear plane of argb8888, xrgb8888,
  abgr8888 or xbgr8888. A dma-buf is released when another buffer replaces it; other buffers at once.
- dma-buf feedback (version 4) names no device (`dev_t` 0), because the CPU reads the buffers. KWin
  matches that to its software renderer, which droidc's bufshim gives a stand-in for
  `/dev/udmabuf`.
- `wp_presentation` feedback is sent when the frame is on screen (`CLOCK_MONOTONIC`, 60 Hz).
- A locked pointer gets relative motion only: from the change in position, or from
  `Input::PointerRelative` when the platform captures the pointer (`Stats::pointer_locked` says when
  a client wants that).

**App mode** (`server::start_app`, `NativeCompositor.startApp`) shows one ordinary app on its own,
for an app opened from a home screen shortcut. The output has a scale (pass Android's density):
`wl_output.scale` rounded up, `wl_surface.preferred_buffer_scale` (`wl_compositor` v6),
`wp_fractional_scale_v1` and `wp_viewporter`. The toplevel is configured maximized and tiled at the
logical size (a 1080x2340 phone at 2.625 is 411x891), so adaptive apps take their phone layout.
Subsurfaces and `xdg_popup`s (menus, popovers, tooltips) are placed from their positioners and drawn
with it into one frame; a touch or click outside a grabbing popup dismisses it.

**Phone session mode** (`server::start_phone`, `NativeCompositor.startPhone`) gives nested shells
the same scale protocols, but configures the toplevel fullscreen rather than maximized. Output modes
use the exact surface pixel size, physical dimensions come from Android's x/y DPI, and multitouch
coordinates honor the client's committed buffer scale or viewport destination. Other sessions
remain unscaled. Phoc also needs its guest-side output scale configured; see `docs/architecture.md`.

```
cargo test                                   # protocol tests with a real wayland-client
cargo ndk -t arm64-v8a -t x86_64 --platform 26 build --release
cargo run --release --bin selkie-compositor-headless -- /run/user/$UID/wayland-9 1280x800 out.ppm
cargo run --release --bin selkie-compositor-headless -- /run/user/$UID/wayland-9 1080x2340 out.ppm 2.625
```

The headless tool runs the compositor on Linux and writes the shown frame to a PPM (a fourth
argument runs app mode at that scale); stdin takes `key CODE 0|1`, `tap X Y`, `move X Y`,
`button CODE 0|1`, `scroll DX DY`, `size W H`, `save`, `stats`, `quit`.

`src/us.xkb` is the US layout compiled with `xkbcomp` from xkeyboard-config (evdev keycodes,
`pc+us+inet(evdev)`); xkeyboard-config is under the MIT/X11 license.
