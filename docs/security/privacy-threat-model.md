# Privacy Threat Model — Cough Counter

**Version:** 0.1.0  
**Status:** Approved for code-review enforcement  
**PRD Reference:** AC5 — All recorded data remains local to device with no outbound network sync  
**Related:** `docs/security/network-egress-policy.md`

---

## 1. Scope and Data Classification

### 1.1 Assets Handled by This App

| Asset | Sensitivity | Retention | Storage Location |
|---|---|---|---|
| Raw PCM audio frames | **Critical** — continuous microphone capture | **Zero** — never persisted | RAM/AudioRecord buffer only |
| Intermediate DSP features (energy, ZCR, mel vectors) | High | **Zero** — discarded after detection decision | RAM only |
| Cough event timestamps | Medium — personal health data | On device, user-deletable | Room DB (app-private storage) |
| Daily aggregate counts | Medium — personal health data | On device, user-deletable | Room DB (app-private storage) |
| App logs / diagnostics | Low | Logcat only (OS-controlled) | No persistent log file written by app |

### 1.2 Data-Flow Boundaries

```
Microphone
    │ raw PCM (RAM only, never written to disk)
    ▼
AudioRecord buffer  ──►  DspCoughDetector (in-process, RAM)
                              │
                              │ cough candidate event (boolean + timestamp)
                              ▼
                    CoughEventRepository
                              │ INSERT / UPDATE / DELETE (SQLite via Room)
                              ▼
                    App-private SQLite DB  (/data/data/<pkg>/databases/)
                              │
                              │ cursor / LiveData query
                              ▼
                    HistoryAndCorrectionUI (read only)

──────────────────────────────────────────────────
NO path crosses the process boundary to network,
external storage, content providers, or IPC peers.
──────────────────────────────────────────────────
```

---

## 2. OWASP Mobile Top 10 — Applicable Risks

| OWASP ID | Risk | Applicable? | Assessment |
|---|---|---|---|
| M1 | Improper Credential Usage | No | No credentials, accounts, or tokens exist |
| M2 | Inadequate Supply Chain Security | **Yes** | Third-party libraries could introduce network calls or SDK telemetry |
| M3 | Insecure Authentication/Authorization | No | No authentication surface |
| M4 | Insufficient Input/Output Validation | **Yes** | DSP frame processing; audio input must be bounds-checked to prevent buffer overflows |
| M5 | Insecure Communication | **Yes** | Any future accidental network permission/call would violate on-device guarantee |
| M6 | Inadequate Privacy Controls | **Yes** | Core risk: microphone + health data without consent misuse |
| M7 | Insufficient Binary Protections | Low | Not using reflection/dynamic code loading; APK obfuscation recommended |
| M8 | Security Misconfiguration | **Yes** | `android:networkSecurityConfig`, exported components, manifest permissions |
| M9 | Insecure Data Storage | **Yes** | Room DB must stay in app-private storage, no `MODE_WORLD_READABLE` |
| M10 | Insufficient Cryptography | Low | At-rest encryption not required for MVP; threat model justification documented in §4.5 |

---

## 3. Threat Enumeration

### THREAT-01: Raw Audio Exfiltration via Unintended Persistence

| Attribute | Detail |
|---|---|
| **Threat** | Raw PCM audio frames written to disk (internal or external storage), enabling offline recovery of sensitive audio |
| **Attack vector** | Accidental debug logging, crash dump libraries, screenshot/screen-record, backup |
| **Likelihood** | Medium (common developer mistake) |
| **Impact** | Critical — captures continuous ambient audio of user and bystanders |
| **Mitigation** | Never write audio buffers to any `File`, `OutputStream`, or `ContentResolver`. Code review checklist item (§5). Automated lint rule: flag any `FileOutputStream` / `MediaStore` write in `detection` or `monitoring` modules. |
| **Verification** | Grep for `FileOutputStream`, `openFileOutput`, `MediaStore`, `Environment.getExternal` in `detection/` and `monitoring/` packages — must return zero results. |

---

### THREAT-02: Metadata Leakage via System Log

| Attribute | Detail |
|---|---|
| **Threat** | Cough event timestamps, daily counts, or audio processing metadata logged to Logcat, accessible to other apps on rooted devices or via ADB in debug builds |
| **Attack vector** | `Log.d/v/i` with event data; third-party library verbose logging |
| **Likelihood** | Medium |
| **Impact** | Medium — health event timestamps are PII |
| **Mitigation** | Use a wrapper logger that strips event payloads in release builds (`BuildConfig.DEBUG` guard). Never log timestamps or counts at INFO/WARN/ERROR in release. |
| **Verification** | ProGuard/R8 removes `Log.d`/`Log.v` in release. Release build log inspection shows no event data. |

