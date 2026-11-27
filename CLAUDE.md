# NutriRecorder – project notes

- Single Gradle module `:app`, run Gradle from the repo root. Package `com.nutrirecorder.app`; debug builds are `com.nutrirecorder.app.dev`.
- Toolchain copied from Run Analyzer (AGP 9.5.1, Kotlin 2.2.21, KSP, Room). The Samsung Health Data SDK AAR must be in `app/libs/` (gitignored); it needs the `kotlin.plugin.parcelize` plugin applied in `:app` (without it every SDK read fails with NoClassDefFoundError kotlinx.parcelize.Parceler).
- Reused code: `backup/*`, `ui/BackupUi.kt`, `ui/BackupViewModel.kt`, `ui/AutoBackupUi.kt` (backups), `ai/LlmClients.kt`, `Thinking.kt`, `KeyCipher.kt`, `ChatMedia.kt`, `ChatGptCodex.kt`, `TaskModels.kt` and `ui/Charts.kt`, `Components.kt`, `AppIcons.kt`, `ui/theme/*` come from Run Analyzer. Fixes there may need porting here.
- Health Connect sync is an outbox: `LogEntryEntity.version` vs `hcSyncedVersion`, deletes queued in `hc_pending_deletes`. Never write HC records outside `HealthConnectSync`. Undo (`NutriRepository.restore` / `restorePlacement`) and backup restore bump `version` so HC accepts the rewrite; photos of deleted entries are only removed after the undo window (`purgePhotos`, plus an orphan sweep at start-up).
- Instrumented tests live in `app/src/androidTest/java/com/nutrirecorder/app/`; end-to-end tests call `NutriApp.useDatabaseForTests()` with an in-memory database before launching `MainActivity`. Device runs: `emulator-5554` only (a physical phone is often attached).
- Delegation rules for agy are in the user's global CLAUDE.md (no project-specific agy settings file).
