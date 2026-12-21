# Publishing an Android app update

The production client update channel reads only `docs/app-update.json` from the
production branch. A GitHub Release, draft, prerelease, CI artifact, or candidate
report does **not** publish an update to users.

## One-time repository setup

1. Build and sign the official APK with the same release key used for existing
   installations.
2. Open the release APK's certificate details and obtain its SHA-256 certificate
   fingerprint.
3. In GitHub, open **Settings → Secrets and variables → Actions → Variables**.
4. Add the repository variable `APP_SIGNER_SHA256` with the 64-character
   hexadecimal SHA-256 fingerprint. Do not put the signing key or passwords in
   this variable.

The publishing workflow deliberately fails closed if this fingerprint is absent
or the uploaded APK is signed by a different certificate.

## Publish

1. Create a normal, non-draft, non-prerelease GitHub Release containing exactly
   one official APK.
2. Wait for **Validate release candidate** to finish. This workflow only creates
   a candidate report; it never changes the production update manifest.
3. Open **Actions → Publish Android app update → Run workflow**.
4. Enter the exact release tag and the user-facing changelog.
5. Set **Force update**:
   - **Off**: clients may choose “Update now” or “Skip for now”.
   - **On**: clients must update and must not be allowed to skip.
6. Tick **I have reviewed the release and want to publish it to all users** only
   after checking the release, version, APK, signature, and changelog.
7. Run the workflow. It verifies the package name, version code, APK signature,
   configured signing certificate, asset size, and SHA-256 before committing the
   production manifest.

The workflow rejects prereleases, drafts, wrong package IDs, APKs signed by an
unexpected key, and version codes that are not newer than the published version.
It never publishes a candidate automatically.

## Manifest behavior

`forceUpdate` is a JSON boolean. Missing values in older manifests are treated
as `false` for backward compatibility. Invalid values reject the manifest.
The Android client reads this field at startup. When true, it blocks normal use and
removes the skip/dismiss actions until the update is installed. When false, it
shows both **Update now** and **Skip for now**. Forced updates override the user's
optional-update preference. If the device is offline or GitHub cannot be reached,
the client cannot know that a new forced update has been published; the gate takes
effect once the production manifest is successfully fetched. Android still
controls package installation and may require the user to confirm installation.
