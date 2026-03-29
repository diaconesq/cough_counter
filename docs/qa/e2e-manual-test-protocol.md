# Manual E2E Test Protocol — Cough Counter
<!-- docs/qa/e2e-manual-test-protocol.md -->

> **Protocol version:** 1.0  
> **Plan:** plan-20260329-e2e · Task E2E-T7  
> **Acceptance criteria covered:** AC1 (continuous monitoring), AC2 (detection accuracy), AC3 (history & correction), AC4 (blocked-state UX), AC5 (reboot recovery)  
> **Target device:** Pixel 8 Pro  
> **Minimum Android version:** API 33 (Android 13)  
> **Related automated suite:** 43 instrumented tests (`./gradlew connectedAndroidTest`)  
> **Related docs:** `docs/qa/soak-test-report-template.md` · `docs/release/checklist.md` · `docs/operations/monitoring-runbook.md`

---

## Overview

This protocol covers on-device verification of behaviours that automated tests cannot reach: live audio
detection, real system notifications, device reboot, and sustained background operation under Doze.
Run sections M1–M7 **in order** on a freshly provisioned Pixel 8 Pro. Complete the automated
instrumented test suite first; this protocol is the final human sign-off gate before submitting to the
release checklist (`docs/release/checklist.md §4`).

**Test execution time:** approximately 75 minutes (excluding M7 soak).

---

## Prerequisites

Complete every prerequisite before beginning M1. Record the build under test so results are traceable.

| # | Prerequisite | Expected |
|---|--------------|----------|
| PRE-1 | ADB USB debugging enabled on device | `adb devices` lists device |
| PRE-2 | Device battery ≥ 80 % | Check Settings → Battery |
| PRE-3 | No other audio-recording apps installed or running | Settings → Apps — confirm |
| PRE-4 | Debug build installed _or_ ready to install | `adb shell pm list packages` includes `com.coughcounter` — **OR** app uninstalled for M1 fresh-install |
| PRE-5 | `adb logcat` capture started to a local file | `adb logcat -s MonitoringService:D > logcat-$(date +%Y%m%d).txt &` |
| PRE-6 | Screen timeout set to 5 minutes (prevents mid-test lock) | Settings → Display → Screen timeout |

**Build under test**

| Field | Value |
|-------|-------|
| Build SHA | _______________ |
| Executed by | _______________ |
| Date | _______________ |
| Device / Android version | Pixel 8 Pro / _______________ |

---

## Results Summary

Fill in each row **after** completing the corresponding section. Attach the logcat file as evidence.

| Section | Title | Result | Tester | Notes |
|---------|-------|--------|--------|-------|
| M1 | First Launch + Permission Flow | ☐ PASS ☐ FAIL | | |
| M2 | Actual Cough Detection | ☐ PASS ☐ FAIL | | |
| M3 | History + Event Correction | ☐ PASS ☐ FAIL | | |
| M4 | Permission Denial + Recovery | ☐ PASS ☐ FAIL | | |
| M5 | Reboot Recovery | ☐ PASS ☐ FAIL | | |
| M6 | Battery Optimisation Exemption | ☐ PASS ☐ FAIL | | |
| M7 | 10-Minute Monitoring Soak | ☐ PASS ☐ FAIL | | |

**Overall verdict**