---

### THREAT-03: On-Device Data Exposure via Insecure Storage Configuration

| Attribute | Detail |
|---|---|
| **Threat** | Room database readable by other apps due to misconfigured storage mode, exported Content Provider, or external SD card placement |
| **Attack vector** | `MODE_WORLD_READABLE`, accidental `exported="true"` on ContentProvider, `getExternalFilesDir` usage |
| **Likelihood** | Low–Medium |
| **Impact** | High — exposes full cough history and daily health patterns |
| **Mitigation** | Room database opened in default app-private internal storage only. No ContentProvider exported. `android:allowBackup` assessed in §4.3. |
| **Verification** | Manifest review: no exported ContentProvider. Room builder uses `context.getDatabasePath()` under `filesDir`. Zero usages of `getExternalFilesDir` in data module. |

---

### THREAT-04: Network Exfiltration by Dependency or Future Code

| Attribute | Detail |
|---|---|
| **Threat** | A library dependency, future feature code, or misconfigured network client uploads event data or audio features to a remote endpoint |
| **Attack vector** | Transitive Maven dependency with analytics SDK; accidental `INTERNET` permission grant; future developer adding OkHttp/Retrofit |
| **Likelihood** | Medium (supply chain) |
| **Impact** | Critical — violates core on-device privacy guarantee (AC5) |
| **Mitigation** | See `network-egress-policy.md` for full controls. Zero `INTERNET` permission in manifest. Network Security Config blocks all cleartext and encrypted outbound. Dependency audit on every PR. |
| **Verification** | `grep -r "INTERNET" AndroidManifest.xml` must return zero. Runtime Charles/mitmproxy inspection during full session shows zero outbound connections. |

---

### THREAT-05: Foreground Service Abuse / Microphone Harvesting Beyond App Purpose

| Attribute | Detail |
|---|---|
| **Threat** | Foreground service keeps microphone open longer than needed, recording audio when user believes monitoring is stopped |
| **Attack vector** | Service lifecycle bug; `onDestroy` not releasing `AudioRecord`; recovery loop re-acquiring mic after user stop |
| **Likelihood** | Low (requires lifecycle bug) |
| **Impact** | Critical — covert ambient audio recording |
| **Mitigation** | `AudioRecord.release()` called in all stop/destroy paths; persistent notification always visible while service is live; `MonitoringServiceLifecycle` state machine enforces `stopped` releases mic (§ state machine in PRD). |
| **Verification** | Instrumented test: after `stopMonitoring()`, assert `AudioRecord` is in `STATE_UNINITIALIZED`; notification is dismissed within 2 s. |

---

### THREAT-06: Android Backup Exposing Cough History Off-Device

| Attribute | Detail |
|---|---|
| **Threat** | Android Auto Backup or ADB backup copies Room database to Google Drive or attacker-controlled ADB session |
| **Attack vector** | Default `android:allowBackup="true"` in manifest |
| **Likelihood** | Medium |
| **Impact** | High — health data leaves device without user awareness |
| **Mitigation** | Set `android:allowBackup="false"` OR implement `BackupAgent` that explicitly excludes the Room database files. Preferred: `false` for MVP to eliminate surface entirely. |
| **Verification** | Manifest check: `android:allowBackup="false"`. ADB backup test: `adb backup -apk -f test.ab <pkg>` produces empty/minimal archive. |

---

### THREAT-07: Third-Party SDK Telemetry (Supply Chain)

| Attribute | Detail |
|---|---|
| **Threat** | A library included at compile time (e.g., crash reporter, analytics, ML runtime) phones home with device identifiers, stack traces containing health data, or usage metrics |
| **Attack vector** | Transitive Gradle dependency; developer convenience library added without security review |
| **Likelihood** | High (without controls) |
| **Impact** | High — device fingerprinting + potential health data leakage |
| **Mitigation** | Banned SDK list enforced in `network-egress-policy.md`. Gradle dependency review on every PR. No Play Services / Firebase / Crashlytics unless exemption approved with audit log. |
| **Verification** | `./gradlew dependencies --configuration releaseRuntimeClasspath` output reviewed against banned list. |

---

