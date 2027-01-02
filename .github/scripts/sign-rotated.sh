#!/usr/bin/env bash
# Re-signs release APKs with Selkie's release key plus an APK Signature Scheme v3 proof of rotation
# from the public MVP test key, so Android installs a signed release over a `latest`, `mvp` or local
# build (which are signed with the MVP key) and keeps its data, containers included. See docs/signing.md.
#
# The lineage lets the MVP key hand over installed data and signature permissions. Without the second,
# Android refuses the update with INSTALL_FAILED_DUPLICATE_PERMISSION: androidx.core declares a signature
# permission in the app, and the installed build defined it under the MVP key (#416). The cost is that
# an app signed with the public MVP key can be granted Selkie's signature permissions.
#
# It may not be used to go back: with no rollback or auth capability, an MVP-signed APK can't replace a
# rotated release. install-over-mvp.sh checks both directions on an emulator.
#
# Usage: sign-rotated.sh <apk>...   (each APK is replaced in place)
# Env:   SELKIE_KEYSTORE_FILE, SELKIE_KEYSTORE_PASSWORD, SELKIE_KEY_ALIAS, SELKIE_KEY_PASSWORD
#        (the release key, as for Gradle), and ANDROID_HOME.
set -euo pipefail

: "${SELKIE_KEYSTORE_FILE:?}" "${SELKIE_KEYSTORE_PASSWORD:?}" "${SELKIE_KEY_ALIAS:?}" "${SELKIE_KEY_PASSWORD:?}"
[ "$#" -gt 0 ] || { echo "usage: $0 <apk>..." >&2; exit 2; }

root=$(cd "$(dirname "$0")/../.." && pwd)
apksigner=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# The MVP key is public: its password is in the repo (keystore/, docs/signing.md).
old=(--ks "$root/keystore/selkie-mvp.jks" --ks-key-alias selkie-mvp
  --ks-pass pass:selkie-mvp-insecure --key-pass pass:selkie-mvp-insecure)
new=(--ks "$SELKIE_KEYSTORE_FILE" --ks-key-alias "$SELKIE_KEY_ALIAS"
  --ks-pass env:SELKIE_KEYSTORE_PASSWORD --key-pass env:SELKIE_KEY_PASSWORD)

"$apksigner" rotate --out "$work/lineage.0" --old-signer "${old[@]}" --new-signer "${new[@]}"
"$apksigner" lineage --in "$work/lineage.0" --out "$work/lineage" --signer "${old[@]}" \
  --set-installed-data true --set-shared-uid false --set-permission true --set-rollback false --set-auth false
"$apksigner" lineage --in "$work/lineage" --print-certs -v

cert_of() { keytool -list -v "$@" 2>/dev/null | sed -n 's/^\s*SHA256: //p' | head -1 | tr -d ':' | tr '[:upper:]' '[:lower:]'; }
mvp=$(cert_of -keystore "$root/keystore/selkie-mvp.jks" -storepass selkie-mvp-insecure -alias selkie-mvp)
rel=$(cert_of -keystore "$SELKIE_KEYSTORE_FILE" -storepass "$SELKIE_KEYSTORE_PASSWORD" -alias "$SELKIE_KEY_ALIAS")
[ -n "$mvp" ] && [ -n "$rel" ] && [ "$mvp" != "$rel" ]

for apk in "$@"; do
  # minSdk is 29 (watch 30), so rotating from API 28 puts the release key in the v3.0 block that
  # every supported device reads. apksigner's default (API 33) would leave Android 10 to 12 on the MVP key.
  "$apksigner" sign "${old[@]}" --next-signer "${new[@]}" --lineage "$work/lineage" \
    --rotation-min-sdk-version 28 --out "$work/signed.apk" "$apk"
  certs=$("$apksigner" verify -v --print-certs "$work/signed.apk")
  echo "$certs"
  # apksigner names the signer by the block Android reads: "V3.0 Signer: certificate SHA-256 digest: ..."
  # (older apksigners print "Signer #1 certificate ..."). The v3.0 block is what API 28 and up use.
  [ "$(sed -n 's/^Number of signers: //p' <<<"$certs")" = 1 ] || { echo "::error::$apk: expected one signer" >&2; exit 1; }
  signer=$(sed -nE 's/^(V3\.0 Signer|Signer #1): certificate SHA-256 digest: //p; s/^Signer #1 certificate SHA-256 digest: //p' <<<"$certs" | head -1)
  if [ "$signer" != "$rel" ]; then
    echo "::error::$apk: Android would see signer $signer, not the release key $rel" >&2
    exit 1
  fi
  history=$("$apksigner" lineage --in "$work/signed.apk" --print-certs)
  echo "$history"
  if ! grep -qi "$mvp" <<<"${history//:/}"; then
    echo "::error::$apk: its signing lineage doesn't include the MVP key, so it won't install over MVP builds" >&2
    exit 1
  fi
  mv "$work/signed.apk" "$apk"
done
