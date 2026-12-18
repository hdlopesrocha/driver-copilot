# Road Copilot release signing key

`roadcopilot-release.jks` is the open-source release signing keystore used to sign
`RoadCopilot-vX.Y.Z.apk` and `RoadCopilot-latest.apk` builds published on GitHub Releases.
It produces signed release builds (`isDebuggable = false`, not debug builds) that can be installed
directly on Android. Passwords are stored as repository defaults in `app/build.gradle.kts` and can
be overridden with `ROADCOPILOT_KEYSTORE_PATH`, `ROADCOPILOT_KEYSTORE_PASSWORD`,
`ROADCOPILOT_KEY_ALIAS` and `ROADCOPILOT_KEY_PASSWORD` for a private distribution key.