- [ ] **PASS** — All sections M1–M7 passed; monitoring is release-eligible.
- [ ] **FAIL** — One or more sections failed. Record defects in [§ Defect Log](#defect-log) and hold release.

---

## M1 — First Launch + Permission Flow

**Acceptance criteria:** AC1, AC4  
**Estimated time:** 5 minutes

### Setup

Ensure `com.coughcounter` is **not** installed before starting.

```
adb uninstall com.coughcounter
./gradlew installDebug
```

### Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M1-1 | Open **Cough Counter** from the launcher for the first time | Microphone permission dialog appears immediately | |
| M1-2 | Tap **Allow** on the permission dialog | Dialog dismisses; status chip reads **"Monitoring active"**; a persistent notification titled **"Cough monitoring active"** appears in the notification shade | |
| M1-3 | Pull down the notification shade | Notification body reads **"Monitoring active — tap to open"**; notification cannot be dismissed (ongoing) | |
| M1-4 | Navigate to **Settings → Apps → Cough Counter → Force stop** | App process is killed | |
| M1-5 | Return to the launcher; tap **Cough Counter** | App opens without crash; status chip reads **"Monitoring active"** within 3 seconds; persistent notification still present | |

### Pass Criteria

App starts without crash, system permission dialog is shown on first launch, monitoring resumes
automatically after Force Stop with no user intervention required.

### Result

- [ ] PASS — All five steps verified
- [ ] FAIL — Failed at step: ___  Details: _______________

---

## M2 — Actual Cough Detection

**Acceptance criteria:** AC2  
**Estimated time:** 10 minutes

### Setup

Monitoring must be **Active** (status chip = "Monitoring active") before beginning. Perform this test in a
quiet room with ambient noise below conversational level.

> **Note on detection architecture:** The DSP pipeline uses a dual-profile heuristic — one profile for
> `COUGH` events and a separate profile for `THROAT_CLEAR` events. Both are tracked independently.
> See `docs/detection/dsp-spec.md` for thresholds. The EMA noise floor is suspended during active events
> (`suspend_during_event = true`, §9.2).

### Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M2-1 | Note the current **Coughs** counter on the dashboard | Starting value recorded: ___ | |
| M2-2 | Cough clearly **3 times**, approximately 1 second apart | **Coughs** counter increments to _starting value_ + 3 within 3 seconds of the last cough | |
| M2-3 | Note the current **Throat Clears** counter | Starting value recorded: ___ | |
| M2-4 | Clear your throat **2 times** (deliberate throat-clearing sound, not coughing) | **Throat Clears** counter increments to _starting value_ + 2 | |
| M2-5 | Remain silent for **30 seconds** | Neither counter changes; no phantom events | |
| M2-6 | Verify the combined total on the dashboard | Coughs = _starting_ + 3; Throat Clears = _starting_ + 2; totals are consistent | |

### Pass Criteria

`COUGH` and `THROAT_CLEAR` events are detected and counted separately. No false positives occur during
30 seconds of silence.

### Result

- [ ] PASS — All six steps verified; counts correct
- [ ] FAIL — Failed at step: ___  Details: _______________

---

## M3 — History + Event Correction

**Acceptance criteria:** AC3  
**Estimated time:** 10 minutes

### Setup

At least one `COUGH` or `THROAT_CLEAR` event must be recorded (complete M2 first).

### Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M3-1 | Tap **View History** from the dashboard | History screen opens; the event timeline lists all detected events with their timestamps; event types are labelled (COUGH / THROAT_CLEAR) | |
| M3-2 | Tap any event in the list | `CorrectionBottomSheet` opens, showing the current timestamp and a time picker | |
| M3-3 | Change the time on the time picker to a different value; tap **Save** | Bottom sheet dismisses; the event's timestamp in the history list updates to the new value | |
| M3-4 | Swipe right on any event in the history list | Event row disappears from the list; the corresponding daily count on the dashboard decrements by 1 | |
| M3-5 | Within **5 seconds**, tap **Undo** in the snackbar that appears | The deleted event reappears in the history list; the daily count returns to its pre-delete value | |

### Pass Criteria

Events are editable via `CorrectionBottomSheet`. Swipe-to-delete works and the Undo snackbar correctly
restores both the event and the daily count. Daily counts remain consistent with the event table at all
times.

### Result

- [ ] PASS — All five steps verified; count consistency confirmed
- [ ] FAIL — Failed at step: ___  Details: _______________

---

## M4 — Permission Denial + Recovery

**Acceptance criteria:** AC4  
**Estimated time:** 5 minutes

### Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M4-1 | Navigate to **Settings → Apps → Cough Counter → Permissions → Microphone → Deny** | Permission is revoked | |
| M4-2 | Return to the Cough Counter app (via Recent Apps or launcher) | Status chip reads **"Monitoring blocked — tap to fix"**; a **"Grant Permission"** CTA button is visible on the dashboard | |
| M4-3 | Verify the notification shade | Notification title reads **"Monitoring blocked"**; body reads **"Microphone permission required — tap to grant"** | |
| M4-4 | Tap **"Grant Permission"** (in the app or notification) | Android opens the **App Permissions** page for Cough Counter in system Settings | |
| M4-5 | Grant **Microphone** permission; return to the app | Monitoring resumes automatically; status chip reads **"Monitoring active"**; notification returns to **"Cough monitoring active"** | |

### Pass Criteria

The blocked state is displayed clearly (chip + notification), the "Grant Permission" CTA navigates to the
correct system settings page, and monitoring restarts automatically after the permission is re-granted
without requiring an app restart.

### Result

- [ ] PASS — All five steps verified
- [ ] FAIL — Failed at step: ___  Details: _______________

---

## M5 — Reboot Recovery

**Acceptance criteria:** AC5  
**Estimated time:** 10 minutes (includes boot time)

### Setup

Monitoring must be **Active** before initiating the reboot.

### Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M5-1 | Confirm status chip reads **"Monitoring active"** | Chip shows "Monitoring active" | |
| M5-2 | Hold the power button → tap **Restart** | Device reboots | |
| M5-3 | Unlock the device; wait **10 seconds** after the home screen appears | — | |
| M5-4 | Pull down the notification shade | Persistent notification titled **"Cough monitoring active"** is visible; body reads **"Monitoring active — tap to open"** | |
| M5-5 | Open Cough Counter from the launcher | Status chip reads **"Monitoring active"**; app opens without crash; previously recorded event counts are preserved | |

> **If the device OEM blocks boot-start (uncommon on stock Pixel):** The notification may instead show
> "Monitoring blocked" with CTA "Resume Monitoring" (`AUTO_RESUME_BLOCKED`). Tap the CTA and confirm
> monitoring resumes — this is an acceptable conditional pass.

### Pass Criteria

Monitoring auto-resumes after a full device reboot without any user interaction beyond unlocking the
screen. Previously recorded events are preserved.

### Result

- [ ] PASS — Auto-resumed after reboot (no user action required)
- [ ] CONDITIONAL PASS — `AUTO_RESUME_BLOCKED` shown; manual CTA tap required; monitoring resumed after tap
- [ ] FAIL — Monitoring did not resume; chip shows stopped/blocked state unexpectedly

---

## M6 — Battery Optimisation Exemption (Pixel 8 Pro)

**Acceptance criteria:** AC1  
**Estimated time:** 40 minutes (35 minutes passive wait)

### Setup

Configure battery optimisation before starting the 30-minute wait. This step is required to pass AC1
(continuous monitoring SLA) on Pixel 8 Pro under Doze.

### Battery Configuration Steps

**Method A (recommended):**
1. Navigate to **Settings → Apps → Cough Counter → Battery**
2. Select **Unrestricted**

**Method B (alternative):**
1. Navigate to **Settings → Battery → Battery Saver → Background usage limits**
2. Confirm Cough Counter is **not** listed as restricted

### Test Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M6-1 | Complete battery configuration using Method A or B above | Setting confirmed | |
| M6-2 | Confirm monitoring is **Active** | Status chip reads "Monitoring active" | |
| M6-3 | Lock the screen by pressing the power button | Screen off | |
| M6-4 | Wait **30 minutes** without touching the device | Device enters Doze | |
| M6-5 | Unlock the device | — | |
| M6-6 | Check the notification shade immediately after unlock | Persistent notification **"Cough monitoring active"** is still present | |
| M6-7 | Open Cough Counter | Status chip reads **"Monitoring active"**; no crash; event counts unchanged since lock | |

### Pass Criteria

`MonitoringForegroundService` survives 30+ minutes of screen-off/Doze without being killed by the OS.
Monitoring is still active on unlock with no user intervention.

### Result

- [ ] PASS — Notification present and monitoring active after 30-minute screen-off
- [ ] FAIL — Service killed during Doze; notification missing or monitoring stopped

---

## M7 — 10-Minute Monitoring Soak

**Acceptance criteria:** AC1, AC2  
**Estimated time:** 15 minutes

### Setup

Monitoring must be **Active**. You will cough once every 2 minutes while the screen is locked — set a
silent 2-minute repeating reminder on a second device or watch if needed.

### Steps

| Step | Action | Expected Result | ✓ / ✗ |
|------|--------|-----------------|-------|
| M7-1 | Confirm monitoring is Active; note current Coughs count (___ ) | Starting count recorded | |
| M7-2 | Lock the screen | Screen off | |
| M7-3 | At **T+2 min**: cough once clearly | — | |
| M7-4 | At **T+4 min**: cough once clearly | — | |
| M7-5 | At **T+6 min**: cough once clearly | — | |
| M7-6 | At **T+8 min**: cough once clearly | — | |
| M7-7 | At **T+10 min**: cough once clearly; immediately unlock the device | — | |
| M7-8 | Open Cough Counter and check the dashboard | **Coughs** = _starting count_ + 6 (all 6 coughs detected); no phantom events; no crash | |
| M7-9 | Run the logcat check command below | Zero `E/MonitoringService` lines in the 10-minute window | |

**Logcat check command** (run from the host machine):

```
adb logcat -s MonitoringService:D -d | grep -E "^.{18}E/MonitoringService"
```

Expected output: _(empty — no ERROR lines)_

> **Tolerance:** Missing 1 out of 6 coughs may occur if the cough was quieter than the detection
> threshold. If exactly 5 are counted with no ERROR lines and no phantom events, record as **near-pass**
> and note in the defect log. Re-run with a louder, deliberate cough to confirm.

### Pass Criteria

Service runs continuously for 10 minutes under screen-lock. All 6 coughs are counted (tolerance: ≥ 5).
No crash or error lines in logcat for `MonitoringService` during the test window.

### Result

- [ ] PASS — 6/6 coughs counted; zero ERROR log lines; no crash
- [ ] NEAR-PASS — 5/6 coughs counted (confidence threshold miss); zero ERROR log lines; no crash
- [ ] FAIL — ≤ 4 coughs counted, or ERROR lines present, or crash observed

---

## Defect Log

Record any failures or observations here. Reference the step ID (e.g., M2-4) in the Check ID column.

| # | Check ID | Severity | Description | Reproduction Steps |
|---|----------|----------|-------------|-------------------|
| | | | | |
| | | | | |
| | | | | |

**Severity guide:**  
`P0` — Crash / data loss · `P1` — Silent monitoring failure · `P2` — Incorrect count / UI wrong ·
`P3` — Visual / cosmetic

---

## Logcat Evidence

Attach the logcat file captured during the test run.

```
File: logcat-<YYYYMMDD>-<device>.txt
SHA256: _______________
Lines: _______________
```

Key patterns used for automated assertion against the logcat file:

```
grep "service_start"                   logcat.txt
grep "blocked_entered"                 logcat.txt
grep "blocked_exited"                  logcat.txt
grep "boot_recovery_attempted"         logcat.txt
grep "microphone_lost"                 logcat.txt
grep "service_stop"                    logcat.txt
grep "PERMISSION_DENIED_AUDIO"         logcat.txt
grep "FOREGROUND_SERVICE_START_FAILED" logcat.txt
grep "MICROPHONE_UNAVAILABLE"          logcat.txt
grep "AUTO_RESUME_BLOCKED"             logcat.txt
```

---

## Sign-off

All sections M1–M7 and the defect log must be completed before signing. This sign-off feeds
**§4 Testing Sign-off** in `docs/release/checklist.md`.

| Role | Name | Date | Verdict |
|------|------|------|---------|
| QA Lead | | | ☐ PASS ☐ FAIL |
| Release Engineer | | | ☐ PASS ☐ FAIL |

**Next steps after PASS:**

1. Run `./gradlew connectedAndroidTest` — confirm all 43 instrumented tests pass.
2. Execute the 24-hour soak test per `docs/qa/soak-test-report-template.md`.
3. Complete `docs/release/checklist.md` and obtain final sign-off.

---

*End of manual E2E test protocol.*
