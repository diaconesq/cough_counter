# Android API Level Compatibility Matrix — Cough Counter

**Document ID:** api-level-matrix  
**Version:** 1.0.0  
**Status:** Approved — T1 deliverable  
**Plan ID:** plan-20260328-224400  
**Depends on:** `docs/architecture/reliability-policy.md`  
**Consumed by:** T5 (foreground service), T6/T7/T10 (detection pipeline), build configuration

---

## Target API Level Configuration

| Setting | Value | Notes |
|---|---|---|
| `compileSdk` | **34** | Access to all API 34 symbols at compile time |
| `targetSdk` | **34** | Opts in to API 34 runtime behaviour |
| `minSdk` | **26** | Android 8.0 Oreo — see `reliability-policy.md §1` for rationale |
| `buildToolsVersion` | Latest stable (≥ 34.0.0) | Always track `compileSdk` major version |

---

## Full API Feature Matrix

### Audio Capture

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| `AudioRecord` (mono, 16 kHz, PCM 16-bit) | **16** | **Required** | API 23: `AudioRecord.Builder` preferred over legacy constructor. API 29: `AudioRecord.Builder.setPrivacySensitive(true)` available (recommended). | Legacy `AudioRecord` constructor works on all supported API levels |
| `AudioRecord.Builder` | **23** | Optional | Cleaner construction, required channel/format enums exposed. | Legacy 4-arg constructor on API 23+ is deprecated but functional |
| `AudioRecord.setPrivacySensitive(true)` | **29** | Optional (recommended) | Marks audio capture as privacy-sensitive; system may show mic indicator. | Omit on API < 29; indicator not shown but capture still works |
| `AudioRecord.ERROR_DEAD_OBJECT` | **24** | Optional | Returned by `read()` when audio server restarts. | On API < 24, treat any negative return from `read()` as a fatal error |
| `AudioRecord` buffer underrun detection | **23** | Optional | `AudioRecord.READ_BLOCKING` / `READ_NON_BLOCKING` flags. | Polling loop on API < 23 |
| Microphone privacy indicator (green dot) | **31** | N/A | OS-managed; cannot be suppressed. App has no API to control this. | — |

### Foreground Service

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| `Service.startForeground(id, notification)` | **5** | **Required** | — | — |
| `FOREGROUND_SERVICE` permission | **9** | **Required** | Must be declared in manifest. | — |
| Mandatory foreground notification | **26** | **Required** | API 26+: services not calling `startForeground()` within 5 s are killed. | Not applicable — `minSdk = 26` |
| `FOREGROUND_SERVICE_MICROPHONE` type | **29** | **Required on API 29+** | API 29: `android:foregroundServiceType="microphone"` in manifest required for mic in background. Without it, `AudioRecord` in background throws `SecurityException` on API 29+. | API 26–28: no type declaration needed; mic access in background is unrestricted by this mechanism (OEM policies may still apply) |
| `startForeground(id, notification, type)` (3-arg) | **29** | **Required on API 29+** | Must pass `ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE` as third arg on API 29+. | API 26–28: use 2-arg `startForeground()` |
| `ForegroundServiceStartNotAllowedException` | **31** | N/A (caught) | Thrown when app is in background and calls `startForegroundService()` without exemption. Must be caught and mapped to `FOREGROUND_SERVICE_START_FAILED`. | On API < 31, check `ActivityManager.RunningAppProcessInfo` importance before calling |
| `ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE` | **29** | **Required** | Constant value = 128. | Hardcode fallback constant on API < 29 (unreachable with `minSdk = 26` and `if (Build.VERSION.SDK_INT >= 29)` guard) |

### Notifications

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| `NotificationManager.createNotificationChannel()` | **26** | **Required** | API 26+: channels mandatory; `NotificationCompat` handles compat. | Not applicable — `minSdk = 26` |
| `POST_NOTIFICATIONS` runtime permission | **33** | **Required on API 33+** | API ≤ 32: notifications granted implicitly; no dialog needed. API 33+: must request at runtime like `CAMERA`. | On API < 33, skip permission request; notification channel creation is sufficient |
| `NotificationCompat.Builder` | **4** (via Jetpack) | **Required** | Handles cross-API compat for actions, style, channels. | Use Jetpack `NotificationCompat` exclusively — never raw `Notification.Builder` |
| Notification importance `IMPORTANCE_LOW` | **26** | **Required** | Silent notification (no sound/vibration) while persistent. Appropriate for a continuous monitoring indicator. | Not applicable — `minSdk = 26` |
| Ongoing notification (`setOngoing(true)`) | **16** | **Required** | Prevents user from swiping away the monitoring notification. Required by OS policy for foreground services — user cannot dismiss anyway on API 26+ while service is running. | — |

