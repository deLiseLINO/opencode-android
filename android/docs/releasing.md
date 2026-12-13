# Android releases

The [Android APK workflow](../../.github/workflows/custom-android-build.yml) builds this fork
from `custom`. Pull requests run the tests and assemble an unsigned release APK. Only a
successful build on `custom` can publish a signed APK and `SHA256SUMS` to GitHub Releases.

## Set up signing

Use a dedicated PKCS12 keystore with one key. Keep an offline backup of the keystore and its
password. Android requires the same signing identity for updates.

Set these values in **Settings → Secrets and variables → Actions**:

| Name | Type | Value |
| --- | --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Secret | Base64-encoded PKCS12 file |
| `ANDROID_KEYSTORE_PASSWORD` | Secret | Password for both the keystore and its key |
| `APK_SIGNER_SHA256` | Variable | SHA-256 of the signing certificate in lowercase hex, without colons |

## Publish an update

Push Android changes through a pull request to `custom`, or select **Actions → Android APK → Run workflow**.
Choose **Force** to rebuild an unchanged revision. The release package is `ai.opencode.mobilecode.inbox`.

The APK version and GitHub tag use the latest stable `android/vX.Y.Z` tag reachable from the
imported upstream revision. For example, `0.9.4-1` is the first fork release based on `0.9.4`.
The next is `0.9.4-2`. After importing `0.9.5`, the first release is `0.9.5-1`. Only release
tags count toward the suffix. Android uses the workflow run number as its separate `versionCode`
so updates still install when the suffix resets.

At 03:30 UTC the workflow checks [OpenCode Mobile](https://github.com/anomalyco/opencode-mobile)
for changes under `android/` since the revision in `.github/android-upstream`. It applies the
diff locally and tests the resulting tree before updating `custom`. If changes conflict, resolve
them in a branch, update `.github/android-upstream` to the imported commit and open a pull request.
