# Release Checklist — Cough Counter v0.1.0

**Version:** 0.1.0  
**Audience:** Release engineer, security reviewer, QA lead  
**Related docs:** `docs/security/review-report.md`, `docs/security/privacy-threat-model.md`,
`docs/security/network-egress-policy.md`, `docs/data/event-daily-contract.md`,
`docs/operations/monitoring-runbook.md`, `docs/user/corrections-guide.md`

> **How to use this checklist:** Work through each section in order. Mark each item with
> `[x]` when verified. Do not build the release APK until every item is checked. Record the
> name of the person who verified each section in the **Sign-off** block at the end.

---

## 1. Security Gates

> Source of truth: `docs/security/review-report.md` (8/8 checks pass, post-remediation)

### 1.1 Manifest Permissions

- [ ] **CHK-01** — No `INTERNET` or network permissions in `AndroidManifest.xml`.  
  Verify: `grep -r "INTERNET\|ACCESS_NETWORK_STATE\|ACCESS_WIFI_STATE" app/src/main/AndroidManifest.xml` returns **zero results**.

- [ ] **CHK-02** — `res/xml/network_security_config.xml` present with `cleartextTrafficPermitted="false"` and an explicit empty `<trust-anchors/>` block (FIX-SEC-1 applied).  
  Verify: open the file and confirm:
  ```xml
  <base-config cleartextTrafficPermitted="false">
      <trust-anchors/>
  </base-config>
  ```

- [ ] **CHK-06** — All `<service>` and `<receiver>` components in `AndroidManifest.xml` are `exported="false"` or restricted by a `signature`-level permission.  
  Verify: `BootReceiver` and `MonitoringForegroundService` both carry `android:exported="false"`.

- [ ] **CHK-07** — `android:allowBackup="false"` is present on the `<application>` tag.  
  Verify: `grep "allowBackup" app/src/main/AndroidManifest.xml` returns `false`.

### 1.2 Network Client Code

- [ ] **CHK-03** — Zero HTTP client imports in `app/src/main/`.  
  Verify: `grep -r "okhttp3\|retrofit2\|HttpURLConnection\|java.net.Socket\|ktor.client" app/src/main/` returns **zero results**.

### 1.3 Dependency Audit

- [ ] **CHK-04** — No banned SDK in `releaseRuntimeClasspath` (FIX-SEC-3: `auditNetworkDeps` task wired to `assembleRelease`).  
  Verify: `./gradlew auditNetworkDeps` completes without violations.  
  Banned groups checked: `okhttp3`, `retrofit2`, `volley`, `firebase`, `gms`, `sentry`, `bugsnag`, `mixpanel`, `amplitude`, `ktor-client`, `launchdarkly`, `play-services-ads`.

### 1.4 Data Storage

- [ ] **CHK-05** — Room database stored in app-private storage only; no exported `ContentProvider`; no external storage usage.  
  Verify: `DataModule.kt` uses `Room.databaseBuilder(context, …)` with `ApplicationContext`. Grep `getExternalFilesDir\|MODE_WORLD_READABLE\|ContentProvider` in `data/` — zero results.

---

## 2. Data Integrity

### 2.1 Room Migration

- [ ] `MIGRATION_1_2` is present in `CoughCounterDatabase.kt` (adds `event_type TEXT NOT NULL DEFAULT 'COUGH'` to `cough_events`; recreates `daily_counts` with composite PK `(local_date, event_type)`).

- [ ] `fallbackToDestructiveMigration()` has been **removed** from the production `provideDatabase` function in `DataModule.kt` (FIX-SEC-2 applied).  
  Verify: `grep "fallbackToDestructiveMigration" app/src/main/` returns **zero results** in production sources.

- [ ] **Device upgrade test:** Install the v1 APK on a test device, add at least 10 events, then install the v0.1.0 APK over it (do not clear data). Confirm all events are present and daily counts are correct after migration.

### 2.2 Schema Export

- [ ] Room schema export is configured (`room.schemaLocation` annotation processor argument in `build.gradle.kts`). The `app/schemas/` directory contains the exported JSON schema.

### 2.3 Invariants

- [ ] Unit tests for INV-1 through INV-5 (`docs/data/event-daily-contract.md`) pass in `CoughRepositoryTest`.

---

## 3. Privacy

### 3.1 Threat Model Coverage

- [ ] All 8 threats in `docs/security/privacy-threat-model.md §3` are mitigated:

  | Threat | Mitigation Confirmed |
  |---|---|
  | THREAT-01 Raw audio exfiltration | `[ ]` Zero `FileOutputStream`/`MediaStore` in `detection/` and `monitoring/` |
  | THREAT-02 Log metadata leakage | `[ ]` R8/ProGuard `isMinifyEnabled = true` in release build; no event data at INFO+ in release |
  | THREAT-03 Insecure storage | `[ ]` Room DB in app-private storage; no exported ContentProvider |
  | THREAT-04 Network exfiltration | `[ ]` CHK-01 + CHK-02 + CHK-04 all pass |
  | THREAT-05 Mic harvesting | `[ ]` `AudioRecord.release()` called in all stop/destroy paths |
  | THREAT-06 Backup exposure | `[ ]` `android:allowBackup="false"` confirmed |
  | THREAT-07 SDK supply chain | `[ ]` `auditNetworkDeps` passes; no Firebase/GMS/analytics in classpath |
  | THREAT-08 IPC leakage | `[ ]` All components `exported="false"` or signature-restricted |

