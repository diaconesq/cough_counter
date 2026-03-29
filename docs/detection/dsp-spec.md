# Heuristic DSP Cough Detection — Implementable Specification

**Version:** 1.0  
**Status:** Authoritative  
**Companion file:** `thresholds.yaml` (machine-readable parameter values)  
**Target implementation task:** T6

---

## 1. Scope and Objectives

This specification defines a single-pass, real-time-capable heuristic digital signal processing (DSP) pipeline for detecting human **cough** and **throat clear** events in a continuous 16 kHz mono PCM audio stream. Both event types are first-class detection targets; mild events (lower energy, shorter duration) are explicitly in scope. The pipeline operates frame-by-frame, maintains a rolling noise floor estimate, identifies candidate onsets, validates event-level acoustic structure against a **dual-profile strategy** (COUGH profile and THROAT_CLEAR profile), suppresses duplicates, and emits a confidence-scored detection event with a `type` field (`COUGH` or `THROAT_CLEAR`).

No machine-learning model is involved. All decisions are deterministic and reproducible given identical input.

---

## 2. Input Signal Requirements

| Parameter | Value |
|-----------|-------|
| Sample rate | 16 000 Hz |
| Channels | 1 (mono) |
| Sample format | 16-bit signed PCM (int16), range −32 768 … +32 767 |
| Normalisation | Divide by 32 768.0 to obtain float32 in [−1.0, +1.0] |

---

## 3. Framing

### 3.1 Frame and Hop Parameters

| Parameter | Value |
|-----------|-------|
| Frame length | 320 samples (20 ms @ 16 kHz) |
| Hop length | 160 samples (10 ms @ 16 kHz) |
| Overlap | 50 % (160 samples) |
| Window function | Hann window (length 320) |

### 3.2 Frame Construction

For each hop position `n`:

```
frame_samples[n] = signal[n*hop : n*hop + frame_length]  # shape: (320,)
windowed[n]      = frame_samples[n] * hann_window         # element-wise multiply
```

If the final frame would extend beyond the end of the buffer, zero-pad on the right to reach `frame_length`.

Frame index 0 corresponds to sample index 0.

---

## 4. Frame-Level Feature Extraction

All four features are computed on **windowed samples** (after applying the Hann window) unless otherwise noted. Feature computation is O(N) or O(N log N) per frame and must complete within one hop period (10 ms on target hardware).

### 4.1 Root-Mean-Square Energy (RMS)

**Definition:**

```
rms[n] = sqrt( mean( windowed[n]^2 ) )
```

**Conversion to dBFS:**

```
rms_db[n] = 20 * log10( max(rms[n], 1e-9) )
```

The floor `1e-9` prevents `−inf` in silence.

**Usage:** Drives the adaptive noise floor (§5), candidate trigger (§6.1), and confidence scoring (§8).

---

### 4.2 Zero-Crossing Rate (ZCR)

**Definition:**

ZCR measures the rate of sign changes per sample on the **unwindowed** raw frame (`frame_samples[n]`, not windowed). Using raw samples avoids the Hann window forcing near-zero values at the edges to create artificial sign changes.

```
crossings[n] = sum( abs( sign(frame_samples[n][1:]) - sign(frame_samples[n][:-1]) ) ) / 2
zcr[n]       = crossings[n] / frame_length      # normalised: crossings per sample
```

`sign(0)` is defined as `+1` to break ties consistently.

**Expected range for cough:** 0.05 … 0.25 crossings per sample.  
Low ZCR (< 0.05) indicates tonal or pure-tone content (not a cough).  
High ZCR (> 0.25) indicates noise bursts or plosives without cough harmonic structure.

---

### 4.3 Spectral Flux

Spectral flux quantifies the frame-to-frame change in the magnitude spectrum and is a strong indicator of the rapid onset characteristic of a cough.

**Step 1 — Compute magnitude spectrum:**

```
spectrum[n] = abs( FFT( windowed[n], n_fft=512 ) )[:257]   # one-sided, DC … Nyquist
```

Use `n_fft = 512` (zero-pad windowed frame from 320 to 512 samples).

