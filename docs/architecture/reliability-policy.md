# Android Reliability Envelope & Lifecycle Policy

**Document ID:** reliability-policy  
**Version:** 1.0.0  
**Status:** Approved — T1 deliverable  
**Plan ID:** plan-20260328-224400  
**Depends on:** `docs/PRD.yaml`, `docs/security/privacy-threat-model.md`  
**Consumed by:** T5 (MonitoringForegroundService implementation)

---

## 1. Minimum API Level Decision

### 1.1 Recommended Minimum: API 26 (Android 8.0 Oreo)

| Requirement | Minimum API | Rationale |
|---|---|---|
| `AudioRecord` (16 kHz mono) | 16 | Universally available |
| `FOREGROUND_SERVICE` | 26 | Mandatory — background services without foreground notification are killed immediately on API 26+ |
| `FOREGROUND_SERVICE_MICROPHONE` type | 29 | Required for microphone access in a background foreground service |
| `POST_NOTIFICATIONS` runtime permission | 33 | Runtime grant required; API ≤ 32 grants silently |
| `BOOT_COMPLETED` broadcast | 16 | Universally available |

**Decision: `minSdkVersion = 26`**

**Rationale:**

1. `FOREGROUND_SERVICE` without a bound notification is not viable below API 26 — Android 8.0 introduced mandatory foreground-service notifications as a core OS contract. Running below API 26 would require a fundamentally different architecture.
2. API 26 represents less than 2% of active Android devices (2024 Play Console data); the operational cost of supporting it exceeds user benefit.
3. The project's use of Kotlin coroutines, Hilt, and Jetpack Compose targets API 26+ idioms natively.

### 1.2 Graceful Degradation Notes

| API Level Range | Degradation |
|---|---|
| API 26–28 | `FOREGROUND_SERVICE_MICROPHONE` type unavailable. Service still starts; microphone access depends on OEM policy. Emit `FOREGROUND_SERVICE_START_FAILED` if audio capture denied. Flag in release notes: API 26–28 support is best-effort only. |
| API 29–32 | Full feature set minus `POST_NOTIFICATIONS` runtime grant. Notification channel created but no permission dialog shown; notification appears silently. |
| API 33+ | Full feature set. `POST_NOTIFICATIONS` runtime permission must be requested and granted before service start. |

> **Note for API 26–28:** `FOREGROUND_SERVICE_MICROPHONE` (introduced API 29) is the formal OS declaration that a foreground service uses the microphone. On API 26–28, the service can still hold `AudioRecord`, but there is no system-enforced type declaration. OEMs on these API levels may restrict background audio capture regardless. Document this limitation prominently in the user-facing FAQ.

---

## 2. Foreground Service Lifecycle Policy

### 2.1 Service Identity

- **Service class:** `MonitoringForegroundService`
- **Service type:** `FOREGROUND_SERVICE_MICROPHONE` (API 29+); no type declaration on API 26–28
- **Notification channel:** `monitoring_status` (importance: `IMPORTANCE_LOW` — silent, persistent)
- **`onStartCommand` return:** `START_STICKY` (see §2.4)

### 2.2 Start Precondition Checks

The service **must** verify all preconditions synchronously in `onStartCommand` before beginning audio capture. Failing any check transitions the state machine to `blocked` immediately.

| Check | Failure error code | Recovery action |
|---|---|---|
| `RECORD_AUDIO` permission granted | `PERMISSION_DENIED_AUDIO` | Surface blocked-state screen; user must grant permission |
| `POST_NOTIFICATIONS` granted (API 33+) | `FOREGROUND_SERVICE_START_FAILED` | Request permission before service start; if denied, service cannot show mandatory notification |
| `AudioRecord` initialises successfully | `MICROPHONE_UNAVAILABLE` | Enter blocked state; begin 30 s recovery polling (§5) |
| `startForeground()` succeeds within 5 s | `FOREGROUND_SERVICE_START_FAILED` | Log failure; surface blocked-state screen |

**Precondition check sequence (ordered):**

```
1. Check RECORD_AUDIO permission
2. Check POST_NOTIFICATIONS permission (API 33+)
3. Attempt AudioRecord initialisation
4. Call startForeground() with persistent notification
5. Begin monitoring loop
```

Any failure in steps 1–4 must call `stopSelf()` and emit the corresponding error code before returning from `onStartCommand`.

### 2.3 What Triggers `FOREGROUND_SERVICE_START_FAILED`

This error code is emitted when:

