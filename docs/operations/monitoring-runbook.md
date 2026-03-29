# Monitoring Service Runbook — Cough Counter

**Version:** 0.1.0  
**Audience:** Developers, QA, support engineers  
**Related docs:** `docs/security/privacy-threat-model.md`, `docs/data/event-daily-contract.md`

---

## 1. Overview

`MonitoringForegroundService` is the heart of the Cough Counter app. It runs as an Android
**foreground service** to continuously capture microphone audio and route it through the DSP
detection pipeline (`AudioCaptureEngine → DetectionCoordinator → CoughRepository`).

**Why it must stay running:**

- Cough detection is real-time: a stopped service means events are missed permanently (no
  retrospective analysis of raw audio is possible — raw PCM is never persisted).
- Users may want uninterrupted 24-hour monitoring sessions.
- Android's process-death model means a background-only service would be killed aggressively
  by the OS and OEM battery optimisers.

The foreground service:
1. Holds a **persistent notification** (required by Android) so the user always knows monitoring is active.
2. Uses `START_STICKY` so the OS recreates it after an unexpected kill.
3. Persists its last-known state in `SharedPreferences` so `BootReceiver` can recover across reboots.

---

## 2. Starting and Stopping Monitoring

### 2.1 Normal Start

The user taps **Start Monitoring** on the Dashboard screen. This triggers:

```
DashboardViewModel
  └─► MonitoringController.startMonitoring()
        └─► context.startForegroundService(Intent(ACTION_START))
              └─► MonitoringForegroundService.onStartCommand()
                    ├─ Check RECORD_AUDIO permission
                    ├─ Call startForeground() → post persistent notification
                    ├─ Initialize AudioCaptureEngine + DetectionCoordinator
                    └─ State → ACTIVE; persist PREF_MONITORING_WAS_ACTIVE = true
```

**Expected UI:** Dashboard shows "Monitoring Active" badge; persistent notification appears in
the status bar.

### 2.2 Normal Stop

The user taps **Stop Monitoring** on the Dashboard screen or dismisses via the notification
action button. This triggers:

```
MonitoringController.stopMonitoring()
  └─► context.startService(Intent(ACTION_STOP))
        └─► MonitoringForegroundService.onStartCommand()
              ├─ stopMonitoring() → AudioRecord.release()
              ├─ stopForeground(STOP_FOREGROUND_REMOVE) → dismiss notification
              ├─ State → STOPPED
              └─ Persist PREF_MONITORING_WAS_ACTIVE = false
```

**Expected UI:** Dashboard shows "Monitoring Stopped"; notification dismissed.

### 2.3 Service Restart After OS Kill (`START_STICKY`)

Android may kill the service process under memory pressure. `START_STICKY` causes the OS to
recreate the service with a `null` intent, at which point the service re-evaluates all
preconditions from scratch (permission, mic availability, OEM policy).

---

## 3. Error Codes Reference

The following error codes map to `BlockedReason` enum values and are shown in the persistent
blocked-state notification and in the Dashboard UI.

---

### ERR-01 — `PERMISSION_DENIED_AUDIO`

| Attribute | Detail |
|---|---|
| **Error code** | `PERMISSION_DENIED_AUDIO` |
| **Cause** | The `RECORD_AUDIO` runtime permission was never granted, or was revoked by the user after granting. |
| **What the user sees** | A persistent notification: "Microphone permission required. Tap to grant." Dashboard shows a red "Permission Required" banner with a "Grant Permission" CTA button. |
| **Recovery steps** | 1. Tap the CTA button; the app deep-links to the system permission settings page for Cough Counter. 2. Toggle **Microphone → Allow**. 3. Return to the app. The service automatically detects the restored permission and transitions to `ACTIVE`. |
| **Developer note** | The service listens for the `RecoveryAction.deepLink` deep-link to `android.settings.APPLICATION_DETAILS_SETTINGS`. If the user denies the permission twice on Android 11+, the OS "never ask again" flag may be set; the deep-link still works (settings page, not the runtime dialog). |

---

### ERR-02 — `FOREGROUND_SERVICE_START_FAILED`

