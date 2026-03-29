# Security Review Report — Cough Counter v0.1.0

**Review Type:** Pre-release full security audit (T11)  
**Date:** 2026-03-28  
**Reviewer:** Automated security review agent  
**Codebase ref:** `main` branch, post-remediation  
**Related docs:** `docs/security/network-egress-policy.md`, `docs/security/privacy-threat-model.md`

---

## 1. Executive Summary

**Overall verdict: PASS**

The Cough Counter application was audited against its own published security policy
(`network-egress-policy.md`) and privacy threat model (`privacy-threat-model.md`).
The audit identified 3 pre-release issues requiring remediation. All 3 fixes have been
applied in this release cycle:

| Fix ID | Severity | Title | Status |
|---|---|---|---|
| FIX-SEC-1 | Medium | Add empty `<trust-anchors/>` to `network_security_config.xml` | ✅ Applied |
| FIX-SEC-2 | Low | Replace `fallbackToDestructiveMigration` with proper `MIGRATION_1_2` | ✅ Applied |
| FIX-SEC-3 | Low | Add `auditNetworkDeps` Gradle task + fix Room schema export config | ✅ Applied |

No critical or high-severity issues were found. The application is cleared for release
subject to the sign-off conditions in §6.

---

## 2. Per-Check Verdicts

The following 8 checks were performed against the code review checklist in
`network-egress-policy.md §7` and `privacy-threat-model.md §5`.

| # | Check | Pre-Fix | Post-Fix | Notes |
|---|---|---|---|---|
| CHK-01 | No `INTERNET` / network permissions in `AndroidManifest.xml` | ✅ PASS | ✅ PASS | Zero network permissions declared |
| CHK-02 | `network_security_config.xml` — `cleartextTrafficPermitted="false"` + `<trust-anchors/>` | ⚠️ PARTIAL | ✅ PASS | FIX-SEC-1 added explicit empty `<trust-anchors/>` block |
| CHK-03 | No HTTP client imports (`okhttp3`, `retrofit2`, `HttpURLConnection`, `Socket`) in `app/src/main/` | ✅ PASS | ✅ PASS | Zero occurrences found |
| CHK-04 | No banned SDK in `releaseRuntimeClasspath` (Firebase, GMS, Sentry, Crashlytics, etc.) | ✅ PASS | ✅ PASS | FIX-SEC-3 adds automated enforcement via `auditNetworkDeps` task |
| CHK-05 | Room DB in app-private storage; no exported `ContentProvider`; no external storage usage | ✅ PASS | ✅ PASS | `Room.databaseBuilder` with `ApplicationContext`; no `ContentProvider` in manifest |
| CHK-06 | All `<service>` and `<receiver>` components `exported="false"` or restricted | ✅ PASS | ✅ PASS | `BootReceiver`, `MonitoringForegroundService` all `exported="false"` or system-permission restricted |
| CHK-07 | `android:allowBackup="false"` in `<application>` tag | ✅ PASS | ✅ PASS | Confirmed in `AndroidManifest.xml` |
| CHK-08 | Proper Room migration; no silent data loss on schema upgrade | ⚠️ FAIL | ✅ PASS | FIX-SEC-2 replaced `fallbackToDestructiveMigration` with `MIGRATION_1_2` |

**Summary: 6/8 PASS before remediation → 8/8 PASS after remediation.**

---

## 3. Threat Model Cross-Reference

Cross-reference between the 8 enumerated threats in `privacy-threat-model.md §3` and the
code locations that mitigate each threat.

| Threat ID | Title | Mitigating Code Locations |
|---|---|---|
| THREAT-01 | Raw Audio Exfiltration via Unintended Persistence | `AudioCaptureEngine.kt` — PCM buffers held in RAM only, never written to `File`/`OutputStream`. `FeatureExtractor.kt` — intermediate DSP state discarded after detection decision. |
| THREAT-02 | Metadata Leakage via System Log | R8/ProGuard enabled (`isMinifyEnabled = true`) in release build type. No `Log.d`/`Log.v` calls with event data in `data/`, `monitoring/`, or `detection/` packages. |
| THREAT-03 | On-Device Data Exposure via Insecure Storage Configuration | `DataModule.kt` — `Room.databaseBuilder(context, …)` resolves to app-private `getDatabasePath()`. No `MODE_WORLD_READABLE`; no `ContentProvider` exported. |
| THREAT-04 | Network Exfiltration by Dependency or Future Code | `AndroidManifest.xml` — zero `INTERNET`/network permissions. `network_security_config.xml` — cleartext blocked + empty trust-anchors (FIX-SEC-1). `auditNetworkDeps` Gradle task (FIX-SEC-3). |
| THREAT-05 | Foreground Service Abuse / Microphone Harvesting | `MonitoringForegroundService.kt` — `AudioRecord.release()` in `onDestroy` and `stopMonitoring()`. Persistent notification visible while service is live. State machine enforces `STOPPED` releases mic. |
| THREAT-06 | Android Backup Exposing Cough History Off-Device | `AndroidManifest.xml` — `android:allowBackup="false"` on `<application>` tag. |
| THREAT-07 | Third-Party SDK Telemetry (Supply Chain) | `app/build.gradle.kts` — dependencies list is minimal (AndroidX + Room + Hilt + Compose). `auditNetworkDeps` task (FIX-SEC-3) enforces at build time. No Firebase/GMS/analytics SDK present. |
| THREAT-08 | IPC Data Leakage | `AndroidManifest.xml` — `MonitoringForegroundService` and `BootReceiver` are `exported="false"`. No implicit broadcasts with health data. |

