# NutriRecorder – project notes

- Single Gradle module `:app`, run Gradle from the repo root. Package `com.nutrirecorder.app`; debug builds are `com.nutrirecorder.app.dev`.
- Toolchain copied from Run Analyzer (AGP 9.5.1, Kotlin 2.2.21, KSP, Room). The Samsung Health Data SDK AAR must be in `app/libs/` (gitignored).
- Reused code: `ai/LlmClients.kt`, `Thinking.kt`, `KeyCipher.kt`, `ChatMedia.kt`, `ChatGptCodex.kt`, `TaskModels.kt` and `ui/Charts.kt`, `Components.kt`, `AppIcons.kt`, `ui/theme/*` come from Run Analyzer. Fixes there may need porting here.
- Health Connect sync is an outbox: `LogEntryEntity.version` vs `hcSyncedVersion`, deletes queued in `hc_pending_deletes`. Never write HC records outside `HealthConnectSync`.
- Instrumented tests live in `app/src/androidTest/java/com/nutrirecorder/app/`; end-to-end tests call `NutriApp.useDatabaseForTests()` with an in-memory database before launching `MainActivity`. Device runs: `emulator-5554` only (a physical phone is often attached).
- Delegation rules for agy are in the user's global CLAUDE.md (no project-specific agy settings file).