| Attribute | Detail |
|---|---|
| **Error code** | `FOREGROUND_SERVICE_START_FAILED` |
| **Cause** | Any of: (a) `POST_NOTIFICATIONS` permission denied on API 33+ (notification permission required for `startForeground`), (b) `ForegroundServiceStartNotAllowedException` thrown (app in background when start attempted), (c) OEM battery optimiser blocked the service from entering the foreground. |
| **What the user sees** | Dashboard shows "Cannot start monitoring service. Check notification permissions." Notification channel is blocked or absent. |
| **Recovery steps** | 1. Open **Settings → Apps → Cough Counter → Notifications** and ensure "Monitoring" channel is enabled. 2. On API 33+, grant **Notifications** permission via the app's permission dialog. 3. Return to the app and tap **Start Monitoring**. 4. If the issue persists, see §5 (OEM Battery Optimization). |
| **Developer note** | `ForegroundServiceStartNotAllowedException` can occur if code calls `startForegroundService()` from a background context (e.g., in a `BroadcastReceiver` that is not `BOOT_COMPLETED`). All start paths must be initiated from the foreground. |

---

### ERR-03 — `MICROPHONE_UNAVAILABLE`

| Attribute | Detail |
|---|---|
| **Error code** | `MICROPHONE_UNAVAILABLE` |
| **Cause** | `AudioRecord` failed to initialise (returns `STATE_UNINITIALIZED`). Typically because another app (camera, voice memo, call) holds exclusive microphone access, or a hardware error occurred. |
| **What the user sees** | Dashboard shows "Microphone in use by another app. Will retry automatically." Persistent notification updated to reflect blocked status. |
| **Recovery steps (automatic)** | The service starts a **30-second polling loop** (up to 10 retries) that repeatedly attempts to re-initialise `AudioRecord`. When the other app releases the mic, the service transitions back to `ACTIVE` automatically. |
| **Recovery steps (manual)** | 1. Close any app that may be using the microphone (Phone call app, camera, voice recorder). 2. The auto-retry loop will recover within the next 30-second window. 3. If recovery does not occur after ~5 minutes, stop and restart monitoring manually. |
| **Developer note** | Auto-retry constants: `MIC_RETRY_INTERVAL_MS = 30_000`, `MIC_MAX_RETRIES = 10`. After 10 failed retries, the service transitions to `STOPPED` and clears the retry loop. The `RecoveryEventEmitter` emits `MICROPHONE_CONFLICT_RESOLVED` when recovery succeeds. |

---

### ERR-04 — `STORAGE_WRITE_FAILED`

| Attribute | Detail |
|---|---|
| **Error code** | `STORAGE_WRITE_FAILED` |
| **Cause** | A Room database transaction failed to commit. Causes include: storage full, database corruption, or a negative recount result (data integrity guard from `event-daily-contract.md §4`). |
| **What the user sees** | A transient snackbar or error toast: "Could not save event. Storage may be full." Monitoring continues running — only the failed event is lost; no app crash. |
| **Recovery steps** | 1. Check available device storage (Settings → Storage). Free at least 50 MB if storage is critically low. 2. Restart the app to reinitialise the Room database connection. 3. If database corruption is suspected, clear app data (**Settings → Apps → Cough Counter → Clear Data**) — this erases all cough history. |
| **Developer note** | The repository rolls back the entire `@Transaction` on failure (see `event-daily-contract.md §4`). No partial aggregate drift is committed. The error is logged at `Log.e` level but never surfaces health data in logs in release builds. |

---

### ERR-05 — `AUTO_RESUME_BLOCKED`

| Attribute | Detail |
|---|---|
| **Error code** | `AUTO_RESUME_BLOCKED` |
| **Cause** | The device rebooted, `BOOT_COMPLETED` was received, `PREF_MONITORING_WAS_ACTIVE = true` was set, but `startForegroundService()` threw an exception due to OEM battery optimiser restrictions. |
| **What the user sees** | A persistent notification: "Monitoring could not resume after reboot. Tap to restart." Dashboard shows "Auto-resume blocked." |
| **Recovery steps** | 1. Tap the notification or the CTA button on the Dashboard. 2. The app deep-links to the OEM battery optimisation settings (see §5 for OEM-specific instructions). 3. Exempt Cough Counter from battery optimisation. 4. Reboot the device again to confirm auto-resume works. |
| **Developer note** | `BootReceiver` catches the exception from `startForegroundService()` and fires `ACTION_AUTO_RESUME_BLOCKED`. The service starts in `Blocked(AUTO_RESUME_BLOCKED)` state so the notification is shown even though audio capture is not running. This avoids silent failures. |

