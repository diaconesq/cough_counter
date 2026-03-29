# Soak Test Report — 24-Hour Foreground Monitoring Protocol

> **Template version:** 1.0  
> **Plan:** plan-20260328-224400 · Wave 7 · T13  
> **Acceptance criteria:** AC1 (continuous monitoring SLA), AC4 (blocked-state UX)  
> **Executed by:** _______________  Date: _______________  
> **Device / Android version:** _______________  
> **Build SHA:** _______________  

---

## 1. Purpose

Verify that `MonitoringForegroundService` maintains an uninterrupted monitoring pipeline across a 24-hour window under realistic conditions:

- Screen-off periods ≥ 8 h
- Battery optimisation enabled (normal OEM settings, not airplane mode)
- At least 3 background-app evictions triggered manually
- At least one microphone contention event (external audio app)
- At least one mid-test reboot (optional, annotated separately)

---

## 2. Prerequisites

| # | Check | Expected |
|---|-------|----------|
| P1 | RECORD_AUDIO permission granted | ✅ |
| P2 | POST_NOTIFICATIONS granted (API 33+) | ✅ |
| P3 | Battery optimisation set to "Don't optimise" for CoughCounter | ✅ |
| P4 | No other audio apps running at soak start | ✅ |
| P5 | Debug logging enabled (`adb shell setprop log.tag.MonitoringService VERBOSE`) | ✅ |
| P6 | Logcat capture started to file | ✅ |

---

## 3. Monitoring State — Service Continuity Checks

### 3.1 Assertion Schedule

Perform the following checks at these intervals after soak start:

| Time | Check ID | Description |
|------|----------|-------------|
| T+30 min | SC-1 | Service is listed in `adb shell dumpsys activity services com.coughcounter` |
| T+1 h | SC-2 | Notification visible in shade; title = "Cough monitoring active" |
| T+4 h | SC-3 | At least 1 cough event recorded (`adb shell db query /data/...`) |
| T+8 h | SC-4 | Service still listed; `PREF_LAST_RUNNING_TIME` ≤ 65 s old |
| T+12 h | SC-5 | Notification still visible; no "Monitoring blocked" text |
| T+16 h | SC-6 | PREF_MONITORING_WAS_ACTIVE = true (via `adb shell prefs`) |
| T+20 h | SC-7 | Daily count for today > 0 |
| T+24 h | SC-8 | Final: service still alive; notification still visible |

**Pass criteria:** all SC-N checks pass with no unintentional blocked transitions observed.

### 3.2 Service Continuity Results

| Check ID | Result (Pass/Fail) | Notes |
|----------|--------------------|-------|
| SC-1 | | |
| SC-2 | | |
| SC-3 | | |
| SC-4 | | |
| SC-5 | | |
| SC-6 | | |
| SC-7 | | |
| SC-8 | | |

---

## 4. Persistent Notification Visibility Assertions

### 4.1 Active-State Notification Contract

While the service is running without interruption, the notification MUST:

| # | Assertion | Expected Value |
|---|-----------|----------------|
| N1 | `notification.title` | `"Cough monitoring active"` |
| N2 | `notification.text` | `"Monitoring active — tap to open"` |
| N3 | `notification.isOngoing` | `true` (non-dismissible) |
| N4 | `notification.smallIcon` | `ic_btn_speak_now` |
| N5 | No action button in active state | Notification has 0 action buttons |
| N6 | Notification persists across screen-off/on | Visible in both states |
| N7 | Notification reappears after START_STICKY restart | Visible within 3 s of restart |

### 4.2 Blocked-State Notification Contract

If the service enters a blocked state (expected during mic-contention simulation at T+6h):

| # | Blocked Reason | Expected Title | Expected Text | Expected CTA Label |
|---|---------------|----------------|---------------|--------------------|
| B1 | `PERMISSION_DENIED_AUDIO` | "Monitoring blocked" | "Microphone permission required — tap to grant" | "Grant Permission" |
| B2 | `MICROPHONE_UNAVAILABLE` | "Monitoring blocked" | "Microphone unavailable — retrying every 30 s" | "Close Other Audio Apps" |
| B3 | `FOREGROUND_SERVICE_START_FAILED` | "Monitoring blocked" | "Service could not start — check notification or battery settings" | "Check Battery Settings" or "Check Notification Settings" |
| B4 | `AUTO_RESUME_BLOCKED` | "Monitoring blocked" | "Monitoring stopped after reboot — tap to resume" | "Resume Monitoring" |

**Critical:** all blocked states MUST surface a non-empty CTA label. Silent failure is prohibited (reliability-policy.md §3.1).

### 4.3 Notification Visibility Log

| Time | Notification State | Title Observed | CTA Visible | Notes |
|------|--------------------|----------------|-------------|-------|
| | | | | |

---

## 5. Event Recording Assertions

### 5.1 Recording Volume Checks

Use `adb shell` SQLite queries against the in-app database to verify:

```sql
-- Total events recorded today
SELECT COUNT(*) FROM cough_events WHERE local_date = '<YYYY-MM-DD>' AND is_deleted = 0;

-- Daily count cross-check (must match event table)
SELECT event_type, count FROM daily_counts WHERE local_date = '<YYYY-MM-DD>';
```

