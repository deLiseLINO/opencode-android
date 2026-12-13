# OpenCode for Android

The OpenCode app for Android, in Kotlin with Jetpack Compose and Material 3
Expressive. The iOS app is the spec: same features, flows, copy and server contract, with
Android-native visuals. Contributor and agent rules are in [AGENTS.md](AGENTS.md); parity with
iOS is tracked file by file in [docs/parity](docs/parity/README.md).

## Install this fork

Download `opencode-android.apk` from this repository's latest GitHub release and open it on
Android 13 or later. The app installs alongside the official app and development builds.
Pair your computer once using `opencode pair --remote`. To update, install a newer APK from
the same repository over the previous version.

See [Releasing](docs/releasing.md) for signing and upstream updates.

## Build

```sh
scripts/check.sh                 # translations, assembly, lint and unit tests for every module
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
```

Needs JDK 17, Android SDK platform 37.1 and build tools 37.0.0.

## License

OpenCode Android is licensed under the [MIT License](../LICENSE).
