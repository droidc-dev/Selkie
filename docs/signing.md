# Signing

Selkie has two signing keys.

- **The public MVP test key**, `keystore/selkie-mvp.jks` (alias `selkie-mvp`, store and key password
  `selkie-mvp-insecure`), signs debug builds, CI builds and the rolling `latest` prerelease, so those
  install over each other and over local builds. **It is public and insecure**: it is committed with its
  password, so anyone can build an APK that Android treats as an update to an MVP-signed Selkie. Do not
  rely on it for trust.
- **The private release key** signs versioned `v*` releases. Only the release workflow has it, from the
  `release` environment's secrets (`SELKIE_KEYSTORE_BASE64`, `SELKIE_KEYSTORE_PASSWORD`,
  `SELKIE_KEY_ALIAS`, `SELKIE_KEY_PASSWORD`), and it refuses to publish an APK signed with the MVP key.

Android only upgrades an app across signing keys when the new APK proves the rotation (APK Signature
Scheme v3). So release APKs are signed by `.github/scripts/sign-rotated.sh`, which adds a signing
lineage from the MVP key to the release key, with rotation from API 28 so every supported device
(minSdk 29) sees the release key. A release therefore installs over a `latest`, `mvp` or local build and
keeps its data, containers included.

The lineage gives the MVP key no rollback, permission or auth capability. Once a device has a release,
an MVP-signed APK (including the next `latest`) can't be installed over it: going back means
uninstalling, which deletes every container in `files/` (Selkie sets `allowBackup="false"`). Android CI
checks the rotation on every run against a throwaway release key.

The application ID is expected to change once Selkie is stable. Android treats a new ID as a separate
app with its own data, so that change needs a way to carry containers across; key rotation can't help.

## Releases

Releases are cut by `.github/workflows/release.yml` with semantic-release: it tags the version, drafts
the GitHub release, builds and signs the APKs, uploads them, and only then publishes the release and
marks it Latest. It stays a dry run until the repo variable `RELEASE_ENABLED` is `true`.

semantic-release needs a starting tag. Push it as a **bare git tag** (`git tag v0.1.0 <sha> && git push
origin v0.1.0`) and don't create a GitHub release for it: nothing attaches an APK to a release made by
hand, and GitHub shows the newest non-prerelease as Latest.

R8 (minify + resource shrinking) is on for release with keep rules for the Termux terminal libraries
(JNI) and kotlinx.serialization in `app/proguard-rules.pro`.
