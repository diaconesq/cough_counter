# AGENTS.md
# Project-wide conventions for all agents working on this repo.
# Read this before starting any task.

## Git Commits
- **Commit after every completed wave** (wave integration check passed).
- **Commit after scaffold fixes or remediation** that unblocks a wave.
- Commit message format:
  ```
  <type>: <short description>

  - bullet list of key changes

  Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
  ```
- Types: `feat`, `fix`, `chore`, `docs`, `test`, `refactor`
- Always include the `Co-authored-by` trailer.
- If no git repo exists at project start: `git init` + initial commit before Wave 1 output.

## Architecture
- **Language:** Kotlin + Jetpack Compose + Hilt + Room + Coroutines/Flow
- **Package root:** `com.coughcounter`
- **Pattern:** Clean-ish layered MVVM — data / domain / ui / monitoring / detection modules
- **Detection output type:** `DetectionEvent` (NOT `CoughEvent` — that is the Room entity)
- **Event types:** `COUGH` and `THROAT_CLEAR` — always tracked and counted separately
- **DailyCount PK:** composite `(local_date, event_type)` — never a single unified row

## Detection
- Dual-profile heuristic DSP: cough profile + throat clear profile (see `docs/detection/dsp-spec.md`)
- Thresholds in `docs/detection/thresholds.yaml` — single source of truth, always read before tuning
- EMA noise floor is **suspended during active events** (`suspend_during_event=true`) — §9.2 is authoritative

## Data Integrity
- Daily counts derived transactionally from `cough_events` table — no drift allowed
- Soft-delete only (`is_deleted` flag) — hard deletes are banned
- All mutations via `@Transaction` in `CoughRepositoryImpl`

## Privacy
- Zero outbound network — `INTERNET` permission is banned from `AndroidManifest.xml`
- No raw audio retention — only timestamps, confidence, event type stored
- Enforce `network_security_config.xml` with `cleartextTrafficPermitted="false"` AND empty `<trust-anchors/>` inside `<base-config>`
- `android:allowBackup="false"` + `data_extraction_rules.xml` excludes `domain="database"` from cloud-backup and device-transfer
- All services/receivers must remain `android:exported="false"`

## Security
- `auditNetworkDeps` Gradle task is wired to `assembleRelease` — run it before every release build
- Room schema version must be incremented with a proper `Migration` object — never use `fallbackToDestructiveMigration` in production builder
- Security review report: `docs/security/review-report.md` (8/8 checks, 8/8 threats mitigated)

## Release Gates
- See `docs/release/checklist.md` for the full pre-release gate checklist
- Run 24-hour soak test per `docs/qa/soak-test-report-template.md` before any production release

## Versioning Process (MUST FOLLOW ON EVERY BUILD/DEPLOY)
- **version.properties** at repo root is the single source of truth for `VERSION_CODE` and `VERSION_NAME`.
- **versionCode** auto-increments on every `preBuild` (Gradle task `incrementVersionCode`).
  Never edit `VERSION_CODE` manually unless resetting after a failed/aborted build.
- **versionName** follows semver — bump manually in `version.properties` before deploying:
  - `patch` (x.y.**Z**) — bug fixes, cosmetic/UI tweaks
  - `minor` (x.**Y**.0) — new user-visible features
  - `major` (**X**.0.0) — architectural overhauls
- **Before every deploy:**
  1. Bump `VERSION_NAME` in `version.properties` if the change warrants it.
  2. Add a `ReleaseNote("x.y.z", listOf(...))` entry to `AboutDialog.kt` for the new version.
  3. **Preferred install path:** `./gradlew installDebug` — automatically validates release notes before installing (no manual gate step needed).
  4. **If using `adb install` directly:** it bypasses the release-notes gate — always run `./gradlew validateReleaseNotes` manually first, then build and install: `./gradlew assembleDebug && adb install -r ...`
- ADB install command (USB, Pixel 8 Pro):
  ```powershell
  $adb = "C:\Users\crist\AppData\Local\Microsoft\WinGet\Packages\Google.PlatformTools_Microsoft.Winget.Source_8wekyb3d8bbwe\platform-tools\adb.exe"
  & $adb -s 38261FDJG00DVD install -r app\build\outputs\apk\debug\app-debug.apk
  ```

## Detection Review & Labeling System (plan-20260329-debug)
- **EventLabel enum**: UNREVIEWED / TRUE_POSITIVE / FALSE_POSITIVE / FALSE_NEGATIVE — stored as String in Room
- **Snippet storage**: `filesDir/snippets/{eventId}.wav` — 16kHz mono int16, 4s per event. EXCLUDED from cloud-backup AND device-transfer in `data_extraction_rules.xml` (biometric audio)
- **Ring buffer**: `PcmRingBuffer(480_000)` in MonitoringForegroundService — lazy-allocate, OOM → null (no-clip mode)
- **MissedCoughSignal**: `@Singleton SharedFlow<String>` bus for FN capture path — UI observes to open FnCaptureScreen
- **FnCaptureScreen**: scrub-and-tap Slider (0..30000ms) + MediaPlayer with DisposableEffect cleanup
- **HistoryScreen**: always add `DisposableEffect(Unit) { onDispose { viewModel.stopSnippet() } }` to stop playback on nav exit
- **Export ZIP**: staged in `cacheDir/export_staging/`, written to Downloads via MediaStore IS_PENDING guard, returned as `content://` FileProvider URI — NEVER `file://`
- **Retention policy**: 7 days OR 500 clips (whichever first); `missed_cough_pending.wav` is always skipped
- **SnippetRetentionManager trigger points**: app onCreate + service ACTION_START + every 50th clip write
- **DB version**: now 3 (MIGRATION_2_3 adds label/snippet_path/features_json columns)
- **gem-planner timeout risk**: large complex plans (>800 lines YAML) can cause AI model timeout after 2-3h. Mitigation: keep plans ≤800 lines, split TFLite into separate plan (plan-20260329-tflite)

