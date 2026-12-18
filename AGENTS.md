# AGENTS.md — road-copilot

Road Copilot — Android navigation and predictive voice co-driver (Kotlin, Jetpack Compose, offline routing, OBD-II, Android Auto) with a Vue landing page in `site/`.

## Android APK release standard (mandatory)

All hdlopesrocha projects with Android APKs share one GitHub Releases asset naming convention:

| Asset | Pattern | Purpose |
| --- | --- | --- |
| Versioned APK | `<App>-v<X.Y.Z>.apk` | Immutable APK for release tag `vX.Y.Z` |
| Latest alias | `<App>-latest.apk` | Byte-identical copy of the versioned APK, refreshed on every stable release |

Rules:

- Every stable GitHub Release MUST attach both the versioned APK and the latest alias (plus `SHA256SUMS.txt` / national pack / notes where the repo publishes them).
- Public download links MUST target the latest alias via `https://github.com/hdlopesrocha/<repo>/releases/latest/download/<App>-latest.apk` so they always resolve to the newest stable release.
- Never publish debug or unsigned APKs; never move, delete or reuse a published tag — bump the version instead.
- Keep the landing page, release workflow, release notes and portfolio links aligned with these asset names.
- For this repository `<App>` is `RoadCopilot`: `RoadCopilot-vX.Y.Z.apk` and `RoadCopilot-latest.apk`, for example:
  - `RoadCopilot-v1.3.7.apk`
  - `RoadCopilot-latest.apk`
  - latest URL: `https://github.com/hdlopesrocha/road-copilot/releases/latest/download/RoadCopilot-latest.apk`

## Release procedure

1. Bump `versionName` / `versionCode` in `app/build.gradle.kts` and update the release notes.
2. Commit on `master`, create and push an annotated tag `vX.Y.Z`:
   ```bash
   git tag -a vX.Y.Z -m "Road Copilot vX.Y.Z"
   git push origin master --tags
   ```
3. `.github/workflows/android-release.yml` builds the signed release APK, verifies it with `apksigner`, stages `RoadCopilot-vX.Y.Z.apk`, `RoadCopilot-latest.apk`, `portugal-national-pack.zip` and `SHA256SUMS.txt`, and publishes the GitHub Release.
4. `.github/workflows/fix-release-assets.yml` is the historical maintenance migration that normalized older releases to the same convention; new releases must already satisfy it.

## Verification

- `./gradlew :app:assembleRelease` (release signing key in `release/roadcopilot-release.jks`)
- `apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk`
- Confirm both `RoadCopilot-vX.Y.Z.apk` and `RoadCopilot-latest.apk` are attached and byte-identical, and that the latest URL resolves.