- `startForeground()` throws `ForegroundServiceStartNotAllowedException` (API 31+) — e.g., app in background when `startForegroundService()` is called
- `POST_NOTIFICATIONS` is denied on API 33+ and the notification channel cannot be created
- `startForegroundService()` is called but `startForeground()` is not called within 5 seconds (ANR from OS)
- OEM battery restriction prevents the service from entering the running state (detected indirectly via `BOOT_COMPLETED` receiver not firing or service being immediately killed post-start)

### 2.4 Restart Policy: START_STICKY

`onStartCommand` **must** return `START_STICKY`.

**Rationale:** `START_STICKY` causes the OS to recreate the service after a process kill, passing a `null` intent. This is appropriate for a monitoring daemon that should always be running while the user has enabled monitoring.

**Behaviour on `null` intent restart:**
- Re-run all precondition checks (§2.2)
- If preconditions pass: resume monitoring immediately; log `service_restart` event with timestamp
- If preconditions fail: enter `blocked` state; do **not** loop restart — wait for user action

**Not used:** `START_REDELIVER_INTENT` (intent redelivery is irrelevant for a monitoring daemon) or `START_NOT_STICKY` (would suppress auto-restart, violating the 24/7 requirement).

### 2.5 Reboot Recovery: BOOT_COMPLETED

The app **must** register a `BroadcastReceiver` for `android.intent.action.BOOT_COMPLETED`.

**Policy:**
- On `BOOT_COMPLETED`, check whether monitoring was active at shutdown (persisted in `SharedPreferences` key `monitoring_was_active`)
- If `true`: attempt to start `MonitoringForegroundService` via `startForegroundService()`
- If start fails (OEM restriction, permission revoked): emit `AUTO_RESUME_BLOCKED`; surface notification prompting user to manually restart

**OEM restriction caveat (§4):** On Xiaomi MIUI, Samsung OneUI, and Huawei EMUI, `BOOT_COMPLETED` delivery may be suppressed or delayed. The app **must not** silently fail — it must surface `AUTO_RESUME_BLOCKED` to the user if monitoring was active before reboot and has not resumed within a configurable window (default: 2 minutes after the first app foreground).

**Receiver declaration:**
```xml
<receiver
    android:name=".monitoring.BootReceiver"
    android:exported="false"
    android:permission="android.permission.RECEIVE_BOOT_COMPLETED">
    <intent-filter>
        <action android:name="android.intent.action.BOOT_COMPLETED" />
    </intent-filter>
</receiver>
```

> **Privacy note:** `exported="false"` is mandatory per `privacy-threat-model.md §5`.

### 2.6 Clean Stop vs Unexpected Kill

| Event | Classification | State persisted | Recovery action |
|---|---|---|---|
| User taps Stop in UI | **Clean stop** | `monitoring_was_active = false` | No auto-restart |
| `onDestroy()` called by OS (low memory, system) | **Unexpected kill** | `monitoring_was_active = true` | `START_STICKY` restarts service |
| Process killed by OEM battery manager | **Unexpected kill** | `monitoring_was_active = true` | `START_STICKY` attempts restart; if blocked, `AUTO_RESUME_BLOCKED` |
| `AudioRecord` error during monitoring | **Unexpected kill equivalent** | `monitoring_was_active = true` | Service self-recovers via §5 microphone conflict policy |
| Device reboot | **Unexpected kill** | `monitoring_was_active` read from prefs | `BOOT_COMPLETED` receiver handles recovery |

**Clean stop contract:** In all clean stop paths, `AudioRecord.release()` **must** be called before `stopSelf()`. This is a hard requirement from `privacy-threat-model.md THREAT-05`.

---

## 3. Blocked State Policy

### 3.1 Definition

The `blocked` state indicates monitoring **cannot run** and **cannot automatically recover** without user action or an external condition change. Entering `blocked` state is always visible to the user — silent monitoring failure is explicitly prohibited.

### 3.2 Blocked State Triggers and Policy

#### TRIGGER-1: `PERMISSION_DENIED_AUDIO`

| Attribute | Detail |
|---|---|
| **Trigger** | `RECORD_AUDIO` permission not granted or revoked at runtime |
| **Error code** | `PERMISSION_DENIED_AUDIO` |
| **UX** | Blocked-state screen with CTA: "Grant microphone permission" → deep-links to app settings |
| **Service action** | Immediately call `stopSelf()`; release `AudioRecord` if held |
| **Recovery condition** | User grants `RECORD_AUDIO`; taps "Retry" |
| **Auto-resume** | No — requires explicit user action |