---

## 4. OEM Battery Optimization Guidance

Android OEMs apply aggressive battery optimisation that can kill or prevent foreground services
from restarting. This is the most common cause of monitoring gaps in the field.

### 4.1 Known Problematic OEMs

| OEM / UI | Restriction Mechanism | Symptoms |
|---|---|---|
| **Samsung (One UI)** | "Sleeping apps" / "Deep sleeping apps"; "Optimize battery usage" | Service killed after screen off for ~10 min; no reboot auto-resume |
| **Xiaomi (MIUI)** | "Battery saver" auto-start restriction; MIUI "Autostart" toggle | Service killed within minutes; `FOREGROUND_SERVICE_START_FAILED` on reboot |
| **Huawei / Honor (EMUI)** | "Protected apps" / "App launch" → "Manage manually" | Service killed aggressively; no `BOOT_COMPLETED` delivered |
| **OnePlus / Oppo (OxygenOS / ColorOS)** | "Battery optimisation" + "Auto-launch" | Similar to Xiaomi; intermittent service death |

### 4.2 How to Request Battery Optimisation Exemption (in-app)

The app uses `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (requires
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission) to prompt the system dialog:

```
Settings → Battery → Battery Optimisation → All Apps → Cough Counter → Don't Optimize
```

**Verification:** After exemption, start monitoring, lock the screen for 30 minutes, unlock —
the notification must still be present and events must still be recorded.

### 4.3 Samsung-Specific Steps

1. **Settings → Battery → Background usage limits → Sleeping apps** — remove Cough Counter.
2. **Settings → Battery → Optimize battery usage** — set Cough Counter to "Don't optimize."
3. **Settings → Apps → Cough Counter → Battery → Unrestricted** (One UI 4+).

### 4.4 Xiaomi-Specific Steps

1. **Settings → Apps → Manage apps → Cough Counter → Autostart** — enable.
2. **Security app → Battery → No restrictions** for Cough Counter.
3. **Settings → Battery saver → No restrictions** for Cough Counter.

### 4.5 Huawei-Specific Steps

1. **Phone Manager → Protected Apps** — add Cough Counter.
2. **Settings → Battery → App launch → Cough Counter → Manage manually** — enable all three
   toggles (Auto-launch, Secondary launch, Run in background).

---

## 5. Reboot Recovery

### 5.1 Normal Reboot Recovery (Happy Path)

```
Device reboots
  └─► OS broadcasts BOOT_COMPLETED
        └─► BootReceiver.onReceive()
              ├─ Read PREF_MONITORING_WAS_ACTIVE
              ├─ If true → startForegroundService(ACTION_START)
              │     └─► MonitoringForegroundService resumes ACTIVE state
              └─ If false → no-op (user had cleanly stopped monitoring)
```

**Expected behaviour:** If monitoring was active before reboot, it resumes automatically within
~15 seconds of the device completing boot. The user sees the persistent notification reappear.

### 5.2 OEM-Blocked Reboot Recovery

```
Device reboots (OEM-restricted device)
  └─► BootReceiver.onReceive()
        └─► startForegroundService() throws SecurityException / ForegroundServiceStartNotAllowedException
              └─► broadcastAutoResumeBlocked()
                    └─► MonitoringForegroundService starts in Blocked(AUTO_RESUME_BLOCKED) state
                          └─► Persistent notification: "Tap to restart monitoring"