**Step 2 — Half-wave rectify the difference:**

```
flux[n] = sum( max( spectrum[n] - spectrum[n-1], 0 ) ) / 257
```

For frame `n = 0` treat `spectrum[-1]` as all-zeros (cold start).

Half-wave rectification (keeping only positive differences) emphasises onsets rather than offsets.

**Expected value at cough onset:** ≥ 0.12.

---

### 4.4 Band-Energy Ratio (BER)

Coughs concentrate energy in the 500 Hz – 2 000 Hz band relative to the full spectrum.

**Step 1 — Map frequency bins:**

Given `n_fft = 512` and `sample_rate = 16 000`:

```
hz_per_bin   = sample_rate / n_fft                      # = 31.25 Hz
bin_500hz    = round(500  / hz_per_bin) = 16
bin_2000hz   = round(2000 / hz_per_bin) = 64
```

**Step 2 — Compute ratio:**

```
band_energy[n]  = sum( spectrum[n][bin_500hz : bin_2000hz+1] ^ 2 )
total_energy[n] = sum( spectrum[n] ^ 2 ) + 1e-12        # epsilon avoids div-by-zero
ber[n]          = band_energy[n] / total_energy[n]
```

**Expected value for cough:** ≥ 0.35.  
Ambient noise and broadband transients typically have BER < 0.30.

---

## 5. Adaptive Noise Floor

The noise floor is maintained as a running exponential moving average (EMA) of `rms_db` values. It adapts slowly to gradual background changes (HVAC, fan, ambient room noise) but does not track fast transients.

### 5.1 EMA Update Rule

```
alpha = 0.01   # smoothing factor (see thresholds.yaml)

if n == 0:
    noise_floor_db = rms_db[0]          # initialise on first frame
else:
    noise_floor_db = alpha * rms_db[n] + (1 - alpha) * noise_floor_db
```

The EMA is updated on **every** frame, including frames that are eventually classified as cough events. This slightly biases the estimate upward during cough activity, which is an acceptable trade-off for implementation simplicity.

> **Note (Correction):** EMA is **NOT** updated during active cough events (`event_active=true`). The hysteresis logic in §9.2 and `suspend_during_event=true` in `thresholds.yaml` are authoritative. The paragraph above describes the naive baseline; the production implementation **must** suspend EMA updates for the duration of each accepted or review-zone event to prevent cough energy from polluting the noise floor estimate.

### 5.2 Derived Quantities

```
snr_db[n] = rms_db[n] - noise_floor_db    # instantaneous SNR in dB
```

---

## 6. Candidate Trigger

A frame becomes a **detection candidate trigger** when all four conditions are simultaneously true:

```
condition_1: snr_db[n]  >= min_peak_db_above_noise_floor   # = 5.0 dB
condition_2: flux[n]    >= spectral_flux_min                # = 0.12
condition_3: ber[n]     >= band_energy_ratio_500_2000hz_min # = 0.25
condition_4: zcr_min    <= zcr[n] <= zcr_max                # [0.05, 0.25]
```

All four conditions are AND-combined. A candidate trigger marks **frame `n`** as a potential cough or throat clear onset. Profile classification (COUGH vs THROAT_CLEAR) occurs later in §7.4 after event-level metrics are available.

### 6.1 Onset Frame

The onset frame index is set to `n` at the moment the trigger fires. The onset timestamp is:

```
onset_time_s = n * hop_length / sample_rate   # = n * 0.010 s
```

---

## 7. Event-Level Validation

Once a candidate trigger fires, the pipeline enters **event collection mode** and accumulates subsequent frames to assess the full acoustic event structure. Event-level validation is performed on the set of frames from onset to end-of-event.

### 7.1 Event Boundary Detection

**Peak detection:**  
Scan forward from the onset frame. The **peak frame** `n_peak` is the frame with the maximum `rms_db` within the collection window:

```
search_window_frames = ceil(onset_rise_time_ms_max / hop_ms)   # = ceil(80/10) = 8 frames
n_peak = argmax( rms_db[n_onset : n_onset + search_window_frames] ) + n_onset
```