#### TRIGGER-2: `MICROPHONE_UNAVAILABLE`

| Attribute | Detail |
|---|---|
| **Trigger** | `AudioRecord` fails to initialise; another app holds exclusive mic access; hardware error |
| **Error code** | `MICROPHONE_UNAVAILABLE` |
| **UX** | Blocked-state screen with CTA: "Close other audio apps and retry" |
| **Service action** | Release `AudioRecord`; begin 30 s recovery polling (§5); remain in `recovering` sub-state |
| **Recovery condition** | `AudioRecord` initialises successfully on retry |
| **Auto-resume** | Yes — via 30 s polling (§5); no user action required if mic becomes available |

#### TRIGGER-3: `FOREGROUND_SERVICE_START_FAILED`

| Attribute | Detail |
|---|---|
| **Trigger** | Service cannot enter foreground; notification permission denied; OEM restriction |
| **Error code** | `FOREGROUND_SERVICE_START_FAILED` |
| **UX** | Blocked-state screen with CTA: "Check notification settings" or "Check battery settings" |
| **Service action** | `stopSelf()` without audio capture |
| **Recovery condition** | User resolves root cause (grants notification permission / disables battery restriction) and taps "Retry" |
| **Auto-resume** | No |

#### TRIGGER-4: `AUTO_RESUME_BLOCKED`

| Attribute | Detail |
|---|---|
| **Trigger** | `BOOT_COMPLETED` received, monitoring was active at shutdown, but service restart was blocked by OEM policy |
| **Error code** | `AUTO_RESUME_BLOCKED` |
| **UX** | Persistent notification: "Monitoring stopped — tap to resume" |
| **Service action** | Do not attempt further auto-restart; wait for user tap |
| **Recovery condition** | User taps "Resume" in notification or opens app and taps "Start" |
| **Auto-resume** | No — OEM killed the restart; further attempts will also be killed |

### 3.3 Universal Blocked State Rules

1. **Silent monitoring is prohibited.** If the service cannot run, the UI **must** display the blocked-state screen or a persistent notification. There is no silent failure mode.
2. **AudioRecord must be released** in all blocked state transitions.
3. **Blocked state must persist across process death.** The blocked reason must be stored in `SharedPreferences` and re-surfaced if the user re-opens the app while in blocked state.
4. **Blocked state must be clearable.** Any blocked state can be exited by the user via explicit UI action once the root cause is resolved.

---

## 4. OEM Battery Restriction Guidance

### 4.1 Overview

Android's standard power management is augmented by OEM-specific battery optimisation layers that can kill foreground services, suppress `BOOT_COMPLETED` delivery, or prevent service restarts entirely. These restrictions are the primary source of uptime degradation beyond the baseline Android SLA.

### 4.2 Known OEM Restrictions

#### Xiaomi / MIUI

| Restriction | Behaviour | Detectable? |
|---|---|---|
| "Autostart" disabled | `BOOT_COMPLETED` not delivered; service not restarted after kill | **No** — silent suppression |
| MIUI battery optimisation | Aggressive process kill; background service killed within minutes of screen-off | **No** — indistinguishable from OS kill |
| "No restrictions" battery mode | Required for reliable 24/7 operation | **Yes** — can query `PowerManager.isIgnoringBatteryOptimizations()` |

