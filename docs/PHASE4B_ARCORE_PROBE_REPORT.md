# Phase 4B ARCore Milestone 1 -- Standalone probe: final report

Date: 28 Nov 2026. Branch `phase-4-android`, base `70ae6b5`. Uncommitted:
- the new module `android/arcore_probe/`;
- `+1` line in `android/settings.gradle.kts`;
- this report.

## Update, 2 Dec 2026 -- controlled experiment (milestone 2)

The open items below were tested in a controlled session. Full detail is in
`PHASE4B_ARCORE_CONTROLLED_EXPERIMENT.md`; the sample-level point analysis is
in `PHASE4B_POINT_CLOUD_FEASIBILITY.md`. Every figure was re-verified
independently from the raw logs.

| Item (milestone 1 status) | Milestone 2 result |
|---|---|
| Metric accuracy (1 sample) | 48 samples at **nominal** 0.5-2.5 m (no exact tape readings). RAW: MAE 11.5 cm, mean relative error 10.6%; **8.1% when centre confidence >= 128**. Median error lowest at 1-2 m |
| AUTOMATIC reliability | **Unsafe for mapping.** A 4.75 m sample at 2.0 m; images with medians > 10 m and empty images in the **first 2-8 s** of sessions (a warm-up artefact, also seen in milestone 1) |
| Raw coverage (0-32%) | **48-83%** confident pixels with a textured target, good light and motion |
| Loop drift (not measured) | Two walking loops (9.6 m and 7.9 m): **0 tracking losses**; **endpoint residuals 3.4 cm and 5.9 cm**. Not a complete drift measurement: re-placement error is unmeasured |
| Thermal, 10 min unplugged (not measured) | **SEVERE at 7 min 54 s**, from a warm start (35.7 C). Cool-start behaviour is not established |
| Point cloud | **Not validated**: no per-pixel depth frames were saved. At sample level, depth + pose agree within 4.8-7.9 cm (confidence >= 128) |

**Updated conclusion:**
- ARCore pose is strong.
- Confidence-gated RAW depth is promising at 0.5-2.5 m.
- AUTOMATIC depth should not be used for mapping.
- **Phase 5 integration is NO-GO for now.** It needs supervisor approval of
  the methodology change, a dense depth-capture validation, exact-tape ground
  truth, and a thermal plan. See PHASE4B_POINT_CLOUD_FEASIBILITY.md.

## Conclusion (milestone 1, 28 Nov 2026)

**ARCore works on the Pixel 7 Pro at runtime, but its metric depth accuracy
is still not established.**

Established on the physical phone:
- An ARCore session starts.
- AUTOMATIC and RAW_DEPTH_ONLY depth are **both supported**.
- 6-DoF pose arrives at 30 Hz.
- Depth arrives as 160x90 uint16 millimetres.
- Intrinsics and timestamps are available, and RGB, depth and pose come from
  the same frame.

Also measured, and these are limits that matter for a robot:
1. **Raw depth needs camera motion.** It is empty whenever the phone is still.
2. **Tracking fails on plain walls** (`INSUFFICIENT_FEATURES`) and in low
   light (`INSUFFICIENT_LIGHT`). With no tracking there is no depth.
3. **Smoothed depth fills every pixel even without measurements**, and was
   once grossly wrong: about 43 m indoors.
4. **Only a minority of raw pixels are confident**: confidence >= 128 on
   0-32% of the image, depending on the scene.
5. **The phone reached Android's SEVERE thermal status within about 1.5-2.3
   minutes** in both long runs. Both started warm and charging.

Not achieved:
- Only **one** known-distance sample has a confirmed tape value. Accuracy
  cannot be claimed from n = 1.
- **No valid loop-drift test.**
- **No unplugged 10-minute thermal and battery run.**

**Recommendation:** do not integrate ARCore into the streaming app yet. The
next step is a controlled accuracy session (section N).

Labels: **DOCUMENTED** = Google's ARCore documentation; **MEASURED** = observed
on this Pixel; **NOT MEASURED** = not obtained.

## A. Git and isolation

- Base commit `70ae6b5` = `origin/phase-4-android`; nothing committed or pushed.
- `android/app/`, the backend and ROS 2 are untouched. `app-debug.apk` rebuilt
  after every probe change is **byte-identical** (sha256 `f74467d2...`).
