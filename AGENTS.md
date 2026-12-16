# OpenCode Mobile: agent rules

One repo for both apps, the relay and their shared packages. Read the AGENTS.md of the folder you
work in before changing it; each keeps its own rules, specs and verification.

- iOS: [ios/AGENTS.md](ios/AGENTS.md)
- Android: [android/AGENTS.md](android/AGENTS.md) (iOS is the spec; parity map in `android/docs/parity`)
- Relay: [relay/README.md](relay/README.md)
- Packages: `packages/*`

- This Android fork uses `custom`. Write commit messages, pull requests, and comments in English, even while the repository is private.
- `.github/workflows/custom-android-build.yml` tests Android changes, publishes signed APKs and checks for stable Android releases daily. `.github/android-upstream` records the last imported revision. Keep private repository history and signing material out of this repository.
- Push notifications are native in OpenCode (`packages/core/src/push` in anomalyco/opencode). A change
  to the wire format touches that, `relay`, and both apps together.
