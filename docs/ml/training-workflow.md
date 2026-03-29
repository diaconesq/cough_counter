# ML Training Data Workflow

> Reference for Copilot and developers. Read this before any threshold tuning or model work.

---

## Export ZIP Contents
Produced by the app when user taps **Export** in Settings.

| File | Description |
|------|-------------|
| `clips/{event_id}.wav` | 16kHz mono int16, 4s each (2s pre + 2s post event) |
| `labels.csv` | `event_id, timestamp_ms, event_type, label, confidence, duration_ms, snr_db, spectral_flux, band_energy_ratio, zcr` |
| `features.json` | Full per-frame DSP features per event (for model training / threshold analysis) |
| `manifest.json` | App version, export timestamp, device, total counts by label |

**Label values:** `TRUE_POSITIVE` · `FALSE_POSITIVE` · `FALSE_NEGATIVE` · `UNREVIEWED`

**Event types:** `COUGH` · `THROAT_CLEAR`

---

## Step 1 — Pull ZIP from Phone (wireless, no USB needed)

```powershell
$DEVICE = "adb-38261FDJG00DVD-V6pMOs._adb-tls-connect._tcp"
$ADB    = "C:\Users\crist\AppData\Local\Microsoft\WinGet\Packages\Google.PlatformTools_Microsoft.Winget.Source_8wekyb3d8bbwe\platform-tools\adb.exe"

# Pull export ZIP (filename includes timestamp):
& $ADB -s $DEVICE pull /sdcard/Download/cough_export_YYYYMMDD_HHmmss.zip D:\code\cough_counter\training_data\
```

> If device ID has changed after re-pairing, run `& $ADB devices` to find the new ID.

---

## Step 2 — Trigger Analysis (just say "pull the zip")

Tell Copilot: **"pull the zip"** — Copilot will:
1. Run the `adb pull` command above
2. Unzip to `D:\code\cough_counter\training_data\{timestamp}\`
3. Analyze `labels.csv` + `features.json`:
   - Identify FP cluster patterns (which features are elevated?)
   - Identify FN patterns (what's different about missed soft throat clears?)
   - Suggest updated `docs/detection/thresholds.yaml` values

---

## Step 3 — Model Training

Copilot generates `training_data/train_model.py`:
- Input: same DSP features as the heuristic pipeline (spectral flux, BER, ZCR, SNR, duration)
- Architecture: lightweight DNN or MobileNet-style classifier
- Output:
  - `training_data/model_output/cough_classifier.tflite`
  - `training_data/model_output/label_map.txt`

Run it locally:
```bash
pip install -r training_data/requirements.txt
python training_data/train_model.py
```

---

## Step 4 — Deploy Improved Model Back to Phone

```powershell
# After placing .tflite in app/src/main/assets/:
.\gradlew installDebug
# OR:
& $ADB -s $DEVICE install -r app\build\outputs\apk\debug\app-debug.apk
```

> `installDebug` re-installs without uninstalling — all labeled data is preserved.

---

## Known Issues / Tuning Notes

### Soft throat clears (primary FN problem)
- Low SNR, gradual onset (>150ms rise time), low band energy ratio (<0.20)
- Current heuristic consistently under-detects them
- **Short-term:** lower `throat_clear_profile.band_energy_ratio_500_2000hz_min` cautiously; monitor FP rate
- **Long-term:** TFLite model trained on labeled clips is the right fix

### Threshold single source of truth
- All numeric values live in `docs/detection/thresholds.yaml` — never hardcode
- After analysis, Copilot will produce a diff against that file with recommended changes

---

## Iteration Cadence

```
Label events in app
       ↓
"Pull the zip" → Copilot analyzes
       ↓
Copilot suggests thresholds.yaml changes + generates .tflite
       ↓
gradlew installDebug → test on device
       ↓
repeat
```