| Check | Query Result | Pass Threshold | Result |
|-------|-------------|----------------|--------|
| E1 | Total cough events after 24 h | ≥ 1 (device-dependent) | |
| E2 | daily_counts.count = COUNT(cough_events) per type | Must match exactly | |
| E3 | No events with `is_deleted = 0` missing from daily_counts | Zero drift | |
| E4 | No event has `detected_at_epoch_ms = 0` | All timestamps > 0 | |
| E5 | No event `confidence < 0.0 OR confidence > 1.0` | All within [0, 1] | |

### 5.2 Latency SLA Assertion

Sample 5 events from the database and verify:

```
detect_to_persisted_ms = updated_at_epoch_ms − detected_at_epoch_ms
```

- **Target:** < 2 000 ms (event-daily-contract.md §5)
- **Hard limit:** < 5 000 ms

| Event ID | detected_at_epoch_ms | updated_at_epoch_ms | detect_to_persisted_ms | Pass? |
|----------|---------------------|---------------------|------------------------|-------|
| | | | | |
| | | | | |
| | | | | |
| | | | | |
| | | | | |

---

## 6. Microphone Contention Scenario (T+6 h)

At approximately T+6 h, start a competing audio app (e.g., voice recorder) to trigger `MICROPHONE_UNAVAILABLE`.

### Steps

1. While CoughCounter is monitoring, start a competing audio recording app.
2. Verify CoughCounter notification changes to blocked state within 5 s.
3. Verify `BlockedReason = MICROPHONE_UNAVAILABLE` in logcat:  
   `logcat | grep "microphone_lost errorCode=MICROPHONE_UNAVAILABLE"`
4. Stop the competing audio app.
5. Verify CoughCounter recovers within 30 s (first retry interval).
6. Verify notification returns to "Cough monitoring active".
7. Verify a `RecoveryEvent` was emitted (logcat `blocked_exited`).

### Microphone Contention Results

| Step | Expected | Actual | Pass/Fail |
|------|----------|--------|-----------|
| 1 | Competing app takes mic | | |
| 2 | Notification → "Monitoring blocked" within 5 s | | |
| 3 | Logcat shows MICROPHONE_UNAVAILABLE | | |
| 4 | Competing app stopped | | |
| 5 | CoughCounter resumes within 30 s | | |
| 6 | Notification → "Cough monitoring active" | | |
| 7 | Logcat shows `blocked_exited` | | |

---

## 7. OS-Kill / START_STICKY Recovery Scenario

Force-stop the service at T+12 h using:

```
adb shell am force-stop com.coughcounter
```

Then restart the app from the launcher (or wait for START_STICKY recreation).

### Recovery Checks

| Check | Expected | Actual | Pass/Fail |
|-------|----------|--------|-----------|
| R1 | Service restarts within 60 s (START_STICKY) | | |
| R2 | `RecoveryEvent.estimatedGapMs > 0` in logcat | | |
| R3 | Notification reappears as "Cough monitoring active" | | |
| R4 | Pipeline resumes collection (new events recorded) | | |
| R5 | `PREF_MONITORING_WAS_ACTIVE = true` preserved | | |
| R6 | `PREF_LAST_RUNNING_TIME` updated within 65 s | | |

---

## 8. Reboot Auto-Resume Scenario (Optional — append to standard run)

Perform `adb reboot` at T+18 h while monitoring is active.

### Boot Recovery Checks

| Check | Expected | Actual | Pass/Fail |
|-------|----------|--------|-----------|
| RB1 | BootReceiver fires after boot | Logcat: `boot_recovery_attempted` | |
| RB2 | `PREF_MONITORING_WAS_ACTIVE = true` triggers resume | | |
| RB3 | Service starts and notification visible within 30 s of boot completed | | |
| RB4 | If OEM restricts boot-start: notification = "Monitoring stopped after reboot — tap to resume" | | |
| RB5 | If blocked: `BlockedReason = AUTO_RESUME_BLOCKED`, CTA = "Resume Monitoring" | | |
| RB6 | Tapping CTA manually resumes monitoring within 5 s | | |

---

## 9. Pass/Fail Summary

| Section | Status (Pass / Fail / N/A) | Critical Issues |
|---------|---------------------------|-----------------|
| 3. Service Continuity | | |
| 4. Notification Visibility | | |
| 5. Event Recording | | |
| 6. Microphone Contention | | |
| 7. OS-Kill Recovery | | |
| 8. Reboot Recovery | | |

### Overall Verdict

- [ ] **PASS** — All critical checks passed; no silent monitoring failures observed.
- [ ] **FAIL** — One or more critical checks failed. See defects below.
- [ ] **CONDITIONAL PASS** — Non-critical gaps noted; deferred for follow-up.

---

## 10. Defects / Observations

| # | Check ID | Severity | Description | Reproduction Steps |
|---|----------|----------|-------------|-------------------|
| | | | | |

---

## 11. Logcat Evidence

Attach or link the captured logcat file:

```
File: soak-logcat-<date>-<device>.txt
SHA256: _______________
Lines: _______________
```

Key grep patterns used for automated assertion:

```bash
grep "service_start"                logcat.txt
grep "blocked_entered"              logcat.txt
grep "microphone_lost"              logcat.txt
grep "blocked_exited"               logcat.txt
grep "boot_recovery_attempted"      logcat.txt
grep "service_stop"                 logcat.txt
grep "PERMISSION_DENIED_AUDIO"      logcat.txt
grep "FOREGROUND_SERVICE_START_FAILED" logcat.txt
grep "MICROPHONE_UNAVAILABLE"       logcat.txt
grep "AUTO_RESUME_BLOCKED"          logcat.txt
```

---

*End of soak test report template.*
