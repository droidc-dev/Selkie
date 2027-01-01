# proot for Selkie

Selkie runs bootc images under [proot](https://proot-me.github.io/) without root.
This directory builds the proot binary the Android app ships.

## License: GPL-2.0-or-later

proot is licensed under the **GNU General Public License, version 2 or (at your
option) any later version**; see [`COPYING`](COPYING) (copied from termux/proot).
The proot binary is a separate program from the Selkie app: the app starts it as
a child process (exec from the native library directory) and does not link it.
talloc, linked statically into proot, is LGPL-3.0-or-later (Samba project).

Selkie itself is not part of the proot binary, and no Selkie code is combined
with proot. The patched proot is distributed as its own GPL-2 work.

## What is built

| Output (Android)      | Output (`host`) | Notes |
|-----------------------|-----------------|-------|
| `libproot.so`         | `proot`         | the proot tracer, statically linked talloc |
| `libproot-loader.so`  | `proot-loader`  | the tiny static loader proot injects; pass its path via `PROOT_LOADER` |
| `libproot-loader32.so` | `proot-loader32` | the same for 32-bit x86 programs, x86_64 only; pass its path via `PROOT_LOADER_32` |

`build.sh <outdir> <arm64-v8a|armeabi-v7a|x86_64|host>` (NDK r27c, API 26 for Android ABIs;
`host` is a glibc build, by gcc or, on arm64, clang, used for experiments, see `docs/systemd-user-spike.md`).
`armeabi-v7a` is for the watch app, on watches whose programs are 32-bit ARM; it runs 32-bit ARM
images only. It is built in CI and has not run anywhere: the tests below run on the host build.
DroidDeck's `PROOT_FASTPATH`, which Selkie doesn't set, maps its stub above 4 GiB and can't work there.
The Android binaries are named `lib*.so` so the app can find them in
`nativeLibraryDir`, which Android allows executing; they are executables, not
libraries. NEEDED libs are checked to be only `libc`, `libdl`, `libm`, and the
build fails unless seccomp filtering and `process_vm` support were enabled.

## Provenance (pinned in `source.env`)

| Input | Source | Pin |
|-------|--------|-----|
| proot | `https://github.com/termux/proot` (Termux fork) | commit `4dba3afbf3a63af89b4d9c1a59bf2bda10f4d10f` (Termux package 5.1.107-70); tarball `https://github.com/termux/proot/archive/<commit>.tar.gz` sha256 `de94f648547d1b62431073b82dc99d56ef0ddcef6da022e0dfffe2bf661cc34e` |
| patches | `https://gitlab.com/droiddeck/DroidDeck` (on GitHub until December 2026), directory `tools/proot/` (30 patches to proot, `statx_mnt_id.h`, `profile.h`, `talloc-config.h`) | commit `6fe7b4ec1109169c71c10b77c648eb649ee97423` |
| talloc | `https://www.samba.org/ftp/talloc/talloc-2.4.3.tar.gz` | sha256 `dc46c40b9f46bb34dd97fe41f548b0e8b247b77a918576733c528e83abd854dd` (fallback: Samba git tag `talloc-2.4.3`, commit `77229f73c20af69ab0f3c96efbb229ff64a9dfe4`) |

| Selkie patches | [`patches/`](patches) in this directory, applied after DroidDeck's | this repository |

The DroidDeck repository is GPL-3.0 as a whole. Only its proot patches (which
are derivative works of GPL-2 proot) and the small headers they need are used,
and they are **downloaded at build time**, never copied into this repository.
`build.sh` is Selkie's own script.

Download integrity: for termux/proot the script tries the tarball and verifies
the pinned sha256; if the tarball cannot be fetched it fetches the exact pinned
commit with `git`. DroidDeck is always fetched with `git`. The commit id
verifies what `git` fetches, whichever host serves it.

Set `PROOT_NO_PATCH=1` to build plain termux/proot at the same commit.

## Selkie's own patches

Fixes Selkie needs that DroidDeck doesn't carry live in [`patches/`](patches),
GPL-2.0-or-later like proot, and are applied in name order after DroidDeck's.
The build's version string ends in `-selkie<N>`, the number of them applied.

| Patch | What it does |
|-------|--------------|
| `0001-openat2-resolve-flags.patch` | `openat2(2)` with `RESOLVE_BENEATH`, `RESOLVE_NO_SYMLINKS` and `RESOLVE_NO_MAGICLINKS`: proot walks the path in the guest's view and gives the kernel's answers (`EXDEV`, `ELOOP`), then makes the call as `openat`. `RESOLVE_CACHED` gives `EAGAIN` (callers retry without it); `RESOLVE_NO_XDEV` gives `ENOSYS` (`RESOLVE_IN_ROOT` did too until 0011). Faked hard links (`--link2symlink`) count as hard links. Also adds `openat2` and `fchmodat2` to the x86 syscall tables. GNU tar in glibc 2.43 guests needs it (Selkie #195). |
| `0002-seccomp-creat.patch` | Runs a `creat(2)` that seccomp blocked as `openat(2)`, as proot already does for `open(2)`. Android's app seccomp policy blocks `creat` on x86_64 (the emulator); before this, GNU tar couldn't create an archive there. |
| `0003-seccomp-openat2.patch` | Runs an `openat2(2)` that seccomp blocked: the checks from 0001 run in the SIGSYS handler, which answers their error or makes the call as `openat`. Android's app seccomp policy blocks `openat2` (seen on the x86_64 emulator, API 34); before this, the call got `ENOSYS` there, and GNU tar in a glibc 2.43 guest still failed. |
| `0004-proc-root-guest-path.patch` | Converts a traced process's host root to the caller's guest view when emulating `/proc/PID/root` (including `/proc/self/root`). Previously proot treated the host path as a guest path, so following the link failed with `ENOENT`, and xdg-desktop-portal refused apps started by the same proot's user manager (Selkie #176). Unknown processes still use the kernel's links and access checks. |
| `0005-netlink-route-emulation.patch` | Answers `NETLINK_ROUTE` `RTM_GETLINK` and `RTM_GETADDR` dumps (and `RTM_GETLINK` for one interface) where the host denies netlink, as Android does to apps targeting API 30+. The guest's netlink socket becomes an `AF_UNIX` datagram socket; proot emulates `bind`, `connect` and `getsockname` on it and, for each request sent with `sendto(2)` or `sendmsg(2)`, queues kernel-style replies built from the same data droidc's ifshim reads: `SIOCGIFCONF` and the other `SIOCGIF*` ioctls, `/proc/net/dev` and `/proc/net/if_inet6` where readable. Go's `net.Interfaces()`, other static binaries and `ip addr`/`ip link` then work (Selkie #14). Changes (`RTM_NEW*`, `RTM_DEL*`, `RTM_SET*`) get `EPERM`, other requests `EOPNOTSUPP`. Not covered: socket listing (`ss`, `NETLINK_SOCK_DIAG`), notifications from multicast groups, requests made with `write(2)`, 32-bit tracees, and what the ioctls don't show (route metrics, qdiscs, masters). `PROOT_NETLINK=off` disables it and `PROOT_NETLINK=emulate` forces it; by default proot probes netlink at startup and only emulates when the probe fails. While it is active, every `sendto(2)` stops in proot. |
| `0006-link2symlink-statx.patch` | Requests a statx exit stop for `--link2symlink` and copies the corrected link count back to the guest. The backing file provides the shared device and inode identity (Selkie #72). Preserves kernel errors and handles empty descriptor paths; the stat-based fallback also fills in the device ID. |
| `0007-hostname.patch` | Replaces just the node name in `uname(2)` results (also used by libc `gethostname`) with `PROOT_HOSTNAME`. The host node name is preserved if the variable is unset, empty, or longer than 64 bytes. |
| `0008-x86-new-mount-api.patch` | Adds `open_tree`, `move_mount`, `fspick` and `mount_setattr` (428, 429, 433, 442) to the x86_64 and i386 syscall tables. DroidDeck's `0010-new-mount-api-enosys.patch` answers them with `ENOSYS`, so callers fall back (libglnx in Flatpak falls back from `open_tree` to `openat`), but it only added the numbers for ARM and arm64. On x86_64 (the Android emulator, x86_64 devices) the calls reached the kernel with untranslated guest paths, and every `flatpak run` failed with `open_tree: Permission denied` (Selkie #323). `fsopen`, `fsconfig` and `fsmount` are left alone: they need `CAP_SYS_ADMIN` and take no path to a host directory. |
| `0009-statx-seccomp-trap-dirfd.patch` | Leaves the first argument of a `statx(2)` that the app's seccomp filter answered with `SIGSYS` for proot's SIGSYS handler. On ARM the result register is the first argument's register, and on kernels that report the syscall-enter stop before seccomp (4.9) proot ran its syscall-exit handling on the trapped call and wrote 0 over `dirfd`, so `statx(fd, "", AT_EMPTY_PATH)` described file descriptor 0 and succeeded (musl's loader then took every library for one file; Selkie #340). |
| `0010-evdev-emulation.patch` | Plays Linux input devices for game controllers (Selkie #110). An Android app can neither open `/dev/input` nor create a device with uinput, so with `PROOT_EVDEV=<host directory>` each `eventN` file in that directory (Selkie binds it at the guest's `/dev/input`) is a description, not a device: the socket that serves it, its name and ids, and its keys, axes and force-feedback effects. `stat`, `lstat`, `fstat` and `statx` report a character device 13:64+N; an open becomes a connected `AF_UNIX` stream socket to the abstract socket the file names (`ENODEV` when nobody listens or the file isn't a description); the `EVIOC*` ioctls (`EVIOCGID`, `EVIOCGNAME`, `EVIOCGBIT`, `EVIOCGABS`, `EVIOCGKEY`, `EVIOCGPROP`, `EVIOCGRAB`, `EVIOCGEFFECTS`...) are answered from the description, and `read`, `write` and `poll` go to the socket untouched, carrying `struct input_event`s both ways. `EVIOCSFF` and `EVIOCRMFF` are passed to the other end as events of private types (`0x7f01` effect id and magnitudes, `0x7f02` its length, `0x7f03` erase), so a rumble effect the guest uploads and then plays with an `EV_FF` write reaches Selkie whole. `EVIOCGKEY` and `EVIOCGABS` answer the description's values at rest; the serving end sends what is held when a reader connects. Not covered: 32-bit tracees (their `input_event` is smaller), effects other than `FF_RUMBLE`, `SYN_DROPPED` resynchronisation, sysfs and udev entries for the device, and `/dev/input/js*`. Adds the `'E'` ioctl type to proot's seccomp filter, so those ioctls stop in proot on every file. |
| `0011-openat2-resolve-in-root.patch` | `openat2(2)` with `RESOLVE_IN_ROOT`: the walk from 0001 runs with the call's directory as its root (an absolute path or symlink starts again from it, `..` stays in it, a magic link gives `EXDEV`), and the call is made as `openat` on the guest path the walk ends at. Where seccomp blocked `openat2` (0003), that path is written below the tracee's stack for the `openat` made in its place. FEX, the x86 emulator Leopard runs Steam under on arm64, opens every file of its x86 root file system this way and falls back to the host's path on `ENOSYS`, so no x86 program found its libraries (seen on a Galaxy Tab S11). |
| `0012-status-tracer-pid-sysvipc-memfd.patch` | Two things Steam's client needed on a Galaxy Tab S11. `/proc/<pid>/status` (and `task/<tid>/status`) of a process this proot runs is opened as a copy that says `TracerPid:	0`: proot traces everything, and Steam breaks into the "debugger" at each failed assertion when it sees a tracer, so assertions it survives elsewhere ended it with `SIGTRAP`. The copies are temporary files, the last 16 are kept (a call seccomp blocked is made again after the event that translated it); `PROOT_NO_MOUNTINFO` turns it off with the mountinfo rewrite it sits beside. And `--sysvipc` (which Selkie now passes: Android kernels have no System V IPC) made shared memory by opening `/dev/ashmem`, which apps may not do since Android 10, so `shmget` failed with `ENOSPC`; it asks for `memfd_create` first. `tests/tracer-pid.c` checks both in each mode (the memfd path only builds for Android, so on the host it checks the emulation, not that change). |
| `0013-sysvipc-shmat-address.patch` | `shmat` in the System V IPC emulation attaches where it was asked to. The emulation mapped every segment wherever the kernel chose and ignored the address and flags; FEX attaches a 32-bit program's segments at an address below 4 GiB that it picked and then uses that address, so Steam's 32-bit client and its 64-bit web helper could not share memory ("IPC call ... returned failure code 12" on a Galaxy Tab S11). Now: the given address (rounded down with `SHM_RND`, `EINVAL` off a page boundary without it), `EINVAL` on memory in use unless `SHM_REMAP`, read-only with `SHM_RDONLY`, and a failed `mmap` is `shmat`'s error. `tests/tracer-pid.c` checks it against the kernel and in each mode. |
| `0014-fail-log.patch` | A diagnostic: with `PROOT_FAIL_LOG=<file>` set and the file already there, every failing call PRoot sees is appended to it (time, pid, executable, call and first four arguments, error, and whether the app seccomp policy refused it or PRoot saw it return); `ENOENT` and other everyday misses are left out. strace cannot run under PRoot, and programs such as Steam give up without naming the call. Selkie always sets the variable to `files/gpu/proot-fail.log` (the guest's `/run/selkie-gpu/proot-fail.log` in builds with the render server), so the log is turned on by creating that file. With seccomp acceleration PRoot only sees the calls it translates; `PROOT_NO_SECCOMP=1` shows all. System V IPC calls, which PRoot answers itself, are all listed with their result. |
| `0015-sysvipc-semtimedop-timeout.patch` | `semtimedop` in the System V IPC emulation returns `EAGAIN` when its time runs out, as the kernel does. It returned `EINTR`, which a caller that waits with a limit takes for a signal and starts again, so the limit never passed. `tests/tracer-pid.c` checks both ends of a timed wait. |
| `0016-sysvipc-sem-undo-semctl.patch` | System V semaphores: `SEM_UNDO` is honoured (what a process took is given back when it ends, so a lock held by a program that crashed is free again, and those waiting are woken), and `semctl` answers `IPC_STAT`, `IPC_SET`, `SETALL`, `GETPID`, `GETNCNT` and `GETZCNT`, which were `EINVAL`. `tests/tracer-pid.c` checks them against the kernel and in each mode. |
| `0017-sysvipc-semctl-setval-pid.patch` | System V semaphores: `semctl` `SETVAL` and `SETALL` record the caller, as the kernel does, so `GETPID` on a set that was only given its value is not 0. Steam's web helper removed such a set as a dead client's, and the client then got `EINVAL` from every call on it (seen on a Galaxy Tab S11). `tests/tracer-pid.c` checks it. |
| `0018-fail-log-paths.patch` | The log of 0014 names the file: calls that take a path carry it as the program gave it, and `bind` and `connect` carry a UNIX socket's name (`@name` for an abstract one). A file `<log>.all` beside the log, present when PRoot starts, adds the everyday misses (`ENOENT`, ...). |
| `0019-fail-log-refused-call.patch` | A `[seccomp]` line of the log of 0014 named the last call PRoot had stopped at, not the call the policy refused, because a refused call never stops at its entry. It is now made from the registers read at the SIGSYS, and every line carries the call number after the name. |
| `0020-fail-log-every-call.patch` | A file `<log>.every` beside the log of 0014, present when PRoot starts, makes PRoot stop at every system call (as `PROOT_NO_SECCOMP=1`), so the log also gets failing calls PRoot does not translate (`mmap`, `futex`, ...). Slow; for a diagnosis. |
| `0021-sendto-sendmsg-unix-path.patch` | Translates a UNIX socket's path given to `sendto(2)` or `sendmsg(2)` without connecting first, as `bind` and `connect` already were. `sd_notify` sends that way, so every `Type=notify` unit of the guest's `systemd --user` timed out, and Pinniped OS Hooded's Phosh session with it (Selkie #359). Where the host path is too long for `sun_path` and the socket exists, all four calls go through a temporary symbolic link; proot used to bind such a path to a new, unused name, which hid a socket made outside the guest. Not covered: `sendmmsg(2)`, and 32-bit x86 guests that go through `socketcall(2)`. |
| `0022-netlink-uevent.patch` | Gives the guest a `NETLINK_KOBJECT_UEVENT` socket where the host denies netlink. Android refuses it with `EACCES`, so libudev had no device monitor and KWin 6.8 crashed at start (Selkie #356). It becomes an `AF_UNIX` one, as in 0005, and never receives an event; sending on it fails with `EPERM`. |
| `0023-prctl-dumpable.patch` | `PR_SET_DUMPABLE` and `PR_GET_DUMPABLE` answer as the kernel does. PRoot must not let a program clear the flag, because it could not read its memory any more, but it failed the call and still reported 1. Chromium's zygote checks both and stopped (droidc #344). |
| `0024-proc-self-exe-exec.patch` | A hard-linked program that executes itself through `/proc/self/exe` keeps its name. With `--link2symlink` it got the hidden `.l2s.` one, so `$ORIGIN` pointed elsewhere and Electron's network process did not find `libffmpeg.so` in a Flatpak. |
| `0025-link2symlink-stat-proc-fd.patch` | `stat(2)` of `/proc/self/fd/N` works for a file with hard links. It failed with `EPERM`, and Chromium's renderers and GPU process stat every descriptor that way before they seal themselves. |
| `0026-keep-guest-sigsys-handler.patch` | A program with a seccomp filter of its own keeps its `SIGSYS` handler. The kernel resets the handler when it traps a call made with `SIGSYS` blocked. Android's app policy traps two calls that libc makes at the start of every thread with every signal blocked (`set_robust_list`, `rseq`), so a Firefox content process died of the next trap of its own sandbox and every tab showed the crash reporter (Selkie #355). proot now takes `SIGSYS` out of every set of signals a program blocks. For that each `rt_sigprocmask(2)` that may block signals stops in proot, which makes starting a thread slower (0.4 ms instead of 0.16 on an x86_64 virtual machine). |
| `0027-evdev-arm64-stat.patch` | `stat(2)` and `lstat(2)` say a controller of 0010 is a character device on arm64 too, where proot knows the call libc makes as `fstatat64`. Programs saw a plain file. |
| `0028-hostname-arm64.patch` | The hostname of 0007 reaches programs on arm64 too. proot's seccomp filter stopped at `uname(2)` on x86_64 only, so arm64 programs got the device's name. |

## Tests

`tests/run.sh <outdir> [<rootfs>]` tests a `host` build on the machine's own
kernel (CI runs it on x86_64 and on arm64): a unit test of the `openat2` argument checks, `proc-root.c` checks root-link
opens and readlink for self and child processes (including no-follow and missing
PID cases), then `openat2-resolve.c`
natively (the kernel is the reference) and under proot with and without
`--link2symlink`, and with `creat(2)` and `openat2(2)` blocked by seccomp as on
x86_64 Android (`android-seccomp.c`), then, given a glibc 2.43 rootfs such as
Fedora 44, the tar repro from Selkie #195, also under `android-seccomp.c`.
`link2symlink-stat.c` checks stat, lstat, fstat, fstatat and statx link counts
and device/inode identity across link and unlink, including a descriptor opened
before linking, statx errors and the `ENOSYS` fallback, plus a tar hard-link roundtrip.
For 0005, `rtnl-test.c` unit-tests the netlink answers, and `netlink.c` (glibc's
`getifaddrs` and `if_nameindex`, plus raw requests: `bind`, `getsockname`, the
reply's sender address, `EPERM` for changes, a forked child) must print the same
interfaces under proot with `PROOT_NETLINK=emulate` as natively; so must
`interfaces.go` (a static Go `net.Interfaces()`) and `ip addr` when Go and
iproute2 are installed. The `host-test` job in `.github/workflows/proot.yml`
runs it, and the app's emulator tests run the same tar and `openat2` checks in
the CentOS guest and in Pinniped OS Monk 45 (`GlibcGuestE2ETest`).
For 0008, `new-mount-api.c` calls the four syscalls by number and expects `ENOSYS` in each proot mode and with `PROOT_NO_SECCOMP=1`; without the patch, `open_tree(AT_FDCWD, "/")` returns a descriptor for the host root.
For 0009, `statx-fd.c` compares `statx` on file descriptors, directory descriptors and paths with `fstat`/`stat`, natively, under proot, and under proot with `android-seccomp --statx-trap` (the filter answers `statx` with `SIGSYS`). The register aliasing is ARM-only, so the test cannot fail on an x86_64 host with or without the patch; it covers proot's SIGSYS path for `statx` and fails on an ARM host without the patch.
For 0010, `evdev.c` is both ends: as `host` it writes a controller's description, listens on its socket and plays Selkie, and as `client` under proot it uses `/dev/input/event0` as a program uses a real device (the stat family, every ioctl answered, events read with `poll`, a rumble uploaded, played, changed and erased, a child that inherits the descriptor, and devices whose socket has no listener or whose file is not a description). It runs in each proot mode, with and without seccomp, and must fail without `PROOT_EVDEV`. Stock `evtest` and SDL 2's joystick and game-controller APIs were also run against it by hand on x86_64.
For 0023 to 0025, `chromium.c` makes the calls of Chromium's zygote and sandboxed processes, natively and in each proot mode; each part fails without its patch. Chrome 143 and Electron 39, packed as Flatpaks with zypak, were also run by hand on x86_64 under a host build and droidc's `bwrap`.
For 0026, `guest-sigsys.c` is such a program: it runs itself under a filter that traps `set_robust_list` and `rseq` as Android does, installs one of its own, and starts threads and children while others are trapped, natively and in each proot mode. Without the patch it dies of `SIGSYS` after its first thread. Firefox itself was also run by hand, headless, under a host build with that filter (x86_64 and arm64).
For 0022, `uevent.c` opens the socket as libudev's monitor does, on a host that refuses it (`android-seccomp --no-uevent`, with proot's own seccomp filter off so that proot sees the call first). It fails without the patch.
For 0021, `unix-dgram.c` sends datagrams to a socket's path with `sendto` and `sendmsg` (absolute, relative, through a link, abstract, missing, with a descriptor along) natively and in each proot mode, and to a socket made outside the guest whose host path is longer than `sun_path`. It fails without the patch. The published `hooded:45-droidc` was also run by hand under a host build: without the patch `gnome-session-monitor.service` times out and Phosh never starts, with it Phosh stays up.
For 0007, `hostname.c` checks raw `uname` and libc `gethostname` in a static binary
with and without the override, and compares the remaining UTS fields to the host.
`DesktopE2ETest.gnomeHeadless` also checks the portal's appearance setting from a
`systemd-run --user --wait --pipe` service, not just a separate terminal proot.

## Corresponding source

Every build also writes `proot-src-<version>.tar.gz` next to the binaries. It
contains the proot source with all patches applied (`proot/`), the unmodified
patch files (`patches/`), talloc (`talloc/`), and `build.sh`, `source.env`,
`COPYING` and this README: everything needed to rebuild the binaries.

How the source is offered: the Selkie CI uploads this tarball in the
`proot-android` artifact, and Selkie releases that bundle the proot binaries
attach the same tarball as a release asset (GPL-2 section 3a). The app's
licenses screen should point at the release asset and at this directory.