### THREAT-08: Inter-Process Communication (IPC) Data Leakage

| Attribute | Detail |
|---|---|
| **Threat** | Bound service interface or broadcast receiver exposes cough events to unpermissioned third-party apps |
| **Attack vector** | Missing `android:permission` on Service/Receiver; implicit broadcast with cough data as extras |
| **Likelihood** | Low |
| **Impact** | Medium — event data readable by installed apps |
| **Mitigation** | All IPC components use `android:exported="false"` or restrict with `signature`-level permission. No implicit broadcasts carry health data. |
| **Verification** | Manifest review: every `<service>` and `<receiver>` either `exported="false"` or has explicit `permission`. |

---

## 4. Design Decisions and Justifications

### 4.1 Zero Audio Persistence
Raw audio frames **must never be written to any storage medium**. The detection pipeline is designed stateless with respect to audio — only the binary outcome (cough detected / not detected) crosses from the detection layer to the persistence layer. This is a hard architectural constraint, not a configuration option.

### 4.2 Minimal Permission Surface
Required permissions: `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`.  
Explicitly **not requested**: `INTERNET`, `ACCESS_NETWORK_STATE`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_CONTACTS`, `ACCESS_FINE_LOCATION`.

### 4.3 Backup Policy
`android:allowBackup="false"` for MVP. If user-initiated export is added in a future version, it must be an explicit user action with clear disclosure, and must not include raw audio features.

### 4.4 No Analytics or Crash Reporting with Cloud Egress
Standard crash reporters (Firebase Crashlytics, Sentry, Bugsnag) are **banned** because stack traces may contain health-correlated data. Local-only diagnostics (Android `ApplicationExitInfo` API) may be used if no upload path is introduced.

### 4.5 At-Rest Encryption Deferral
Room database is stored in app-private internal storage, protected by Android's application sandbox. Additional at-rest encryption (e.g., SQLCipher) is deferred for MVP because: (a) the sandbox boundary is sufficient for non-rooted devices, (b) health event timestamps without audio are lower sensitivity than raw audio, and (c) key management complexity is non-trivial. This decision must be revisited before any production release targeting clinical or regulated use cases.

---

## 5. Code Review Checklist (Enforceable)

Reviewers **must** verify the following on every PR touching `monitoring/`, `detection/`, `data/`, or `AndroidManifest.xml`:

- [ ] **No audio persistence:** Zero `FileOutputStream` / `openFileOutput` / `MediaStore` / `getExternalFilesDir` calls in `detection` or `monitoring` packages
- [ ] **No INTERNET permission:** `grep "INTERNET" AndroidManifest.xml` returns no results
- [ ] **No network client imports:** No `OkHttp`, `Retrofit`, `HttpURLConnection`, `java.net.Socket` in app source
- [ ] **No analytics/crash SDK:** No Firebase, Crashlytics, Sentry, Bugsnag, Amplitude, Mixpanel, or equivalent in `build.gradle` dependency trees
- [ ] **Secure storage only:** Room database path resolves to `context.filesDir` or `getDatabasePath()` — not external storage
- [ ] **No exported IPC:** All `<service>` and `<receiver>` are `exported="false"` or carry explicit `signature`-level permission
- [ ] **Backup disabled:** `android:allowBackup="false"` present in `<application>` tag
- [ ] **AudioRecord released on stop:** `MonitoringForegroundService.onDestroy` and `stopMonitoring()` paths call `audioRecord.release()`
- [ ] **No health data in logs:** Event timestamps and daily counts not logged at INFO/WARN/ERROR level in release variant

---

## 6. Residual Risk Summary

| Threat | Residual Risk | Acceptable for MVP? |
|---|---|---|
| THREAT-01 Raw audio persistence | Low (architectural control) | Yes |
| THREAT-02 Log metadata leakage | Low-Medium (release build guard) | Yes |
| THREAT-03 Insecure storage | Low (manifest + Room config) | Yes |
| THREAT-04 Network exfiltration | Low (zero-permission + NSC) | Yes |
| THREAT-05 Mic harvesting | Low (lifecycle control + notification) | Yes |
| THREAT-06 Backup exposure | Low (`allowBackup=false`) | Yes |
| THREAT-07 SDK supply chain | Medium (manual dependency review) | Yes — with process control |
| THREAT-08 IPC leakage | Low (exported=false) | Yes |

No threats are assessed as unacceptable residual risk for MVP provided checklist controls in §5 are enforced.