### Permissions

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| `RECORD_AUDIO` | **1** | **Required** | API 23+: runtime permission; must be requested at runtime. On API < 23 (not supported): install-time grant. | Not applicable — `minSdk = 26` |
| `FOREGROUND_SERVICE` | **9** | **Required** | Normal permission (auto-granted on install). | — |
| `FOREGROUND_SERVICE_MICROPHONE` | **29** | **Required on API 29+** | Normal permission (auto-granted on install). Must be declared in manifest. | Not declared on API < 29 (use `<uses-permission android:maxSdkVersion="28">` pattern or `Build.VERSION.SDK_INT` guard in code) |
| `POST_NOTIFICATIONS` | **33** | **Required on API 33+** | Dangerous permission; runtime grant required. | Not required on API < 33 |
| `RECEIVE_BOOT_COMPLETED` | **1** | **Required** | Normal permission (auto-granted on install). | — |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | **23** | Optional (recommended) | Must be declared in manifest; triggers system dialog. Play Store review required if used. | On API < 23 (not supported): no battery optimisation API |

### Broadcast Receivers

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| `BOOT_COMPLETED` broadcast | **1** | **Required** | API 26+: background start restrictions. `startForegroundService()` must be called (not `startService()`). | Not applicable — `minSdk = 26`; always use `startForegroundService()` |
| `android:exported` required declaration | **31** | N/A | API 31+: all receivers with `<intent-filter>` must declare `android:exported`. Omitting causes install error. | Always declare `exported="false"` explicitly (also required by `privacy-threat-model.md §5`) |

### Power Management

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| `PowerManager.isIgnoringBatteryOptimizations()` | **23** | Optional (recommended) | Returns `true` if app is on the Doze whitelist. Use to show battery settings warning. | Not available on API < 23 (not supported); skip check |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` intent | **23** | Optional (recommended) | Triggers system dialog to whitelist app from Doze/battery optimisation. | Not available on API < 23 |
| Doze mode | **23** | N/A | Foreground services are exempt from Doze's CPU/network restrictions. `WakeLock` not needed for foreground service audio capture. | — |
| `ApplicationExitInfo` | **30** | Optional | Provides structured info on why process was killed (OOM, crash, etc.). Useful for diagnosing unexpected kills without persistent logging. | On API < 30, use `onTrimMemory()` / `onLowMemory()` heuristics only |

### Room / Data Persistence

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| Room `@Database`, `@Entity`, `@Dao` | **14** (via Jetpack) | **Required** | Room 2.4+ supports coroutine Flow natively. | Use Jetpack Room; always target latest stable |
| `context.getDatabasePath()` | **1** | **Required** | Returns path under app-private internal storage (`/data/data/<pkg>/databases/`). Mandatory per `privacy-threat-model.md THREAT-03`. | Never use `getExternalFilesDir()` |

### Compose / UI

| Feature | Min API | Required? | API Level Differences | Workaround / Fallback |
|---|---|---|---|---|
| Jetpack Compose | **21** (Compose 1.x) | **Required** | Compose 1.5+ targets API 21+ with `minSdk = 21`. Our `minSdk = 26` is well within support window. | — |
| Hilt dependency injection | **21** (via Jetpack) | **Required** | No API level restrictions beyond `minSdk`. | — |

---

## API Level Decision Tree for T5

```
Build.VERSION.SDK_INT >= 33
    → Request POST_NOTIFICATIONS at runtime before startForegroundService()

Build.VERSION.SDK_INT >= 31
    → Catch ForegroundServiceStartNotAllowedException from startForegroundService()

Build.VERSION.SDK_INT >= 29
    → Use 3-arg startForeground(id, notification, FOREGROUND_SERVICE_TYPE_MICROPHONE)
    → AudioRecord.Builder.setPrivacySensitive(true)
    → Declare FOREGROUND_SERVICE_MICROPHONE permission in manifest

Build.VERSION.SDK_INT >= 26 (always true given minSdk = 26)
    → Use startForegroundService() (not startService())
    → Create NotificationChannel before building notification
    → Return START_STICKY from onStartCommand
```

---

## Manifest Permission Summary

```xml
<!-- Required on all supported API levels -->
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />

<!-- Required on API 29+ (normal permission — auto-granted) -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />

<!-- Required on API 33+ (dangerous — runtime grant required) -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<!-- Recommended — triggers battery optimisation whitelist dialog -->
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

<!-- BANNED — do not add under any circumstances -->
<!-- <uses-permission android:name="android.permission.INTERNET" /> -->
```

---

## API Level Coverage Gap Analysis

| API Level Range | % Active Devices (approx, 2024) | App Support | Known Gaps |
|---|---|---|---|
| API 16–25 | < 3% | **Not supported** (`minSdk = 26`) | — |
| API 26–28 | ~3% | **Best-effort** | No `FOREGROUND_SERVICE_MICROPHONE` type; OEM mic access not guaranteed |
| API 29–32 | ~25% | **Full** | No `POST_NOTIFICATIONS` grant required; notification appears silently |
| API 33–34 | ~70% | **Full** | All features available; `POST_NOTIFICATIONS` runtime grant required |

> **Note:** Device share figures are approximate. Consult the Play Console's API level distribution for the actual install base at release time.

---

*End of api-level-matrix.md*
