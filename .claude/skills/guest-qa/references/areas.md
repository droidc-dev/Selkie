# Test areas

One area per pass. For each: what to run, and what has gone wrong there before (so you know
what a regression looks like). Issue numbers are examples of past reports, not a to-do list;
check their current state before citing them.

## Contents
1. Filesystem and proot semantics
2. Processes, services and the cgroup shim
3. Desktop session and rendering
4. Stand-ins on the system and session bus
5. Sandboxing, Flatpak and containers
6. Developer tools
7. Network
8. Android integration
9. Sound and media
10. Builds, releases and upgrade path

## 1. Filesystem and proot semantics
- Hard links: `echo x > a && ln a b && cat b`, `stat -c %h a`. Then the things that depend on
  them: `git clone --depth 1 …`, `git commit`, `cargo build` (debug and release).
  Past: linked files became unreadable after the l2s directory moved (Selkie#168); `st_nlink`
  reads 1 (Selkie#72).
- Modes and ownership: `umask`, `id -Gn`, `chown`, setuid bits, `setfattr -n user.x`.
- `/dev`: `ls /dev 2>/dev/null | wc -l`, then standard nodes one by one (`null zero full
  random tty ptmx fuse net/tun dri/*`). Past: the whole Android `/dev` is visible (Selkie#173).
- `/proc` and `/sys`: faked files (`/proc/stat`, `loadavg`, `uptime`, `/proc/sys/*`) versus
  syscalls (`os.getloadavg()`); `/proc/PID/root` opened with and without `O_NOFOLLOW`, from a
  terminal and from a session service.
- `/var`, `/etc`, `/usr`: do tmpfiles-created directories exist, do writes to `/etc` and
  `/var` survive a session restart and an update, is `/usr` writable without root.
- Cost: time `os.stat`, `os.fstat`, `os.pread` in a loop. Path calls and `fstat` have been
  about 100 µs each; reads and writes are native speed.

## 2. Processes, services and the cgroup shim
- `systemctl --user is-system-running`, `--failed`.
- Oneshot race: `systemd-run --user --wait --collect -q -p Type=oneshot true`, several times,
  each under `timeout 12`. Compare with `sleep 1` and `Type=simple`. On a hang, read the
  unit's `cgroup.procs` and `cgroup.events` under `/sys/fs/cgroup` (droidc#139).
- Notify: `Type=notify` with READY sent by the main process, by a long-lived child, and by
  `systemd-notify --ready`.
- Stop kills the whole unit (include a `setsid` child); `Restart=on-failure`; timers with
  `AccuracySec=100ms`.
- Orphans, zombies, signals, `nice`, `strace`.
- cpusets: `nproc`, `/proc/self/cpuset`, and over adb `dumpsys activity processes <pkg>` for
  the scheduling group. The guest follows Selkie between `top-app` and `background`
  (Selkie#172).

## 3. Desktop session and rendering
- `shot.py` of the idle desktop, then Settings (Displays, Sound, Power, About), Files, the
  terminal app. Look for clipping, wrong scale, light/dark mismatch.
- Scale: `display.py`; compare a Wayland and an X11 window (`GDK_BACKEND=x11`), which have
  differed by a factor of two when nothing serves XSETTINGS (droidc#68).
- Dark mode and portals: `gsettings get org.gnome.desktop.interface color-scheme`, the portal
  `Settings.ReadOne` call from a terminal and from `systemd-run --user --wait --pipe`, and a
  D-Bus-activated app's actual window colour (Selkie#176).
- Shell-modal prompts and GNOME's own on-screen keyboard (`secret-tool store` raises a
  keyring prompt): is the keyboard clipped (Selkie#169).
- Notification banner cost: send one, measure `cpu.sh gnome-shell`, close it (droidc#67).
- Frame rate: an animated GTK window plus `shot.py --frames 300`, with `cpu.sh` alongside.
- Clipboard between guest apps: `wl-copy` (output to a file) then `wl-paste`.

## 4. Stand-ins on the system and session bus
- List names on both buses; for each stand-in call the methods real clients use, not only
  `Properties.GetAll`: `loginctl`, `hostnamectl`, `timedatectl`, `localectl`, `upower -d`,
  `nmcli general` and `NM.Client` (libnm needs `ObjectManager`, droidc#136), `secret-tool`.
- Compare values with Android over adb (battery level and state, locale, 12/24-hour, night
  mode, network).

## 5. Sandboxing, Flatpak and containers
- `bwrap --ro-bind / / true` with `timeout -k`, `flatpak run --command=true <app>`, a
  thumbnail through `GnomeDesktop.DesktopThumbnailFactory` (thumbnailers run in bwrap).
  Past: guest `LD_PRELOAD` leaking into host proot (droidc#46), empty `--args` entries
  dropped (droidc#86).
- Android's crash buffer (`logcat -d -b crash`) shows every failed proot launch, including
  ones the session makes by itself.
- `podman info`.

## 6. Developer tools
`gcc`, Python venv and `pip`, `cargo`, `go run`, `node` and `npm`, `git` over https and ssh,
`dnf repolist`, `brew`, `sudo id`, an `sshd` on a high port (droidc#147: the audit netlink
socket and the pty chown).

## 7. Network
DNS timing with `getaddrinfo`, IPv4, IPv6 (compare with Android), `ss -ltn` (netlink is
denied), a listener on `0.0.0.0` reached from the Wi-Fi address and from `adb shell`.

## 8. Android integration
`droidc apps --json` (does every entry's Exec exist, does it have an icon), default handlers
(`xdg-mime query default x-scheme-handler/https`), `$BROWSER`, `droidc adb devices`,
host-link features as they land (notifications, media controls, network state, file picker,
sensors, Do Not Disturb, battery saver). Each needs the Android side observed, so ask the
user to look, or read state over adb.

## 9. Sound and media
`wpctl status`, whether WirePlumber and a PulseAudio server are running, whether a test tone
(`pw-play` of a generated quiet WAV) gets linked to the Selkie sink (`pw-link -l`) and
finishes in real time, and `pw-cli info <wireplumber client>` for
`pipewire.access.effective`.

## 10. Builds, releases and upgrade path
See the `build-watch` skill. Also check that what the README tells users to download exists,
that a new build installs over the old one (same signing key), and that markers written to
`/etc` and `/var` before an update are still there after it.