## Android Testing (Instrumented / Connected)
- **Espresso version:** `3.7.0` — required for API 36 (`InputManager.getInstance()` crash fixed in 3.7.0)
- **Kotlin:** `2.0.21` — use `org.jetbrains.kotlin.plugin.compose` plugin; remove legacy `composeOptions` block
- **AGP / Gradle:** `8.7.3` / `8.9` — keep in sync; mismatches cause silent test runner failures
- **TestActivity:** must be registered in `app/src/debug/AndroidManifest.xml` with `android:exported="false"`
- **Keyguard bypass:** call `setShowWhenLocked(true)` / `setTurnScreenOn(true)` before `super.onCreate()` in TestActivity
- **AssistChip clicks:** use `performTouchInput { click(Offset(x=20f, y=center.y)) }` — chip consumes default center click
- **Pipeline race conditions:** launch coroutines with `CoroutineStart.UNDISPATCHED` in integration tests
- **Hilt test deps:** reference version catalog aliases — hardcoded versions silently diverge on Hilt bumps
- **FGS type guard:** `FOREGROUND_SERVICE_TYPE_MICROPHONE` is API 30+ (`Build.VERSION_CODES.R`) — NOT API 29 (Q)
- **Android 14+ FGS:** use `TYPE_NONE` (literal `0`) when `RECORD_AUDIO` is not yet granted; request permission from Activity before starting service

## ML Training Data Workflow (READ THIS before any threshold tuning or model work)

### Export ZIP contents (produced by the app)
- `clips/` — WAV files, 16kHz mono int16, 4s each (2s pre + 2s post event), named `{event_id}.wav`
- `labels.csv` — columns: `event_id, timestamp_ms, event_type (COUGH|THROAT_CLEAR), label (TRUE_POSITIVE|FALSE_POSITIVE|FALSE_NEGATIVE|UNREVIEWED), confidence, duration_ms, snr_db, spectral_flux, band_energy_ratio, zcr`
- `features.json` — full per-frame DSP features for each event (for model training or threshold analysis)
- `manifest.json` — app version, export timestamp, device, total counts by label

### How to get the ZIP from the phone (wireless, no USB needed)
```powershell
# Device ID for the Pixel 8 Pro (wireless ADB — must be on same WiFi):
$DEVICE = "adb-38261FDJG00DVD-V6pMOs._adb-tls-connect._tcp"
$ADB = "C:\Users\crist\AppData\Local\Microsoft\WinGet\Packages\Google.PlatformTools_Microsoft.Winget.Source_8wekyb3d8bbwe\platform-tools\adb.exe"

# Pull the export ZIP (user triggers export from app Settings screen):
& $ADB -s $DEVICE pull /sdcard/Download/cough_export.zip D:\code\cough_counter\training_data\
```
- If device ID has changed (re-pair), run: `& $ADB devices` to find the new ID.
- The app exports to Downloads; filename includes timestamp: `cough_export_YYYYMMDD_HHmmss.zip`

### What to do with the ZIP (Copilot-assisted iteration)
1. User shares "pull the zip" → Copilot runs `adb pull` above
2. Copilot unzips to `D:\code\cough_counter\training_data\{timestamp}\`
3. Copilot analyzes `labels.csv` + `features.json`:
   - Identify FP cluster patterns (which features are elevated in false positives?)
   - Identify FN patterns (what's different about soft throat clears that were missed?)
   - Suggest updated `docs/detection/thresholds.yaml` values
4. Copilot generates Python training script: `training_data/train_model.py`
   - Trains a TFLite classifier (MobileNet-style or simple DNN) on labeled WAV clips
   - Input: same DSP features as the heuristic pipeline (spectral flux, BER, ZCR, SNR, duration)
   - Output: `training_data/model_output/cough_classifier.tflite` + `label_map.txt`
5. User copies `.tflite` into `app/src/main/assets/` → Copilot wires it into the detection pipeline

### How to deploy improved model back to the phone
```powershell
# After placing .tflite in app/src/main/assets/ and building:
& $ADB -s $DEVICE install -r app\build\outputs\apk\debug\app-debug.apk
```
- Or use `.\gradlew installDebug` from repo root (re-installs without uninstalling — data preserved; also auto-validates release notes)

### Target: soft throat clears
- Primary FN problem: soft throat clears have low SNR, gradual onset (>150ms), low BER (<0.20)
- Current heuristic is under-detecting them — threshold tuning alone may not be enough
- TFLite model trained on labeled clips is the right long-term fix
- Short-term: lower `throat_clear_profile.band_energy_ratio_500_2000hz_min` cautiously and monitor FP rate

## Validation Harness
- Long recordings go in `test/samples/recordings/`
- Ground-truth annotations: `test/samples/annotations/{filename}.csv` — columns: `timestamp_ms, event_type, notes`
- Harness config: `test/samples/harness_config.yaml` (tolerance_ms, min_confidence_override, event_type_filter)
- Report output: `docs/qa/sample-validation-report.md`