- The probe is installed **beside** the FYP app. The FYP app's
  `lastUpdateTime` is unchanged (2026-11-26).
- Backups are unchanged.

## B. Probe architecture

Separate application `com.example.fyp3d.arcoreprobe` (`:arcore_probe`):
- Mirrors `:app` toolchain: AGP 9.4.0 built-in Kotlin, compile/target SDK 37,
  min SDK 26, Java 11.
- **Only dependency: `com.google.ar:core:1.57.0`**, matching the installed
  runtime 1.57.262640293.
- **Only permission: CAMERA**. No INTERNET, no storage. The ARCore AAR adds no
  permissions.
- Never calls `requestInstall`. If availability is not `SUPPORTED_INSTALLED`,
  it reports the result and stops.
- ARCore objects are used only on the GL thread. UI buttons post requests that
  are consumed with that frame's pose. Every `Image` is closed in `finally`.
  ARCore acquisition exceptions are counted, never fatal.
- Logs: JSONL in app-private storage. No images.

| Source file | Purpose |
|---|---|
| `ProbeActivity.kt` | lifecycle, depth, pose, intrinsics, markers, monitor, UI |
| `DepthStats.kt` | stride-aware 16-bit LE / 8-bit decoding, statistics (pure) |
| `RawUpdateCounter.kt` | new-measurement classification (pure) |
| `BackgroundRenderer.kt` | camera preview via ARCore's own UV transform |
| `ProbeLog.kt` | background JSONL writer |

Probe revisions made during the experiment:

| Version | Change | Reason (from the data) |
|---|---|---|
| 0.1 | initial | -- |
| 0.2 | A raw image counts as a new measurement only with a new timestamp **and** >= 1 valid pixel. Raw statistics get their own 0.5 s tick | Run 1: about 30 new-but-**empty** raw images per second while stationary |
| 0.3 | Known-distance window lasts 3-6 s (>= 15 smoothed and >= 5 raw frames) | A 15-frame stop ended in 0.5 s with **zero** raw frames |

## C. Build and tests

| Command | Result |
|---|---|
| `./gradlew :arcore_probe:testDebugUnitTest` | **24/24 passed**: DepthStatsTest 17, RawUpdateCounterTest 7 |
| `./gradlew :arcore_probe:assembleDebug` | BUILD SUCCESSFUL, no compiler warnings |
| `./gradlew :app:assembleDebug` | BUILD SUCCESSFUL; APK byte-identical to before |

The tests cover:
- little-endian decoding, independent of byte order;
- the full uint16 range;
- row padding, pixel stride > 2, an unpadded last row;
- rejection of undersized buffers;
- unsigned confidence decoding;
- zero-depth exclusion;
- valid percentage;
- median and p90 (linear interpolation);
- confidence over valid pixels only;
- the centre box;
- raw new / empty / repeated classification.

No test asserts anything about ARCore or the device.

## D. Session initialisation -- MEASURED (8 sessions in 7 logs)

- `checkAvailability()` returned **`SUPPORTED_INSTALLED`** on the first
  attempt every time.
- `Session` creation never failed.
- 9 camera configs were offered. Chosen: back camera, CPU image **640x480**,
  GPU texture **1920x1080**, **30 fps**, depth sensor `DO_NOT_USE`.
- First TRACKING came 0.7-1.5 s after resume, except one session that started
  facing a low-texture view: `INSUFFICIENT_FEATURES`, 15 s.

## E. Depth API support -- MEASURED

`isDepthModeSupported(AUTOMATIC)` = **true**;
`isDepthModeSupported(RAW_DEPTH_ONLY)` = **true**, in every session.
AUTOMATIC was configured. It delivered smoothed depth, raw depth and raw
confidence.

## F. Depth format, resolution and validity -- MEASURED

| Image | Size | Format | Row / pixel stride |
|---|---|---|---|
| smoothed and raw depth | **160x90** (16:9, the texture aspect) | 48 = `D_16`, uint16 LE **mm**, 0 = none | 320 / 2 B (contiguous) |
| raw confidence | 160x90 | `Y8`, 0-255 | 160 / 1 B |

- **Raw depth while stationary:** 0% valid (run 1, 20.6 s segment, 0/40
  images with any depth).
- **Raw depth while moving:** typically 80-94% of pixels valid; median 80.9%
  in the v0.2 run (81 analysed images).