**End-of-event detection:**  
Scan forward from `n_peak`. The event is considered ended when `rms_db` drops at least **6 dB below the peak** or when `post_peak_decay_ms_max` has elapsed, whichever comes first:

```
end_threshold_db     = rms_db[n_peak] - 6.0
decay_limit_frames   = ceil(post_peak_decay_ms_max / hop_ms)    # = ceil(400/10) = 40 frames
n_end                = first frame in [n_peak+1 … n_peak+decay_limit_frames]
                       where rms_db[n_end] <= end_threshold_db
                       — if not found, n_end = n_peak + decay_limit_frames
```

### 7.2 Derived Event Metrics

```
duration_ms      = (n_end - n_onset) * hop_ms
onset_rise_ms    = (n_peak - n_onset) * hop_ms
peak_snr_db      = rms_db[n_peak] - noise_floor_db
peak_flux        = max( flux[n_onset : n_peak+1] )
peak_ber         = max( ber[n_onset  : n_peak+1] )
```

### 7.3 Validation Rules

All five rules must pass for the event to proceed to confidence scoring:

| Rule | Expression | Fail action |
|------|-----------|-------------|
| R1 Duration minimum | `duration_ms >= 60` | Reject (too short — click/pop) |
| R2 Duration maximum | `duration_ms <= 700` | Reject (too long — speech/sustained noise) |
| R3 Onset rise time | `onset_rise_ms <= 150` | Reject (onset too gradual — even for throat clear) |
| R4 Decay present | `n_end > n_peak` | Reject (no measurable decay — likely DC offset artifact) |
| R5 Positive SNR at peak | `peak_snr_db > 0` | Reject (peak not above noise floor) |

If any rule fails, the candidate is **rejected** immediately; no confidence score is computed.

> **Note on R3:** The COUGH profile applies `onset_rise_ms <= 80` ms. The THROAT_CLEAR profile applies `onset_rise_ms <= 150` ms (from `thresholds.yaml throat_clear_profile`). The validation step uses the relaxed 150 ms bound so that both profile types can proceed to §7.4 classification. An event that passes validation but only satisfies the 80 ms bound is eligible for both profiles; one exceeding 80 ms can only match THROAT_CLEAR.

### 7.4 Dual-Profile Classification

After validation, the pipeline classifies each event as **COUGH** or **THROAT_CLEAR** by computing a profile residual for each:

```
# COUGH profile match quality (lower residual = better match)
cough_residual = (
    max(0, onset_rise_ms - 80)          # penalty for slow onset
  + max(0, 120 - duration_ms)           # penalty for duration below cough minimum
  + max(0, duration_ms - 700)           # penalty for duration above cough maximum
)

# THROAT_CLEAR profile match quality
throat_clear_residual = (
    max(0, onset_rise_ms - 150)         # penalty for onset exceeding throat clear max
  + max(0, 60 - duration_ms)            # penalty for duration below throat clear minimum
  + max(0, duration_ms - 400)           # penalty for duration above throat clear maximum
)

event_type = "COUGH" if cough_residual <= throat_clear_residual else "THROAT_CLEAR"
```

The selected `event_type` is attached to the `DetectionEvent` (see §11). Confidence scoring (§8) is shared across both profiles.

---

## 8. Confidence Scoring

Confidence is a weighted combination of four normalised sub-scores. Each sub-score is clamped to [0, 1].

### 8.1 Sub-score Definitions

**S1 — Peak SNR score:**

```
s_peak_db = clamp( (peak_snr_db - min_peak_db_above_noise_floor) / 12.0, 0.0, 1.0 )
```

Interpretation: 0 at threshold (5 dB above noise), 1 at 17 dB above noise.

**S2 — Spectral Flux score:**

```
s_flux = clamp( (peak_flux - spectral_flux_min) / 0.38, 0.0, 1.0 )
```

Interpretation: 0 at threshold (0.12), 1 at 0.50.

**S3 — Band-Energy Ratio score:**

```
s_ber = clamp( (peak_ber - band_energy_ratio_500_2000hz_min) / 0.55, 0.0, 1.0 )
```

