# Copilot instructions for Selkie

Selkie is the Android app (Kotlin, Jetpack Compose) that runs unmodified bootc container images
under proot, without root. The engine is droidc (droidc-dev/droidc, Rust), which Selkie launches as
a subprocess and talks to with newline-delimited JSON on stdout. droidc's `docs/design-mvp.md` is
the contract for that CLI and its events; `droidc.digest` pins the signed OCI index Selkie bundles.

Before you start, read `README.md` and the parts of `docs/` that cover the code you're changing
(`docs/architecture.md` for the overall shape, `docs/ui-previews.md` for previews and screenshots,
`docs/signing.md` for anything about keys or releases), and follow what they say.

## Layout

- `app/`: the phone and tablet app. Kotlin sources live under
  `app/src/main/kotlin/io/github/keplersj/selkie/`; Compose previews are in `ui/Previews.kt`, built
  from fixed `Fixtures`.
- `wear/` and `shared/watch/`: the Wear OS companion and the code it shares with the phone app.
- `native/selkie-compositor/`: the Rust Wayland compositor that draws the guest desktop into a
  `SurfaceView`.
- `third_party/bin/<abi>/`: native binaries Gradle copies into `jniLibs`. CI pulls the signed droidc
  engine and builds the other binaries; none are committed.

## Before you push

Native binaries aren't in the repository, so local Gradle runs use
`-Pselkie.allowMissingNative=true`. Run these and fix what they report:

```sh
./gradlew -Pselkie.allowMissingNative=true testDebugUnitTest :app:lintDebug :wear:lintDebug
./gradlew -Pselkie.allowMissingNative=true verifyRoborazziDebug
./gradlew -Pselkie.allowMissingNative=true -Pselkie.wear=false :app:compileReleaseKotlin
```

If you touch `native/selkie-compositor`, also run there:

```sh
cargo fmt --check
cargo clippy --all-targets --locked -- -D warnings
cargo test
```

CI (`.github/workflows/android.yml`) verifies and pulls droidc at `droidc.digest`, builds the APKs, runs the unit
tests, Roborazzi, Kover coverage and the emulator E2E. `qa.yml` runs Android lint, the compositor's
Rust checks, cargo-deny, actionlint and zizmor, and checks the PR title.

## Screenshots

- Every screen has `@Preview`s that Roborazzi turns into screenshot tests. Keep previews
  deterministic: pass data in as parameters (with the real call as the default), no I/O, no build
  values such as commit hashes or dates.
- When a change is meant to alter a screen, re-record only the affected goldens in
  `app/screenshots/`. You can put `[record screenshots]` in a pushed commit's message and the
  `screenshots.yml` workflow commits the new PNGs back to the branch. Never re-record goldens to hide
  an unintended change.

## Pull requests

- The PR title must be a Conventional Commit, such as `fix(terminal): keep the session on rotation`.
  Squash merges use the title as the commit, and semantic-release reads it. Allowed types: build,
  chore, ci, docs, feat, fix, perf, refactor, revert, style, test.
- One issue per session and per PR. Don't add unrelated fixes, even small ones; open or mention a
  separate issue instead.
- Before you start, check the open PRs for one that already fixes the same root cause or touches the
  same files, and say so in the PR if you overlap.
- For a tracking issue (one that lists several pieces of work), write `Part of #N`, not `Fixes #N`.
- Don't change `droidc.digest` unless the issue is about bumping droidc; pin PRs conflict with each
  other and the newest one wins.
- Keep the PR a draft until CI passes.
- Main only changes through the merge queue, so leave merging to the maintainers.

## Rules for the code

- Follow existing Linux standards for anything the guest sees, such as the XDG Base Directory spec,
  the FHS and LSB. Follow Android's platform guidance for anything the app does on the device.
- Keep the app ID `io.github.keplersj.selkie` and the signing setup as they are; key and release
  changes are for the maintainers.
- Never weaken a CI, lint, coverage or test gate to get a green run: don't skip, ignore or delete
  tests, don't add lint suppressions without a reason in a comment, don't lower coverage thresholds
  and don't flip `ENFORCE` in the workflows.
- Pin new GitHub Actions to a full commit SHA with the version in a comment, like the existing ones.
- Renovate and Dependabot handle version bumps, so don't bump unrelated dependencies in a PR.
- Add or update tests with every behaviour change, and update `docs/` when behaviour the docs
  describe changes.