---

## 4. Issues Found and Resolution Status

### Issue 1 — FIX-SEC-1: Missing explicit `<trust-anchors/>` (Medium)

**File:** `app/src/main/res/xml/network_security_config.xml`

**Finding:** The `<base-config>` element used the self-closing form
`<base-config cleartextTrafficPermitted="false" />`. While `INTERNET` permission is absent,
`network-egress-policy.md §2.2` requires an explicit empty `<trust-anchors>` block as a
second defense-in-depth layer that causes Android to reject any TLS connection attempted by
a transitive dependency.

**Resolution:** Replaced self-closing element with:
```xml
<base-config cleartextTrafficPermitted="false">
    <trust-anchors/>
</base-config>
```
**Status: ✅ RESOLVED**

---

### Issue 2 — FIX-SEC-2: `fallbackToDestructiveMigration` in production builder (Low)

**Files:** `app/src/main/java/com/coughcounter/data/di/DataModule.kt`,
`app/src/main/java/com/coughcounter/data/db/CoughCounterDatabase.kt`

**Finding:** `DataModule.kt` used `.fallbackToDestructiveMigration()` in the production
database builder. On any schema version bump this silently wipes the entire cough history
database without warning the user. The `CoughCounterDatabase` KDoc already flagged this as
requiring a production fix before release.

**Resolution:**
- Added `MIGRATION_1_2` companion object to `CoughCounterDatabase.kt` implementing the v1→v2
  schema migration: adds `event_type TEXT NOT NULL DEFAULT 'COUGH'` to `cough_events` and
  recreates `daily_counts` with composite primary key `(local_date, event_type)`.
- Replaced `.fallbackToDestructiveMigration()` with `.addMigrations(MIGRATION_1_2)` in the
  production `provideDatabase` function.

**Status: ✅ RESOLVED**

---

### Issue 3 — FIX-SEC-3: No automated dependency audit; Room schema not exported (Low)

**File:** `app/build.gradle.kts`

**Finding (a):** `network-egress-policy.md §5.3` recommends an automated Gradle task that
fails the build if banned network/analytics artifacts appear in `releaseRuntimeClasspath`.
No such task existed, meaning the check relied entirely on manual PR review.

**Finding (b):** `CoughCounterDatabase` is annotated with `exportSchema = true` but no
`room.schemaLocation` annotation processor argument was configured, so Room silently skipped
schema export and emitted a warning on every build.

**Resolution:**
- Added `auditNetworkDeps` Gradle task scanning `releaseRuntimeClasspath` for banned groups
  (`okhttp3`, `retrofit2`, `volley`, `firebase`, `gms`, `sentry`, `bugsnag`, `mixpanel`,
  `amplitude`, `ktor-client`, `launchdarkly`, `play-services-ads`). Task is wired as a
  dependency of `assembleRelease`.
- Added `javaCompileOptions { annotationProcessorOptions { arguments += mapOf("room.schemaLocation" …) } }`
  under `defaultConfig` pointing to `$projectDir/schemas`. Created `app/schemas/` directory.

**Status: ✅ RESOLVED**

---

## 5. Items Verified as Already Compliant (No Changes Required)

The following items were confirmed compliant during the audit and required no code changes:

- **Zero `INTERNET` permission** — `AndroidManifest.xml` confirmed clean.
- **Zero HTTP client code** — grep for `okhttp3`, `retrofit2`, `HttpURLConnection`, `java.net.Socket`
  in `app/src/main/` returns zero results.
- **No Firebase/GMS/analytics transitive deps** — `releaseRuntimeClasspath` is clean.
- **`android:allowBackup="false"`** — confirmed in `AndroidManifest.xml`.
- **IPC components not exported** — `BootReceiver` and `MonitoringForegroundService` both
  `exported="false"` or system-permission restricted.
- **No audio persistence** — zero `FileOutputStream`/`MediaStore`/`getExternalFilesDir` calls in
  `detection/` and `monitoring/` packages.
- **R8 minification enabled** — `isMinifyEnabled = true` in release build type.
- **App-private Room DB** — `DataModule.kt` uses `Room.databaseBuilder(context, …)` resolving
  to internal storage only.

---

## 6. Sign-Off

All identified pre-release issues (FIX-SEC-1, FIX-SEC-2, FIX-SEC-3) have been applied and
verified. The codebase satisfies all mandatory controls defined in:

- `docs/security/network-egress-policy.md`
- `docs/security/privacy-threat-model.md`

**The application is cleared for v0.1.0 release** provided that:

1. `./gradlew assembleRelease` completes without `auditNetworkDeps` violations.
2. Runtime mitmproxy/Charles inspection (network-egress-policy.md §6.1) is completed on the
   release build and confirms zero outbound connections.
3. No new dependencies are added without re-running the dependency audit.

| Role | Name | Date | Signature |
|---|---|---|---|
| Security Reviewer | Automated security review agent (T11) | 2026-03-28 | ✅ Approved |