Interpretation: 0 at threshold (0.25), 1 at 0.80.

**S4 — Duration fit score:**

The duration score rewards events whose duration falls near the centre of the expected range [60, 700] ms. Centre = 380 ms, half-width = 320 ms.

```
dur_centre_ms = (60 + 700) / 2.0             # = 380 ms
dur_half_ms   = (700 - 60) / 2.0             # = 320 ms
s_duration    = clamp( 1.0 - abs(duration_ms - dur_centre_ms) / dur_half_ms, 0.0, 1.0 )
```

### 8.2 Weighted Confidence

```
confidence = ( weight_peak_db       * s_peak_db
             + weight_spectral_flux * s_flux
             + weight_band_ratio    * s_ber
             + weight_duration_fit  * s_duration )
```

Weights (must sum to 1.0):

| Weight | Value |
|--------|-------|
| `weight_peak_db` | 0.35 |
| `weight_spectral_flux` | 0.25 |
| `weight_band_ratio` | 0.20 |
| `weight_duration_fit` | 0.20 |

**Result:** `confidence` ∈ [0.0, 1.0].

---

## 9. Accept / Reject Thresholds and Hysteresis

### 9.1 Zone Classification

| Zone | Condition | Outcome |
|------|-----------|---------|
| ACCEPT | `confidence >= 0.65` | Emit detection event (COUGH or THROAT_CLEAR) |
| REVIEW | `0.45 <= confidence < 0.65` | Emit low-confidence event (flagged) |
| REJECT | `confidence < 0.45` | Discard silently |

> **False-positive note:** Lowered thresholds (0.65 / 0.45) will increase false-positive rate compared to the original (0.72 / 0.55). The manual correction UX (edit/delete + daily recount) is the primary mitigation. Threshold tuning with a real-world corpus is strongly recommended before production.

### 9.2 Hysteresis Logic

To prevent rapid toggling at zone boundaries, the pipeline implements hysteresis on the **noise floor** update only. When a cough event is in the ACCEPT or REVIEW zone, the noise floor EMA update is **suspended** for the duration of the event (from `onset_time_s` to `end_time_s`). This prevents the noise floor from being polluted by cough energy, which would cause a subsequent cough immediately following the first to be harder to detect.

```python
# Pseudocode
if event_active:
    # do NOT update noise_floor_db
    pass
else:
    noise_floor_db = alpha * rms_db[n] + (1 - alpha) * noise_floor_db
```

The `event_active` flag is set to `True` when a candidate trigger fires and cleared when the event end frame `n_end` is processed.

---

## 10. Anti-Duplicate Suppression

### 10.1 Suppression Window

After a cough event is accepted (confidence ≥ 0.55), a **suppression window** is activated:

```
suppression_end_time_s = event_end_time_s + suppression_window_ms / 1000.0
                       = event_end_time_s + 1.000
```

Any new candidate trigger that fires while `current_time_s < suppression_end_time_s` is **ignored completely** (no features extracted, no event constructed).

### 10.2 Merge Window

If a second candidate trigger fires after the suppression window but within `merge_if_within_ms` of the **end** of the last accepted event:

```
merge_deadline_s = last_event_end_time_s + merge_if_within_ms / 1000.0
                 = last_event_end_time_s + 0.800
```

If `onset_time_s < merge_deadline_s`, the two events are **merged**:

```
merged_onset_s    = min(event_A_onset_s,  event_B_onset_s)
merged_end_s      = max(event_A_end_s,    event_B_end_s)
merged_confidence = max(event_A_confidence, event_B_confidence)
merged_count      = event_A_count + event_B_count   # increment cough counter by 1 total
```

Note: The suppression window is **shorter** than the merge window. This is intentional: suppression protects against echo/reverberation artifacts (< 1 s), while merge handles genuine double-cough expulsive events (up to 0.8 s gap post-event).

### 10.3 Precedence

Suppression takes priority over merge. The merge window only applies if the suppression window has already elapsed.

---

## 11. Output Event Schema

A successfully detected cough event produces the following output record:

