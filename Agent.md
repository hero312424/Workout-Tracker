# Rules for this repository

- **Loop Metadata:** **Loop Mode:** `mobile-apk` (`releases/workout-tracker.apk`) | **Visual Overview:** `documentation/overview.html` *(sole `documentation/` file)* | **Notifications:** `silent-local` *(via `../overview.html` & chat)*
- **Current-state docs only:** `README.md` / `Agent.md` describe active behavior only (no changelogs/audit logs).
- **App & crypto invariants:**
  - **Clean edition (`com.workouttracker.clean`):** Empty Week A/B (`SeedTemplates.buildCleanSeed()`), `friendsRelease` via `keystore.properties` if present, R8 (`isMinifyEnabled = true`), tests+lint -> `releases/workout-tracker.apk`.
  - **Byte-exact `WTV1` `.wtenc` interop:** `VaultCrypto.kt` MUST remain byte-compatible with `Private Health OS` (`crates/phos-crypto/src/wtenc.rs`).
  - **Build dir:** `layout.buildDirectory` = `~/.cache/workout-tracker-android-build/app` (`app/build.gradle.kts`).
- **Cut on sight:** `>600`-LOC files/`>80`-LOC funcs, duplicate Compose cards/dialogs, unused Kotlin/resources, dead `libs.versions.toml` deps, `.bak`, changelogs, extra `documentation/` files.
- **Protected (never break; refactors ok if behavior & coverage hold):**
  - **Files:** `Unbenanntes Dokument.gdoc`, `releases/workout-tracker.apk`, `keystore.properties`, `local.properties` (gitignored; NEVER read).
  - **Training:** Week A/B parity, collapsible A/B chooser, `WorkoutTimeMode` (`Full`, `½ Sets`, `Plyo + 5D`, `Quick KB`), `SetMode` (`Normal`, `Dense`, `3×Max`), creation-only Normal/5D/3×Max toggle (`TemplateEditorSheetContent` + `AddAdHocExerciseDialog`), per-set Strength logging (`SetLogHelper`).
  - **Catalog, WOD & Editing:** Canonical cross-week `ExerciseCatalog` + wheel picker (`ExercisePickerWheel`), `BlockKind.WOD` (`EMOM` all/alternating `A/B/C`, `For Time`, `Rounds`, `AMRAP`), offline `MovementPrAnalyzer` (Epley e1RM, `1+/3+/5+/10+` RM table, `60–95%` strip, WOD benchmarks, live `NEW PR` Train badge), drag-reorder & swipe delete/archive (`archivedItems` + Train skip-for-today with Undo).
  - **State & Settings:** `active_workout_drafts.json` (excluded from `.wtenc`), merge-aware History edits (`updatedAtEpochMs`), progression sliders, default strength rest (`normalRestSec`, `60s–240s`), `languageCode` (`en`/`de` live bilingual Settings toggle), GitHub Releases APK updater (`GitHubReleaseUpdater`, `INTERNET` permission strictly for HTTPS release checks/downloads, `githubReleaseRepo` in `gradle.properties`).
  - **Timers:** Sealed `ActiveTimerUiState` (`WorkoutTimerCoordinator`, `50 ms` ticker) with configurable `Dense` (`5D` cadence/rounds), `3×Max` (sets/rest), and per-exercise `Normal` rest, round/phase-preserving live in-place adjustments (`LiveTimerAdjuster`) synced bidirectionally with linked `Train` drafts, full-screen `WorkoutTimerService` + lock-screen/shade controls (`Pause`/`Resume`, `Failure -> Rest`, `+15s`, `+1 Rd`/`Next`, `Stop`), Red/Blue/Amber/Emerald tones, ring+counter, 10s prep/min/end cues.
  - **Timer Workflows:** `▶ Rest` bar (`-15s/+15s`), inline `Train` & active-timer steppers (`±15s` / smart `±5s`/`±15s` / `±1 Rd`) with 1-tap `Save default` / `Reset` to `TemplateItem`, inline tap-to-expand editing in `TemplateEditorSheet` (preserving `item.id`), in-place preset `Update` / `Save as New`, 1-tap Tabata (`20/10 × 8`) & chained MIX builder (`↑`/`↓`/duplicate/cap 12, total `MM:SS`), `HALFWAY`/`STAGE_TRANSITION` cues with guaranteed audio-focus unducking, 1-tap `BlockKind.WOD` timer integration with active/next movement display & round/duration write-back.
  - **BLE HR:** Offline BLE HR (`0x180D`/`0x2A37`, WHOOP/Suunto/straps) via `HeartRateMonitorCoordinator` (manual connect, bounded reconnect, 10s stale guard), `maxHrBpm` (`140–220`, Z1–Z5), header pills + full-screen badge.
  - **HR Persistence:** Persisted session HR summary (`avgHrBpm`/`peakHrBpm`/`hrZoneSec` Z1–Z5 on `WorkoutSession`, History & CSV export), local `hr_sensor_config.json` (excluded from `.wtenc`).
  - **Import & vault:** Quick template import, one-shot read-only `.json`/`.wtenc` import (never mutating `DriveVaultConfig`), `WTV1` vault with pull-merge before auto-push/foreground resume (`>= 30 s` debounce) and timestamped session/preset delete tombstones (capped at 2,000).
- **Self-reinforcing engineering loop:** `/new-feature` queues `new features/<slug>.md`; daily `03:00` (`project-spec-implementer`) ships & deletes specs; Fri `02:00` (`project-codebase-review`) prunes behind gate, stamps `.last_reviewed_sha`, `/grill-me`-gates proposals; Fri `05:00` (`project-overview-updater`) owns `documentation/overview.html` & `../overview.html`.
- **Mandatory Zero-Regression Gate, Release APK & Rollback:**
  - **Checkpoint:** `PRE_SHA=$(git rev-parse HEAD)`. NEVER read/print/stage `keystore.properties`, `local.properties`, `*.jks`, `*.keystore`.
  - **Gate (0 skipped/failing):** `JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest lintDebug`
  - **Release APK (app/res changed):** `JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew assembleRelease && mkdir -p releases && cp "$HOME/.cache/workout-tracker-android-build/app/outputs/apk/release/app-release.apk" releases/workout-tracker.apk` *(local-only; manual GitHub publish via `./scripts/publish_github_release.sh`)*
  - **Rollback:** Restore tracked files to `$PRE_SHA`; delete only new untracked source files (keep `releases/*.apk`, `keystore.properties`, `local.properties`).

## Do Not Re-Propose

- *(1 concise bullet per rejected `/grill-me` proposal.)*