**Mitigation:** Request `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (must be listed in manifest, approved by Play Store for legitimate use cases). Surface Xiaomi-specific guidance ("Settings → App info → Other permissions → Enable Autostart") when MIUI is detected via `Build.MANUFACTURER`.

#### Samsung / OneUI

| Restriction | Behaviour | Detectable? |
|---|---|---|
| "Sleeping apps" / "Deep sleeping apps" | Service killed; `BOOT_COMPLETED` may not fire | **No** |
| "Restrict background activity" | Service killed after ~3 minutes of screen-off | **No** |
| Battery optimisation | Kills services not in the "Unrestricted" category | **Partial** — `isIgnoringBatteryOptimizations()` reflects Samsung's battery mode |

**Mitigation:** Guide user to "Settings → Device care → Battery → App power management → Add app to 'Never sleeping apps' list". Detect Samsung via `Build.MANUFACTURER.equals("samsung", ignoreCase = true)`.

#### Huawei / EMUI (and HarmonyOS)

| Restriction | Behaviour | Detectable? |
|---|---|---|
| "Protected apps" not enabled | Service killed on screen-off; `BOOT_COMPLETED` suppressed | **No** |
| "Battery optimisation" aggressive mode | Service killed within seconds of screen-off | **No** |
| Background processes limit | Hard cap on concurrent background services | **No** |

**Mitigation:** Guide user to "Settings → Apps → (app) → Battery → Enable 'Run in background'" and "Phone Manager → Protected apps → Enable". Detect via `Build.MANUFACTURER` contains "huawei" or "honor".

### 4.3 Detectable vs Undetectable Restrictions

| Restriction type | Detection method | Reliability |
|---|---|---|
| Android standard battery optimisation | `PowerManager.isIgnoringBatteryOptimizations()` | High — standard API |
| OEM autostart disabled | None — silent | N/A |
| OEM aggressive kill (MIUI, EMUI) | None — indistinguishable from OS kill | N/A |
| `BOOT_COMPLETED` suppression | Inferred if monitoring was active at shutdown and has not resumed after app foreground | Heuristic only |

### 4.4 Recommended Implementation

1. **On first run:** Request `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with in-app explanation dialog.
2. **On OEM device detection:** Show OEM-specific settings deep-link card in onboarding and settings screen.
3. **On `AUTO_RESUME_BLOCKED`:** Include OEM-specific guidance text in the blocked-state UX.
4. **Periodic check:** On each app foreground, check `isIgnoringBatteryOptimizations()`; surface warning banner if `false` and monitoring is enabled.

---

## 5. Microphone Conflict Handling

### 5.1 Conflict Detection

Android does not provide a direct `AudioFocus`-equivalent for microphone capture. Microphone conflicts must be detected reactively:

- `AudioRecord.startRecording()` returns `ERROR` or `ERROR_INVALID_OPERATION` — another app holds exclusive access
- `AudioRecord.read()` returns `ERROR_DEAD_OBJECT` — the audio server reset (common when another app starts/stops capture)
- `AudioRecord.getState()` returns `STATE_UNINITIALIZED` after a previously working session

### 5.2 Conflict Policy

```
Conflict detected
    │
    ▼
1. Release AudioRecord immediately
2. Emit MICROPHONE_UNAVAILABLE error code
3. Transition to recovering sub-state
4. Update persistent notification: "Microphone unavailable — retrying..."
5. Surface blocked-state indicator in UI (non-blocking — user does not need to act)
6. Schedule recovery poll: attempt AudioRecord re-init every 30 seconds
    │
    ├── Re-init succeeds → transition to monitoring; clear blocked indicator
    └── Re-init fails after 10 consecutive attempts (5 minutes) → transition to full blocked state
        → surface CTA: "Close other audio apps and tap Retry"
```

### 5.3 Recovery Poll Implementation

- Use a coroutine `delay(30_000)` loop within the service scope (not `AlarmManager` — avoids Doze issues for a running foreground service)
- Maximum retry count: 10 (configurable via `MonitoringConfig`)
- On successful recovery: log `microphone_recovered` event with timestamp and duration of unavailability
- Poll must be cancelled immediately if the service enters clean stop

### 5.4 Privacy Constraint

During microphone unavailability, the service remains alive (foreground, notification visible) but **does not capture audio**. This is the correct privacy posture — the service is visible to the user but inactive.

---

## 6. Uptime SLA

### 6.1 Target (Best Effort, MVP)

| Device state | Uptime target | Notes |
|---|---|---|
| Screen on / device awake | **95%** | Foreground service should not be killed while screen is on under standard Android policy |
| Screen off / device idle | **80%** | Subject to OEM battery restrictions and Doze mode |

These are **best-effort targets**, not contractual SLAs. OEM battery policies (§4) represent the primary uncontrollable variable.

### 6.2 Uptime Definition

> **Uptime** = (time in `monitoring` state) / (time monitoring is enabled by user AND device is powered on)

Downtime includes:
- Time in `recovering` state (microphone polling)
- Time in `blocked` state
- Time between unexpected kill and `START_STICKY` restart

Downtime excludes:
- User-initiated clean stops
- Device off / reboot duration

### 6.3 Instrumentation Requirements

T5 **must** log the following events with UTC millisecond timestamps to `android.util.Log` (debug builds only, per `privacy-threat-model.md THREAT-02`):

| Event | Log tag | Payload |
|---|---|---|
| `service_start` | `MonitoringService` | start reason (user / boot / restart) |
| `service_stop` | `MonitoringService` | stop reason (user / kill / error) |
| `microphone_lost` | `MonitoringService` | error code |
| `microphone_recovered` | `MonitoringService` | duration_ms |
| `blocked_entered` | `MonitoringService` | error code |
| `blocked_exited` | `MonitoringService` | — |
| `boot_recovery_attempted` | `BootReceiver` | success: true/false |