```

The user must open the app and manually restart, or follow §4 to exempt the app from battery
optimisation and then reboot again.

### 5.3 Data Gap on Reboot

Any events that would have been detected during the boot interval are lost (raw PCM is never
buffered to disk). The gap is recorded implicitly as zero events for that time window. The
`PREF_LAST_RUNNING_TIME` preference stores the epoch ms of the last confirmed-running heartbeat,
which can be used to compute the approximate gap duration for diagnostic purposes.

---

## 6. Monitoring State Machine

```
                         ┌──────────────────────────────────┐
                         │                                  │
               ┌─────────▼──────────┐                      │
               │                    │  RECORD_AUDIO revoked │
  startMonitoring()                 │  or mic unavailable   │
  ──────────────►     ACTIVE        ├───────────────────────►  BLOCKED
               │                    │  (Blocked.reason =    │
               └─────────┬──────────┘   PERMISSION_DENIED   │
                         │              MICROPHONE_UNAVAIL   │
                         │              AUTO_RESUME_BLOCKED  │
               stopMonitoring()         FGSERVICE_FAILED)   │
                         │                                  │
                         ▼              recoveryAction       │
               ┌──────────────────┐   (user grants perm,   │
               │                  │    mic released,        │
               │     STOPPED      │    OEM exempted) ◄──────┘
               │                  │
               └──────────────────┘
                         │
               startMonitoring() ──────────────────────────► ACTIVE
```

| Transition | Trigger | Pre-condition |
|---|---|---|
| STOPPED → ACTIVE | `startMonitoring()` | `RECORD_AUDIO` granted; `startForeground()` succeeds; mic available |
| ACTIVE → BLOCKED | Precondition lost | Any of: permission revoked, mic taken, FGS start exception |
| BLOCKED → ACTIVE | Recovery action taken | All preconditions satisfied again |
| ACTIVE → STOPPED | `stopMonitoring()` | User action or notification stop button |
| BLOCKED → STOPPED | `stopMonitoring()` | User action while blocked |

---

## 7. Latency SLA

The end-to-end pipeline latency from acoustic event to persisted daily count update must meet
the following targets (from `docs/data/event-daily-contract.md §5`):

| Probe | Column | Target |
|---|---|---|
| `detected_at` | `cough_events.detected_at_epoch_ms` | — (reference point) |
| `persisted_at` | `cough_events.updated_at_epoch_ms` | — |
| `daily_count_updated_at` | `daily_counts.updated_at_epoch_ms` | — |
| **End-to-end** | `daily_count_updated_at − detected_at` | **p95 ≤ 2 000 ms; all samples ≤ 2 500 ms** |

**Measurement:** Run the detection validation harness (`test/samples/`) in latency-probe mode
against a device under test. The harness emits a latency report to `docs/qa/sample-validation-report.md`.

**Degradation causes:** UI thread contention, storage I/O saturation, or low-end device CPU
can push p95 above 2 000 ms. If SLA is exceeded in CI, investigate `DetectionCoordinator` and
`CoughRepositoryImpl` coroutine dispatchers first.

---

## 8. Troubleshooting Table

| Symptom | Likely Cause | Fix |
|---|---|---|
| Monitoring stops a few minutes after the screen turns off | OEM battery optimiser killed the service | Follow §4 (OEM battery exemption) for the specific device |
| Monitoring does not resume after reboot | `AUTO_RESUME_BLOCKED` due to OEM restriction | Exempt app from battery optimisation (§4); reboot again to verify |
| "Microphone in use" persists for > 5 minutes | Another app is holding exclusive mic access; or 10 auto-retries exhausted | Force-stop the conflicting app; then stop and restart monitoring |
| No events recorded despite monitoring showing ACTIVE | DSP thresholds misconfigured or mic hardware issue | Run detection validation harness; check `docs/detection/thresholds.yaml` |
| Daily count does not update after a cough event | `STORAGE_WRITE_FAILED` — storage full or DB corruption | Check device storage; restart app; clear data as last resort |
| "Grant Permission" CTA in notification does not open settings | Deep-link (`APPLICATION_DETAILS_SETTINGS`) blocked on some ROMs | Instruct user to navigate manually: Settings → Apps → Cough Counter → Permissions → Microphone |
| Persistent notification never appears | Notification channel disabled or `POST_NOTIFICATIONS` not granted (API 33+) | Settings → Apps → Cough Counter → Notifications → enable "Monitoring" channel |
| Latency p95 > 2 000 ms on a specific device | Low-end hardware, slow I/O | Profile `CoughRepositoryImpl.insertEvent()` on the device; check dispatcher usage |