```python
# NOTE: This DSP output type is named DetectionEvent to avoid collision with the
# Room database entity com.coughcounter.data.model.CoughEvent.
DetectionEvent(
    onset_time_s      : float,   # absolute time of onset frame
    peak_time_s       : float,   # absolute time of peak RMS frame
    end_time_s        : float,   # absolute time of end frame
    duration_ms       : float,   # end - onset in milliseconds
    onset_rise_ms     : float,   # peak - onset in milliseconds
    peak_snr_db       : float,   # peak RMS dB above noise floor
    peak_flux         : float,   # maximum spectral flux in event
    peak_ber          : float,   # maximum band-energy ratio in event
    confidence        : float,   # weighted confidence score [0,1]
    zone              : str,     # "ACCEPT" | "REVIEW"
    type              : str,     # "COUGH" | "THROAT_CLEAR"  (from dual-profile §7.4)
    noise_floor_db    : float,   # noise floor at time of onset
    merged            : bool,    # True if this is a merged event
)
```

---

## 12. State Machine Summary

```
IDLE  ──[trigger fires]──► COLLECTING
        │
        │  (accumulate frames, find n_peak, n_end)
        │
COLLECTING ──[n_end reached]──► VALIDATING
        │
        │  (apply R1-R5)
        │
VALIDATING ──[pass]──► SCORING ──[confidence >= 0.55]──► SUPPRESSION_ACTIVE
           │                   │                                │
           └──[fail]──► IDLE   └──[confidence < 0.55]──► IDLE  │
                                                                │
                IDLE ◄──[suppression_end elapsed]──────────────┘
```

---

## 13. Numerical Precision and Edge Cases

| Case | Handling |
|------|----------|
| Silence (all samples = 0) | `rms = 0 → rms_db = 20*log10(1e-9) ≈ −180 dBFS`; no trigger fires |
| DC offset | ZCR will be 0 or near-0; BER may be elevated at 0 Hz bin; trigger condition_4 fails |
| Clipping (samples = ±32767 continuously) | ZCR ≈ 0; condition_4 fails |
| Single-sample impulse | Duration after event expansion < 120 ms; R1 fails |
| Cold start | `noise_floor_db` initialised to `rms_db[0]`; first few frames may have unstable SNR — this is acceptable since real audio streams typically have a lead-in period |
| Stream shorter than one frame | Zero-pad to `frame_length`; process normally |

---

## 14. Parameter Reference

All numeric parameters are defined in `thresholds.yaml`. This specification references them by symbolic name. Implementations must read from `thresholds.yaml` and must **not** hard-code numeric values.

Symbolic names map to YAML keys as follows:

| Symbolic Name (this spec) | YAML Key |
|--------------------------|----------|
| `alpha` | `noise_floor.ema_alpha` |
| `min_peak_db_above_noise_floor` | `trigger.min_peak_db_above_noise_floor` |
| `spectral_flux_min` | `trigger.spectral_flux_min` |
| `band_energy_ratio_500_2000hz_min` | `trigger.band_energy_ratio_500_2000hz_min` |
| `zcr_min` | `trigger.zcr_range[0]` |
| `zcr_max` | `trigger.zcr_range[1]` |
| `duration_ms_min` | `event_validation.duration_ms_range[0]` |
| `duration_ms_max` | `event_validation.duration_ms_range[1]` |
| `onset_rise_time_ms_max` | `event_validation.onset_rise_time_ms_max` |
| `post_peak_decay_ms_max` | `event_validation.post_peak_decay_ms_max` |
| `weight_peak_db` | `confidence.weights.peak_db` |
| `weight_spectral_flux` | `confidence.weights.spectral_flux` |
| `weight_band_ratio` | `confidence.weights.band_ratio` |
| `weight_duration_fit` | `confidence.weights.duration_fit` |
| `accept_threshold` | `thresholds.accept` |
| `reject_threshold` | `thresholds.reject` |
| `suppression_window_ms` | `anti_duplicate.suppression_window_ms` |
| `merge_if_within_ms` | `anti_duplicate.merge_if_within_ms` |

---

*End of specification.*
