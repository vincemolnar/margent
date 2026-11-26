# Margent

An Android app for reviewing Markdown on a phone: the selection follows the scroll position,
sentence by sentence and word by word, and you add keyboard or voice notes.
[SPEC.md](SPEC.md) is the specification.

## Modules

| Module | What it is |
| --- | --- |
| `:core` | Pure Kotlin/JVM: segmentation, cursor mapping, anchoring, export. No Android imports. |
| `:app` | The Android app (`app.margent`). |
| `:voicespike` | M0, a throwaway voice and share test app (`app.margent.voicespike`). It goes away once M3 lands. |

## Install on the phone

Every push to `main` builds debug APKs and attaches them to the rolling
[`latest` pre-release](../../releases/tag/latest):

- `margent-debug.apk`: the app (`app.margent.debug`)
- `margent-voicespike-debug.apk`: the M0 spike (`app.margent.voicespike.debug`)

Open the release page on the phone, download the APK, and allow installs from the browser
when Android asks.

Each new APK installs over the previous one only if every build is signed with the same
debug key. CI uses the repository secret `DEBUG_KEYSTORE_BASE64` (a base64-encoded debug
keystore with alias `androiddebugkey` and passwords `android`) when it is set. Without the
secret, each CI run signs with a fresh key, so you have to uninstall before updating.

## Build locally

Requirements: JDK 17 or newer, and the Android SDK (`sdk.dir` in `local.properties`).

```sh
./gradlew :core:test                  # JVM unit tests of the core
./gradlew :voicespike:testDebugUnitTest
./gradlew assembleDebug               # both debug APKs
```

To sign local builds with the same key as CI, set `MARGENT_DEBUG_KEYSTORE` to the
keystore's path.
