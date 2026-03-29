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

## Validation Harness
- Long recordings go in `test/samples/recordings/`
- Ground-truth annotations: `test/samples/annotations/{filename}.csv` — columns: `timestamp_ms, event_type, notes`
- Harness config: `test/samples/harness_config.yaml` (tolerance_ms, min_confidence_override, event_type_filter)
- Report output: `docs/qa/sample-validation-report.md`