### 3.2 Network Egress Policy Compliance

- [ ] `docs/security/network-egress-policy.md` code review checklist (§7) verified — all 8 items pass.

- [ ] **Runtime mitmproxy/Charles inspection** (required per `review-report.md §6` and `network-egress-policy.md §6.1`):
  - Install release APK on test device.
  - Route device traffic through proxy.
  - Start monitoring, trigger 10+ synthetic cough events, navigate all screens, stop monitoring.
  - **Result:** Zero HTTP/HTTPS requests from app process in proxy log.
  - [ ] Inspection completed on release build — result: **PASS**

- [ ] **ADB network stats check** (`network-egress-policy.md §6.2`): `rxBytes=0` and `txBytes=0` for app UID after 5-minute session.

### 3.3 Privacy Policy

- [ ] A privacy policy is accessible to users before or during app installation (e.g., Play Store listing page links to privacy policy URL).
- [ ] Privacy policy accurately describes: microphone use for on-device cough detection; no cloud sync; local-only storage; user ability to delete data.

---

## 4. Testing Sign-off

### 4.1 Unit Tests

- [ ] All **33 unit tests** pass: `./gradlew testDebugUnitTest`  
  Scope: `CoughRepositoryTest`, `CoughDetectorTest`, `MonitoringStateTest`, `MonitoringNotificationManagerTest`, `DetectionHarnessTest`.

### 4.2 Integration and UI Tests

- [ ] All **12 integration/UI tests** compile and pass: `./gradlew connectedDebugAndroidTest`  
  Scope: `MonitoringIntegrationTest`, `LifecycleReliabilityTest`, `BlockedStateTest`, `HistoryScreenTest`.

### 4.3 Detection Validation

- [ ] Detection validation harness run against `test/samples/` recordings.
- [ ] Precision, recall, and F1 report generated at `docs/qa/sample-validation-report.md`.
- [ ] Precision ≥ target and recall ≥ target (thresholds defined in `docs/detection/thresholds.yaml`).

### 4.4 Soak Test

- [ ] **24-hour soak test** completed on a physical device per `docs/qa/soak-test-report-template.md`.
- [ ] Soak test report filled in, signed off, and stored.
- [ ] During soak test: service remained `ACTIVE` (or recovered correctly after mic conflicts); no `STORAGE_WRITE_FAILED` errors; latency SLA (p95 ≤ 2 000 ms end-to-end) maintained.

### 4.5 Lifecycle Reliability

- [ ] `BlockedStateTest` passes: all five `BlockedReason` transitions verified.
- [ ] `LifecycleReliabilityTest` passes: service survives simulated OS kill + restart; state restored correctly from `SharedPreferences`.

---

## 5. Build Configuration

### 5.1 Release Build

- [ ] `isMinifyEnabled = true` in the `release` build type of `app/build.gradle.kts`.
- [ ] ProGuard rules reviewed — no rules that inadvertently preserve HTTP client classes or suppress security-relevant warnings.
- [ ] Release APK built with signing config (keystore not checked into source control).
- [ ] `./gradlew assembleRelease` completes without `auditNetworkDeps` violations or build warnings treated as errors.

### 5.2 Dependency Audit

- [ ] `libs.versions.toml` reviewed — AGP, Kotlin, Compose BOM, Room, Hilt versions are current and no known CVEs.
- [ ] `./gradlew dependencies --configuration releaseRuntimeClasspath` output reviewed. No banned SDKs. No unexpected transitive dependencies.
- [ ] Any transitive dependency exclusions in `build.gradle.kts` are documented with comments explaining the reason.

---

## 6. Operational Readiness

- [ ] `docs/operations/monitoring-runbook.md` reviewed and accurate for this release.  
  Verify: all 5 error codes match `BlockedReason` enum in `MonitoringState.kt`; OEM guidance is current.

- [ ] `docs/user/corrections-guide.md` reviewed and accurate for this release.  
  Verify: edit/delete flows match `HistoryScreen.kt` and `CorrectionBottomSheet.kt` implementation; daily recount description matches `event-daily-contract.md §3`.

- [ ] OEM battery optimization guidance (runbook §4) is available in-app or linked from the blocked-state notification.

---

## 7. Final Sign-off

All items in sections 1–6 must be checked before this block is completed.

| Gate | Verified by | Date | Result |
|---|---|---|---|
| Security (§1) | | | ☐ PASS / ☐ FAIL |
| Data integrity (§2) | | | ☐ PASS / ☐ FAIL |
| Privacy (§3) | | | ☐ PASS / ☐ FAIL |
| Testing (§4) | | | ☐ PASS / ☐ FAIL |
| Build (§5) | | | ☐ PASS / ☐ FAIL |
| Operational readiness (§6) | | | ☐ PASS / ☐ FAIL |

**Release decision:**

- [ ] All gates PASS → **Approved to sign APK and submit to Play Store internal track.**
- [ ] One or more gates FAIL → **Hold release. File blocking issue(s) before proceeding.**

| Role | Name | Date | Signature |
|---|---|---|---|
| Release Engineer | | | |
| QA Lead | | | |
| Security Reviewer | | | |