**Retention:** Log events are Logcat-only (no persistent file written). `privacy-threat-model.md §1.1` mandates no persistent log file. In release builds, only WARN/ERROR level events are logged, with no event payload (no timestamps or counts).

### 6.4 Future Instrumentation Path

A local in-memory uptime accumulator (non-persisted) may be added in a future wave to surface "monitoring active for X hours today" in the UI. This does not require additional storage and avoids privacy concerns.

---

## 7. Acceptance Gates for T5

The following checklist defines the **T1→T5 contract**. T5 is considered complete only when all gates pass.

### 7.1 Lifecycle Gates

- [ ] `MonitoringForegroundService` returns `START_STICKY` from `onStartCommand`
- [ ] Service calls `startForeground()` within 5 seconds of `onStartCommand` on API 29+
- [ ] Service declares `android:foregroundServiceType="microphone"` in `AndroidManifest.xml` (API 29+)
- [ ] `AudioRecord.release()` is called in **all** stop and destroy paths (verified by instrumented test)
- [ ] `monitoring_was_active` `SharedPreferences` key is written `true` on service start and `false` on clean stop
- [ ] `BootReceiver` registered with `exported="false"` and `RECEIVE_BOOT_COMPLETED` permission

### 7.2 Blocked State Gates

- [ ] All four error codes (`PERMISSION_DENIED_AUDIO`, `FOREGROUND_SERVICE_START_FAILED`, `MICROPHONE_UNAVAILABLE`, `AUTO_RESUME_BLOCKED`) are emitted to the UI state layer
- [ ] Blocked state screen shown for all four triggers; no silent failure path exists
- [ ] Blocked reason persisted across process death and re-surfaced on app re-open

### 7.3 Precondition Check Gates

- [ ] `RECORD_AUDIO` permission checked before `AudioRecord` init; failure emits `PERMISSION_DENIED_AUDIO`
- [ ] `POST_NOTIFICATIONS` permission checked on API 33+ before service start; failure emits `FOREGROUND_SERVICE_START_FAILED`
- [ ] `AudioRecord` init failure emits `MICROPHONE_UNAVAILABLE` and begins 30 s recovery loop

### 7.4 Microphone Recovery Gates

- [ ] On `AudioRecord` error during monitoring: service releases mic, emits `MICROPHONE_UNAVAILABLE`, begins 30 s retry loop
- [ ] On successful recovery: monitoring resumes without user action; log event emitted
- [ ] After 10 consecutive failed retries: transitions to full `blocked` state with user-facing CTA

### 7.5 Reboot Recovery Gates

- [ ] `BootReceiver.onReceive()` reads `monitoring_was_active`; starts service if `true`
- [ ] If boot recovery fails: emits `AUTO_RESUME_BLOCKED`; surfaces persistent notification
- [ ] Clean stop sets `monitoring_was_active = false`; reboot after clean stop does **not** auto-start

### 7.6 OEM Battery Gates

- [ ] `PowerManager.isIgnoringBatteryOptimizations()` checked on app foreground; warning shown if `false` and monitoring enabled
- [ ] OEM-specific guidance shown in settings for Samsung, Xiaomi, and Huawei devices (detected via `Build.MANUFACTURER`)
- [ ] `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` intent triggered on first run with explanation dialog

### 7.7 Privacy Compliance Gates (from `privacy-threat-model.md`)

- [ ] No audio data written to disk in any service path (grep check: zero `FileOutputStream` / `MediaStore` in `monitoring/`)
- [ ] Service and `BootReceiver` both `exported="false"` in manifest
- [ ] Log events contain no event timestamps or health data payloads in release builds
- [ ] Notification dismissed within 2 s of `stopMonitoring()` (instrumented test)

---

## 8. State Machine Reference

Reproduced from `docs/PRD.yaml` for T5 implementor convenience:

```
stopped ──(user_taps_start)──► starting
starting ──(preconditions OK)──► monitoring
starting ──(precondition fail)──► blocked
monitoring ──(service_killed)──► recovering
recovering ──(restart OK)──► monitoring
recovering ──(restart blocked)──► blocked
blocked ──(user_resolves + retry)──► starting
monitoring ──(user_taps_stop)──► stopped
```

**`recovering`** is a sub-state of `blocked` for microphone conflict handling — the service remains alive and polls for mic availability, but no audio is captured.

---

*End of reliability-policy.md*
