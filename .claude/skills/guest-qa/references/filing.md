# Filing issues

Use `gh` (`gh issue create -R droidc-dev/<repo> --title … --body-file …`). Write the body to
a file first; shell quoting mangles code blocks.

## Which repository

- **droidc-dev/droidc**: the engine and everything it runs inside the guest: stand-ins
  (login1, polkit, UPower, NetworkManager, hostname1…), `supervise`, the cgroup shim, the
  bridge, `bwrap`/`sudo` shims, `droidc apps`/`open`/`adb`, image handling.
- **droidc-dev/Selkie**: the Android app: how proot is launched (binds, environment,
  generated `/etc` and `/proc` files), the bundled proot, the compositor, Android-side
  integration, CI, releases and signing.
- Unsure: file where the fix most likely lands and mention the other side.

Feature requests are welcome as well as bugs. Phrase them as what a user can't do today.

## Title

One sentence that states the symptom, the trigger and the consequence, so the list of issues
reads as a list of facts:

- "Hard links are broken in 823bf44: a file becomes unreadable once it is linked
  (PROOT_L2S_DIR is not visible in the guest), so git commit fails"
- "Oneshot user units that exit at once hang for 90 s and fail about half the time:
  cgroup.events keeps 'populated 1' after the process is gone"

## Body

1. **Build line**: Selkie commit, droidc commit, device, image. Say if it is a regression and
   from which change.
2. **What happens**: the shortest transcript that shows it, in a code block.
3. **Scope table** when you ran variants: what fails, what works, how many runs each.
4. **Impact**: what real programs or user actions this breaks. Test at least one of them;
   mark the rest as likely.
5. **Cause**: file and line when you have read the code; otherwise your reading, labelled as
   not verified.
6. **Suggested fix** and a regression test that would have caught it.
7. **Related** issues.

Keep it factual. No apology, no praise, no speculation presented as fact.

## Follow-ups

- New evidence, a wider impact, or a retest result goes in a comment on the same issue, with
  the build it was seen on.
- If you find you overstated something, post the correction on the issue.
- When a fix ships, retest on the device and say so in a comment; leave closing to the
  maintainers unless asked.
- If you can test the proposed fix cheaply (a six-line `LD_PRELOAD`, a changed setting),
  do it and post the before and after.
