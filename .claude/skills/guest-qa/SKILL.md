---
name: guest-qa
description: QA a running Selkie guest from inside it - smoke-test a freshly installed build, explore an area for bugs, retest filed issues, capture the guest desktop, and file bugs and feature requests on droidc-dev/Selkie and droidc-dev/droidc. Use whenever the session is running inside Selkie (a droidc guest on Android) and the user asks to review, test, QA or retest the environment, says a new build or session is up, asks "how's it looking", or asks to file what you find - even if they don't say "QA".
---

# Guest QA for Selkie and droidc

You are running inside the thing under test: a bootc image (usually Bluefin LTS) unpacked by
**droidc** and run under proot by the **Selkie** Android app, with no root. Most of what is
interesting to test is where that differs from a real Linux machine: proot's path and syscall
handling, the stand-ins droidc serves in place of system daemons, the cgroup shim under
`systemd --user`, and the bridge between the headless GNOME session and Android.

The job is to find what a user would trip over, prove it with a minimal reproduction, and
write it up so the maintainers can act without asking questions.

## Before you start

- Run `droidc --version`. Rolling builds have all reported the same app version, so the droidc
  commit is how you tell builds apart. Put it, and the Selkie commit of the `latest` release
  it came from, in every report.
- Source `scripts/session-env.sh` to reach the desktop session's bus and Wayland socket from a
  terminal session. Check a desktop session exists (`pgrep -x gnome-shell`); if not, desktop
  checks have nothing to talk to, so say so and test the rest.
- Search both repos before filing (`gh issue list -R droidc-dev/<repo> --state all --search …`).
  Many gaps are already tracked as feature requests; add evidence to those instead of
  duplicating.

## The loop

1. **Smoke** a new build with `scripts/smoke.sh`. Each line is something that has been broken
   before. It prints values, it does not judge them; read it.
2. **Explore** one area at a time. `references/areas.md` lists the areas, the commands that
   exercise them, and what has gone wrong in each.
3. **Reproduce** each oddity in the smallest form you can, and count: "4 of 7 runs" is worth
   far more than "sometimes". Run a control that should work, so the report can say what is
   and isn't affected.
4. **Check it is real** before filing. See "Don't fool yourself" below; several plausible
   findings in past sessions were artefacts of the test.
5. **File** it (see `references/filing.md`), or comment on the existing issue.
6. **Clean up** anything you left on screen or on disk, and tell the user what you
   deliberately left behind.

## Tools in `scripts/`

| Script | Use |
|---|---|
| `session-env.sh` | Source it: session bus, Wayland and Xwayland variables for the live desktop |
| `smoke.sh` | One-line-per-check regression pass for a new build |
| `shot.py OUT.png` | Screenshot of the guest desktop through Mutter ScreenCast; `--frames N` times N frames for a frame-rate estimate |
| `keys.py text:… key:ff0d` | Keyboard input through Mutter RemoteDesktop, the path the bridge uses |
| `display.py [SCALE [TRANSFORM]]` | Read or temporarily change scale and rotation |
| `cpu.sh NAME [SECONDS]` | Real per-process CPU (the guest's `/proc/stat` is static, so `top` shows 0%) |

Look at screenshots with the Read tool. Launch test apps as transient units so they are easy
to stop: `systemd-run --user --collect -u qa-NAME -E WAYLAND_DISPLAY CMD`, then
`systemctl --user stop qa-NAME`.

If adb is paired (`droidc adb devices`), it gives the Android side of the story: `logcat -b
crash`, `dumpsys battery`, `dumpsys activity processes <package>`, cpusets. Use read-only
queries.

## Working on someone's device

This is the user's tablet or phone, and usually their only copy of the container.

- Do not open links (`xdg-open`, `droidc open`, anything that reaches `$BROWSER`) unless that
  is the thing being tested and the user knows. They open in the user's Android browser.
- Capture the guest with `shot.py`, not Android's `screencap`. The Android screen can show
  other apps and conversations.
- Anything you put on screen stays there. A notification banner does not expire while the
  session is idle and can keep the compositor busy, so close it
  (`org.freedesktop.Notifications.CloseNotification`). Stop test windows, restore scale and
  rotation, empty test items from the trash.
- `sudo` may raise a prompt on the phone for every command. Batch root work and keep it rare.
- Avoid risky writes when a core mechanism is known broken. When hard links were broken, a
  `git fetch` could have left unreadable packs in the user's clones, so fetching stopped and
  upstream state was read with `gh api` instead.
- Don't leave unbounded `find` or `du` running over `/run/droidc/root`: it is the whole image
  store.

## Don't fool yourself

Things that looked like bugs and were not, or were mis-described at first:

- **Timers "not firing"**: systemd's default `AccuracySec` is one minute. Set
  `--timer-property=AccuracySec=100ms` before concluding anything.
- **IPv6 "broken"**: check whether Android has global IPv6 itself (`ip -6 route get` over adb).
- **"Fails in every session"** after seeing it once or twice. Say how many sessions you saw.
- **Idle CPU burn "in the overview"** that was really caused by the test's own notification.
- **Dropped accented characters** from `keys.py`: a limit of keysym injection.
- **Your own captures change the system**: a ScreenCast session lights the screen-sharing
  indicator and adds load to frame-rate numbers. Note it in the report.
- **Launch path matters**: a process you start from a terminal is in a different proot tree
  from one the session starts. Confirm desktop findings with the path a user takes, for
  example D-Bus activation (`gdbus call … org.freedesktop.Application.Activate`), not only
  `systemd-run`.

When you can't verify a cause, say so in the report ("my reading, not verified in the code")
and separate what you measured from what you infer. If a later run contradicts something you
posted, post the correction.

## Shell pitfalls in this environment

- `pkill -f PATTERN` and `pgrep -f PATTERN` match your own shell when the pattern appears in
  your command line. Kill by pid or exact name (`pgrep -x`).
- Some commands leave a helper holding the output pipe (`wl-copy`, the `bwrap` shim), so
  `$(cmd)` hangs after `timeout` fires. Redirect to a file and use `timeout -k`.
- Redirect stderr when listing `/dev`: it has hundreds of unreadable nodes.
- A failing `systemd-run --wait` on a oneshot can take 90 seconds; wrap tests in `timeout`.

## Reporting to the user

Lead with what changed their situation (a new blocker, a fix confirmed), then new findings
with issue links, then what was checked and is fine. Keep "checked, nothing to file" in: it
tells them what they don't need to worry about. Say what you could not test and why.
