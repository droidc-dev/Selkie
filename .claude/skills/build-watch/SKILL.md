---
name: build-watch
description: Watch for new Selkie builds and say when it is worth updating - what the rolling `latest` release contains compared with the installed build, which filed issues it fixes, and what is still broken. Use when the user asks to be told when to update Selkie or retest, asks what is in the new build or whether a fix has shipped, mentions a new release or tag, or when a QA session should keep an eye on upstream while testing continues.
---

# Watching Selkie builds

Selkie publishes a rolling pre-release called `latest` from main (`selkie-latest.apk`), and
tagged `v*` releases through semantic-release. The app bundles droidc at the commit in
`droidc.ref`, so "is my fix in this build" has two halves: the Selkie commits, and the droidc
commits between the old and new `droidc.ref`.

The user wants one thing from this: to be told when updating is worth their time, with enough
detail to decide. An update costs them a reinstall and a fresh session, so don't recommend one
for CI-only changes, and do say plainly what a build will *not* fix.

## What to do

1. **See what is installed.** `droidc --version` in the guest gives the droidc commit. That is
   the reliable identifier; the app's own version string has been the same for every rolling
   build.
2. **Compare.** `scripts/whats-in-build.sh` lists the user-visible Selkie and droidc changes
   between the installed build and `latest`, how far main is ahead of `latest`, and the state
   of main's Android runs. It only uses the GitHub API, so it works when git in the guest
   does not.
3. **Check your issues.** For each issue you care about, look at its state and, more
   importantly, whether the fixing commit is inside the range. An issue closed in droidc is
   not fixed for the user until a Selkie build pins a droidc that contains it. An open issue
   can already be fixed in the build (it just wasn't closed).
4. **Arm the watcher.** Run `scripts/watch-latest.sh` as a background task. It exits when
   `latest` moves or the set of tags changes, which wakes you. Re-arm it after each firing.
   Don't poll in the foreground.
5. **When it fires**, repeat step 2 against the new target before saying anything.

## What to tell the user

Lead with the verdict: update now, wait for the next one (and why), or nothing new for you.
Then, briefly:

- what the build adds or fixes that they would notice, by issue number where one exists;
- what it does not fix, especially blockers they already know about;
- anything they need to do or expect after updating (a new prompt, a setting, a migration);
- that the watcher is re-armed.

If a build only changes CI, tests or docs, one sentence is enough.

## Things that have gone wrong with builds

Worth checking when a build doesn't appear or looks odd:

- **No build for main's head.** Runs cancelled by the next merge, or by a repository
  transfer. `gh run list --branch main --workflow Android` shows it; check whether a later
  run is queued or whether someone needs to re-run it.
- **A fix merged but in a cancelled run.** It arrives with the next green run, not the one
  named after its commit.
- **A release with no APK.** A tag can exist, even marked "Latest", with no assets. Check
  `gh release view <tag> --json assets` before pointing the user at it.
- **Signing key differences.** Rolling builds and tagged releases have used different keys.
  An APK signed with a different key will not install over the existing app, and uninstalling
  deletes every container. Before recommending a move between channels, check how the release
  is signed (the release workflow says) and warn about data loss if the keys differ.
- **Repository moves.** Old `owner/repo` names redirect for most REST calls but not all `gh`
  commands; use the current names.

After the user updates, hand over to the `guest-qa` skill: run its smoke script, retest the
issues the build claims to fix, and comment on each with the result.
