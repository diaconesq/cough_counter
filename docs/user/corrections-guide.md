# Event Corrections Guide — Cough Counter

**Version:** 0.1.0  
**Audience:** End users, QA testers  
**Related docs:** `docs/data/event-daily-contract.md`

---

## 1. Why Corrections Exist

Cough Counter detects coughs and throat clears using on-device DSP heuristics — acoustic
analysis that runs entirely on your device without sending audio to the cloud. While the
algorithm is tuned for accuracy, no automated detector is perfect:

- **False positives** — a loud environmental sound (door slam, sneeze, background noise) may be
  logged as a cough.
- **False negatives** — a quiet or muffled cough may not be detected.
- **Wrong event type** — a throat clear may occasionally be classified as a cough.

The correction feature lets you clean up the event history so your daily counts accurately
reflect your actual experience. All corrections are permanent and immediately recalculate the
day's totals.

---

## 2. Viewing the Event Timeline

### 2.1 Daily Summary Screen

Open the app and navigate to the **History** tab. The daily summary screen shows:

- A scrollable list of days with recorded activity.
- For each day: a **Cough** count and a **Throat Clear** count displayed separately.
- A date header (e.g., "Today — 28 Mar 2026") and the two event-type counts below it.

Days with zero events of a given type show `0` rather than a blank — this confirms the day was
tracked, not skipped.

### 2.2 Event List for a Day

Tap any day row to expand the **event list** for that day. Each entry shows:

| Field | Description |
|---|---|
| **Time** | The time the event was detected (or manually corrected to) |
| **Type** | `Cough` or `Throat Clear` |
| **Source** | `Auto` (detected by DSP) or `Manual` (added by user) |
| **Note** | Optional free-text annotation (tap to edit) |

Scroll through the list to review all events for the day. Deleted events are permanently hidden
(soft-deleted internally; never shown in the UI).

---

## 3. Editing an Event Timestamp

Use this when an event was logged at the wrong time — for example, if the clock on a recording
skipped or you want to move an event to a different minute.

### 3.1 Step-by-Step

1. In the **History** tab, tap the day that contains the event you want to edit.
2. Find the event in the expanded event list.
3. **Long-press** the event row to reveal the action menu, or tap the **⋮ (more options)** icon
   on the right side of the row.
4. Select **Edit timestamp**.
5. A time picker appears pre-filled with the current event time.
6. Adjust the hours and minutes to the correct time.
7. Tap **Save**.

### 3.2 Expected Outcome

- If the corrected time falls **on the same calendar day**, the event remains in the same day's
  list at the new time position. The daily count for that day is unchanged.
- If the corrected time falls **on a different calendar day** (e.g., an event at 11:58 PM
  corrected to 12:02 AM), the event moves to the new day. **Both** the source day and the
  destination day recalculate their counts immediately.
- The original event record is never modified in place. Internally, the app soft-deletes the
  original and inserts a new event with the corrected timestamp (per INV-5 in
  `docs/data/event-daily-contract.md`).

> **Note:** You cannot set a future timestamp. The time picker constrains selection to the
> current date and time or earlier.

---

## 4. Deleting an Event

Use this to remove a false-positive detection — an event that was logged but does not represent
an actual cough or throat clear.

### 4.1 Step-by-Step

1. In the **History** tab, tap the day that contains the event you want to delete.
2. Find the event in the expanded event list.
3. **Swipe left** on the event row to reveal the delete action, or **long-press** and select
   **Delete** from the action menu.
4. A confirmation dialog appears: **"Delete this event? This cannot be undone."**
5. Tap **Delete** to confirm, or **Cancel** to keep the event.

### 4.2 Immediate Daily Count Update

After you confirm deletion:

- The event is immediately hidden from the event list.
- The daily count for that day updates within a second to reflect the removal.
- If this was the last event of its type on that day (e.g., the only Throat Clear), that count
  drops to `0`. The day row remains visible in the History tab with a `0` so you can see that
  the day was tracked.

> **Important:** Deletion is permanent and cannot be undone. The app uses soft-deletion
> internally (the record is flagged, not erased) for data integrity, but there is no "restore
> deleted event" feature in the UI.

---

## 5. How Daily Totals Are Recalculated

Every time an event is added, edited, or deleted, the app recalculates the affected day's
totals from scratch by counting all non-deleted events for that date. This is called the
**recount-from-events** approach.

### 5.1 Core Invariants (from `docs/data/event-daily-contract.md`)

| Invariant | Rule |
|---|---|
| **INV-1** | `daily_counts.count` always equals the number of non-deleted `cough_events` rows for that date and event type. |
| **INV-2** | A `daily_counts` row exists for a date only if at least one event (deleted or not) was ever recorded on that date. |
| **INV-3** | The count is always ≥ 0. A count of 0 is valid and represents "all events on this day were deleted." |
| **INV-4** | An event's `local_date` is derived from its timestamp and the device timezone at the time the event was inserted. It never changes. |
| **INV-5** | Editing a timestamp is modelled as deleting the original and inserting a replacement, preserving the full audit history. |

### 5.2 What Triggers a Recount

| User Action | Days Recounted |
|---|---|
| Delete an event | The day the deleted event belonged to |
| Edit a timestamp (same day) | The single affected day |
| Edit a timestamp (crosses midnight) | Both the original day and the new day |
| DSP auto-detection inserts a new event | The day the new event falls on |

### 5.3 Transaction Guarantee

All recounts are performed inside a **single database transaction**. If anything fails mid-way
(e.g., storage full), the entire operation is rolled back. You will never see a partial count
update — either the count updates correctly or it stays as it was before.

---

## 6. Cough vs. Throat Clear — Separate Counts

Cough Counter tracks **two event types** independently:

| Event Type | Icon | Description |
|---|---|---|
| **Cough** | 💨 | A forced expiratory sound matching the cough DSP profile |
| **Throat Clear** | 🔊 | A shorter, lower-energy pharyngeal clearance sound |

### 6.1 How They Appear in the UI

- The daily summary row shows **two separate counts**: `Cough: 12  Throat Clear: 4`
- The event list labels each row with its type.
- Corrections (edits and deletes) apply to a single event of a specific type; they do not
  affect the count of the other type.
- You **cannot change an event's type** via the correction UI. If an event was mis-classified
  (e.g., a throat clear recorded as a cough), delete it — the DSP will pick up the correct type
  for future events as it refines its detection window.

### 6.2 Why They Are Kept Separate

The daily summary stores one count row per `(date, event_type)` pair. This means:
- Cough history and throat-clear history are independently queryable.
- Deleting all coughs on a day leaves the throat-clear count untouched.
- Editing a throat-clear event's timestamp only recounts the throat-clear totals for the
  affected days, not cough totals.