- **New raw measurements** (v0.2+ counter): **7-10 per second at best while
  moving**, 0 when still. Documented: about 10/s.
- New-with-data / new-empty / repeated, per session: 220 / 117 / 3,314;
  69 / 1,593 / 2,328; 51 / 68 / 376; 39 / 72 / 1,809; 69 / 43 / 1,278.
- **Smoothed depth** reports 100% valid once running. That includes moments
  with no raw data, and a frame-median of **about 43 m for 5 s** (run 1) before
  it settled to about 0.6 m. Its "validity" is not evidence of measurement.
- Raw maxima of 22.6 m and 32.0 m appeared in rooms a few metres across:
  outliers that need filtering.

## G. Confidence -- MEASURED

Valid **and** confidence >= 128 as a share of **all** pixels, median per log:

| Log | Share |
|---|---|
| run 1 | 13.5% |
| 11:00 | 8.2% |
| run 2 | **23.6%** |
| 11:08 | 31.7% |
| 11:15 | 0.3% (low-texture target) |
| 11:19 | 0.0% (low-texture target) |
| 11:22 | 7.8% |

- The distribution is bimodal: most pixels at 0-31 and a group at 224-255.
- Confident coverage depends strongly on scene texture.
- In the single raw known-distance sample, the centre-region confidence
  median was **25/255**.

## H. Camera pose and tracking -- MEASURED

- Pose at 29.9-30.0 Hz; all quaternion norms 1.000000.
- Stationary jitter (run 1, 20.6 s): **median 4.4 mm, max 9.5 mm**; net
  11 mm.
- Tracking losses observed, each followed by recovery:

| Reason | Losses | Note |
|---|---|---|
| `INSUFFICIENT_FEATURES` | 4 | longest **36 s**, while aimed at a plain wall |
| `INSUFFICIENT_LIGHT` | 1 | 11.8 s, passing through `EXCESSIVE_MOTION` before recovering |

- World Y stayed within about +/-0.1 m during hand-held motion. This is
  consistent with gravity alignment, but not proof (PARTIALLY VERIFIED).

## I. Intrinsics and timestamps -- MEASURED

Constant in every record:

| | fx, fy (px) | cx, cy (px) | size |
|---|---|---|---|
| CPU image (unrotated) | 447.580, 449.473 | 317.870, 239.921 | 640x480 |
| GPU texture (unrotated) | 1342.739, 1348.419 | 954.609, 540.763 | 1920x1080 |

- Texture = CPU x3, cropped to 16:9 (offset of about 1 px).
- Derived depth intrinsics (texture x1/12): fx about 111.9, fy about 112.4,
  cx about 79.6, cy about 45.1. **Derived, not reported by ARCore.**
- **ARCore vs Camera2:** `LENS_INTRINSIC_CALIBRATION` scaled to 640x480 gives
  438.96 / 437.25. ARCore's values are **2.0-2.8% larger**; the cause is not
  established. Use ARCore intrinsics for ARCore images.

Timestamps (device clocks only):
- `frame_ts` is strictly monotonic at 33.3 ms intervals.
- `frame_ts - androidCameraTimestamp` = **+19.2 ms** median (16.9-23.4).
- Depth image timestamps are usually **about 1.5 ms earlier** than the frame
  (up to 68 ms when stale). Equal in only a few percent of cases.

## J. Known-distance measurements -- 1 USABLE SAMPLE (accuracy NOT established)

Method that finally worked:
- a **textured** flat target, aimed with the crosshair;
- the phone **slid slowly sideways**, parallel to the target, to provide the
  motion depth needs;
- the centre 10% box (16x9 depth pixels) of the smoothed and raw images.

| # | Typed in probe | Operator's tape value | Smoothed | Raw | Status |
|---|---|---|---|---|---|
| 1 | 0.9 | -- | none | none | **invalid**: phone still, 16 s after START (no depth yet) |
| 2 | 1.0 | -- | none | none | **invalid**: tracking PAUSED (`INSUFFICIENT_FEATURES`, plain wall) |
| 3 | 1.2 | **1.20 m** (confirmed) | **1.165 m** (15 frames) | none (v0.2 window too short) | **valid**: smoothed error **-3.5 cm (-2.9%)** |
| 4 | "12" | reported as 1.5 m, later 1.2 m | 1.831 m (171 fr) | 1.842 m (5 fr, conf 25) | **excluded**: ground truth ambiguous |

