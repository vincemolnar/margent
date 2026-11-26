# Margent — instructions for Claude Code

Margent is an Android app for reviewing (mostly AI-generated) Markdown on a phone: the selection follows the scroll position, sentence by sentence and word by word, and you add keyboard or voice notes. **SPEC.md is the source of truth. Read it before every task.**

## Working rules

- Work one milestone at a time (SPEC.md → Milestones). Stop at the end of each milestone, summarise what was built and how to test it on the phone, and wait for review.
- Do not change the spec silently. If something in SPEC.md is wrong or impossible, say so and propose an edit to SPEC.md in the same change.
- `:core` is pure Kotlin/JVM: no `android.*` or `androidx.*` imports. Segmentation, cursor mapping, anchoring, export and import live there.
- Every pure function in `:core` gets JVM unit tests before UI that depends on it is written. Run `./gradlew :core:test` before declaring a task done.
- Target device: Samsung Galaxy S23 Ultra, Android 16. minSdk 33, targetSdk 36, compileSdk 37.2 (current AndroidX requires it; see SPEC.md → Platform and stack). Kotlin, Jetpack Compose, Material 3.
- No network permission except for the optional whisper model download. No analytics, no crash reporting services.
- Keep dependencies to those named in SPEC.md (Platform and stack); ask before adding others.

## Public repo hygiene

- Never commit real review documents, voice recordings or signing keys. Real test documents go in `fixtures-private/` (gitignored). Public fixtures in `core/src/test/resources/fixtures/` must be synthetic.
- `.gitignore` must cover: `fixtures-private/`, `*.jks`, `*.keystore`, `keystore.properties`, `local.properties`, `*.m4a` outside test resources, build outputs.

## Builds

- A GitHub Actions workflow builds a debug APK on every push to `main` and publishes it as the asset of a rolling `latest` pre-release, so it can be downloaded and installed directly on the phone.
- Debug builds use applicationId suffix `.debug` so they can coexist with a release build.

## Conventions

- Package: `app.margent` (rename if the owner provides a domain).
- Internal text offsets are UTF-16 indices into the source string; exported offsets are Unicode code points (see SPEC.md → Export format).
- Commit messages: imperative, one milestone task per commit where practical.