Sample 4 is excluded, not hidden. Under either reading of the tape value it
would be a large error: +0.63 m (+53%) at 1.2 m, or +0.33 m (+22%) at 1.5 m.
Smoothed and raw agree within 1 cm, so if the tape value is right, ARCore saw
a farther surface in the centre box or the target differed from the one
measured. One clean sample cannot establish accuracy. **ARCore metric depth
accuracy on this phone remains NOT MEASURED.**

## K. Closed-loop drift -- NOT MEASURED

Two loop attempts were recorded. **Neither is valid**, because the phone did
not return to the start pose:

| Attempt | Duration | Path | End offset | Rotation | Tracking losses |
|---|---|---|---|---|---|
| 1 | 14 s | 0.41 m | 9.3 cm | **49 deg** | 0 |
| 2 | 39 s | 1.39 m | 39.1 cm | **151 deg** | 1 |

Run 1 had an uncontrolled return to within 14 mm of an earlier position after
2.8 m of path. The spot was not confirmed, so it is not reported as drift.

## L. CPU, battery and temperature -- PARTIALLY MEASURED

- **Process CPU:** median about 140% of one core (99-183%), 8 cores.
  **Native heap** about 155-182 MB, stable.
- **Frame rate:** 29-30 fps throughout. No throttling-induced drop observed.
- **Thermal:**
  - run 1 started MODERATE and reached **SEVERE at 85 s**;
  - run 2 started LIGHT, went MODERATE at about 78 s and **SEVERE at 133 s**;
  - thermal headroom exceeded 1.0 in both.
- **Every run was on USB power (charging)**, and runs lasted at most about
  4.5 minutes. Battery drain was **not measurable**. Battery temperature
  stayed 37.1-37.8 C (battery sensor, not SoC).
- **The 10-minute unplugged test was not performed.**

## M. Compatibility and remaining risks

| Item | Status |
|---|---|
| Session and Depth API (AUTOMATIC, RAW) | MEASURED |
| 160x90 D_16 mm depth; Y8 confidence; intrinsics; timestamps | MEASURED |
| Raw depth needs motion | MEASURED |
| Tracking lost on plain walls and in low light | MEASURED |
| Smoothed depth can be grossly wrong while "valid" | MEASURED |
| Confident raw coverage 0-32% of pixels | MEASURED |
| SEVERE thermal within about 1.5-2.3 min (warm, charging) | MEASURED (2 runs) |
| ARCore vs Camera2 intrinsics differ 2.0-2.8% | MEASURED, cause unknown |
| **Metric accuracy** | **NOT MEASURED** (1 valid sample) |
| **Loop drift** | **NOT MEASURED** |
| **10-min unplugged thermal and battery** | **NOT MEASURED** |
| Gravity-aligned world | PARTIALLY VERIFIED |

Project risks:
1. A stationary robot gets no fresh depth.
2. Featureless walls, common indoors and present in this flat, break both
   tracking and depth.
3. Heat may limit sustained use.
4. Low confident coverage means sparse maps.
5. Accuracy is unproven.

## N. Recommended next step

**One controlled accuracy session with the existing probe (v0.3), and no new
code.** Requirements:
- **two people**, one holding the tape and one the phone;
- **textured** targets at 0.5 / 1.0 / 1.5 / 2.0 / 2.5 m, at least five
  distances, two beyond 1.5 m;
- the tape value stated in chat for each sample;
- a marked loop spot with a fixed phone orientation;
- a 10-minute run **unplugged, starting cool**.

Only if accuracy is acceptable should ARCore depth and pose be designed into
the streaming pipeline.

## Evidence (outside the repository)

`~/FYP-data/phase4_evidence/phase4b_arcore_probe_20261128/` contains:
- 7 JSONL logs: `probe_20261128_{104203,110031,110240,110853,111546,111958,112218}.jsonl`
- `analyse_probe.py`, `analysis.txt`, `analysis_run2.txt`, `analysis_all_runs.txt`
- `REPORT.md` (a copy of this file)

Retrieve logs with:

```
adb exec-out run-as com.example.fyp3d.arcoreprobe sh -c 'cat files/probe_logs/*.jsonl' > probe_log.jsonl
```
