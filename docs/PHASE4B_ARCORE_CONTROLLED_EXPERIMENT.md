# Phase 4B ARCore Milestone 2 -- Controlled depth, tracking and thermal experiment

Date: 2 Dec 2026. Branch `phase-4-android` at `ee8674f`. No code was changed;
probe v0.3 was used as committed. Evidence is kept outside the repository in
`~/FYP-data/phase4_evidence/phase4b_arcore_controlled/`.

## Summary

| Question | Answer from this experiment |
|---|---|
| 1. Is metric depth accurate across all five distances? | **Partly, against NOMINAL distances (no exact tape readings).** Median RAW errors were **+8.8 cm (0.5 m), -1.3 cm (1.0 m), +0.8 cm (1.5 m), +2.4 cm (2.0 m), +15.6 cm (2.5 m)**. Over all 48 samples: RAW MAE 11.5 cm, mean relative error 10.6%. The **median** error is lowest at 1-2 m and grows at 0.5 m and 2.5 m. Per-sample scatter does not follow that pattern: RAW MAE is 13.8 cm at 1.5 m against 10.1 cm at 0.5 m, because of hand rotation |
| 2. Is RAW more accurate but sparser? | **RAW is more robust, not sparser here.** At typical points the two agree within about 2 cm. But AUTOMATIC produced the worst errors (max 2.75 m, against 0.43 m for RAW). Confident raw coverage was 48-83% of pixels |
| 3. Does AUTOMATIC produce unacceptable outliers? | **Yes, mostly in the first seconds of a session.** At 2.0 m the **first** sample read **4.75 m** (+2.75 m). In the 2.0 m session, **10 whole AUTOMATIC images 2-7 s after START had medians > 10 m** (one: median 43.3 m, max pixel 49.5 m). Inside the sample windows the largest pixel was **21.9 m**. At 2.5 m, **14 AUTOMATIC images in the first 8 s were completely empty**, 4 of them inside sample windows. These values are whole-image statistics, not centre readings of the target |
| 4. Is tracking stable during the loop? | **Yes**: 0 tracking losses in two walking loops (30 Hz poses saved). **Endpoint residuals** were **3.4 cm** and **5.9 cm** after 9.6 m and 7.9 m of path. These are NOT complete loop-drift measurements, because hand re-placement error was not measured |
| 5. Does tracking fail on low texture or low light? | **Yes**: brief `INSUFFICIENT_LIGHT` / `INSUFFICIENT_FEATURES` losses outside the tests |
| 6. Is the phone thermally stable for 10 minutes? | **No**: unplugged, it reached **SEVERE at 7 min 54 s** (started warm, at 35.7 C) |
| 7. Is ARCore suitable as the primary mapping sensor? | **Pose: promising. Depth: usable only with confidence filtering, and not yet for sustained operation.** It is not ready for production integration (section K) |

**Strongest single finding:** raw confidence predicts error. Samples whose
centre confidence was >= 128 had RAW **MAE 9.8 cm, mean relative error 8.1%,
max 29.6 cm**. Samples below 128 had RAW **MAE 17.9 cm, 20.1%**, and
AUTOMATIC **MAE 44.2 cm, max 2.75 m**.

## A. Device and conditions

| Item | Value |
|---|---|
| Device | Google Pixel 7 Pro (`cheetah`), Android 16 |
| ARCore | runtime 1.57.262640293; probe v0.3 (SDK 1.57.0); depth mode AUTOMATIC (raw also read) |
| Camera config | back camera, CPU image 640x480, texture 1920x1080, 30 fps |
| Battery at session starts | 34-40% |
| Battery temperature at session starts | 31.6-35.7 C |
| Power | **unplugged** for every test (loops, distances, thermal) |
| Lighting | indoor room light; not measured |

Not recorded:
- the camera height for the loops (requested, not supplied);
- exact tape readings (section B).

## B. Distances (ground truth)

All distances are the **operator's nominal values**. No exact reading such as
"2.03" was sent before sampling. The operator's statements are recorded
verbatim in `ground_truth.jsonl`:
- "0.5 then 1 then 1.5 ... neglect the very first it was wrong ... consider
  the last 1.5";
- "2 and 2.5 are tested but my hand was not some still so error is nothing".
  This second remark is ambiguous: it may mean "the hand was not still, so
  there is error". It is recorded, not interpreted.

| Nominal | Log / session | Complete samples | Notes |
|---|---|---|---|
| 0.5 m | `probe_20261202_114605` / 1 | 13 | |
| 1.0 m | same / 2 | 9 | |
| 1.5 m | same / 3 | 8 | plus 1 SAMPLE press that never completed (session stopped) |
| 2.0 m | `probe_20261202_115844` / 2 | 9 | |
| 2.5 m | same / 3 | 9 | |
| excluded | `probe_20261202_114222` | 10 | typed 1.5; ARCore read 0.51-0.89 m; excluded by the operator |

Errors below are measured against nominal distances, so they include any
difference between the nominal and the true distance.

## C. AUTOMATIC (smoothed) depth -- centre 10% box, one value per SAMPLE press

| Distance | Median | Mean | SD | Range | Median abs. error | Outliers (3 MAD) |
|---|---|---|---|---|---|---|
| 0.5 m | 0.592 m | 0.608 m | 6.8 cm | 0.500-0.715 m | 9.2 cm | 0 |
| 1.0 m | 0.988 m | 0.989 m | 7.6 cm | 0.887-1.092 m | 6.7 cm | 0 |
| 1.5 m | 1.510 m | 1.480 m | 18.0 cm | 1.181-1.714 m | 11.1 cm | 0 |
| 2.0 m | 2.045 m | **2.390 m** | **90.1 cm** | 1.964-**4.747** m | 4.5 cm | **2** |
| 2.5 m | 2.676 m | 2.672 m | 7.9 cm | 2.571-2.798 m | 17.6 cm | 0 |

Whole-image AUTOMATIC statistics:
- **Inside sample windows:** 100% valid at 0.5-2.0 m. At 2.5 m, **4 images
  had no valid depth at all**. The largest pixel was **21.9 m** (2.0 m
  session), which is impossible in this room.
- **Whole sessions (verified in `verification.txt`):** the 2.0 m session had
  **10 images with medians > 10 m between 2.1 and 7.3 s after START** (one:
  median 43.3 m, max 49.5 m). The 2.5 m session had **14 empty images between
  1.4 and 8.2 s after START**.

**Warm-up artefact:** milestone 1 showed the same pattern (about 43 m in the
first 5 s). AUTOMATIC depth is unreliable for roughly the first 10 s of a
session; the 4.75 m outlier was the first sample, taken 10 s after START. Any
use of ARCore depth should discard an initial warm-up period.

## D. RAW depth and confidence

| Distance | Median | Mean | SD | Range | Median abs. error | Outliers | Raw frames per sample |
|---|---|---|---|---|---|---|---|
| 0.5 m | 0.588 m | 0.600 m | 6.1 cm | 0.492-0.703 m | 8.8 cm | 0 | 14-29 |
| 1.0 m | 0.987 m | 0.982 m | 8.9 cm | 0.852-1.105 m | 7.3 cm | 0 | 19-27 |
| 1.5 m | 1.508 m | 1.494 m | 18.2 cm | 1.212-1.769 m | 10.9 cm | 0 | 19-31 |
| 2.0 m | 2.024 m | 2.074 m | 15.6 cm | 1.943-2.429 m | 5.5 cm | 2 | 6-27 |
| 2.5 m | 2.656 m | 2.665 m | 11.6 cm | 2.542-2.882 m | 15.6 cm | 0 | 6-22 |

Whole-image raw statistics during the sample windows:

| | 0.5 m | 1.0 m | 1.5 m | 2.0 m | 2.5 m |
|---|---|---|---|---|---|
| Valid pixels (median) | 99.5% | 99.9% | 99.6% | 98.9% | 99.2% |
| Confidence >= 128 among valid | 50% | 80% | 83% | 55% | 51% |
| **Valid and >= 128, of all pixels** | **47.8%** | **79.7%** | **82.9%** | **54.2%** | **50.5%** |
| Raw images: with data / empty / repeated | 394 / 58 / 1,477 | 323 / 54 / 1,070 | 213* / 210* / 1,024* | 272 / 338 / 1,318 | (session totals) |

\* The 1.5 m row is the session total, including idle time after the last
sample.

Low-confidence centre samples (median confidence < 128) per distance:
0.5 m: 7 of 13; 1.0 m: 0; 1.5 m: 0; 2.0 m: 2; 2.5 m: 1.

The categories are kept separate:
- **zero depth** is invalid and excluded everywhere;
- **low confidence** is valid depth with confidence < 128, analysed separately
  below;
- **empty and repeated raw images** are never counted as measurements.

## E. Accuracy statistics (48 samples, against nominal distance; no calibration fitted)

| Output | MAE | RMSE | Mean relative error | Median abs. error | Max abs. error | Bias |
|---|---|---|---|---|---|---|
| **AUTOMATIC** | 17.4 cm | **42.5 cm** | 13.8% | 9.2 cm | **274.7 cm** | +12.9 cm |
| **RAW** | 11.5 cm | 14.9 cm | 10.6% | 7.7 cm | 42.9 cm | +6.8 cm |

| Nominal | AUTOMATIC median | RAW median |
|---|---|---|
| 0.5 m | 0.592 m (+9.2 cm, +18.4%) | 0.588 m (+8.8 cm, +17.6%) |
| 1.0 m | 0.988 m (-1.2 cm, -1.2%) | 0.987 m (-1.3 cm, -1.3%) |
| 1.5 m | 1.510 m (+1.0 cm, +0.7%) | 1.508 m (+0.8 cm, +0.5%) |
| 2.0 m | 2.045 m (+4.5 cm, +2.2%) | 2.024 m (+2.4 cm, +1.2%) |
| 2.5 m | 2.676 m (+17.6 cm, +7.0%) | 2.656 m (+15.6 cm, +6.2%) |

Effect of filtering by centre confidence (an evaluation of a filter, not a
calibration):

| Subset | RAW | AUTOMATIC |
|---|---|---|
| centre confidence >= 128 (n = 38) | MAE 9.8 cm, RMSE 12.5 cm, **MRE 8.1%**, max 29.6 cm, bias +3.8 cm | MAE 10.4 cm, MRE 8.3%, max 31.9 cm |
| centre confidence < 128 (n = 10) | MAE 17.9 cm, MRE 20.1%, max 42.9 cm, bias +17.9 cm | MAE **44.2 cm**, MRE 34.4%, max **274.7 cm** |

**Interpretation limits:**
- **Phone movement.** ARCore's pose shows the viewing direction changed
  between samples by up to **57-62 deg at 0.5-1.5 m** (hand-held), but only
  **7 deg at 2.0 m** and **21 deg at 2.5 m** (steadier).
  - So at 0.5-1.5 m, the per-sample spread is an **upper bound** that mixes
    hand motion with ARCore error.
  - At 2.0 m, the camera barely rotated, and the pose-compensated spread
    (15.5 cm) equals the raw spread. **That spread is therefore ARCore's own
    error, dominated by two low-confidence samples, not hand motion.**
- **The +9 cm at 0.5 m and +16-18 cm at 2.5 m** could come from the nominal
  ground truth, from near and far depth weakness, or from both. They cannot be
  separated.

## F. Tracking reliability

- All sessions reached TRACKING within 0.9-1.4 s. Pose ran at **30.0 Hz**.
- No tracking loss occurred during either loop, any of the 48 distance
  samples, or the 9.7-minute thermal run (100% TRACKING).
- Losses outside those periods:

| Time | Reason | Duration |
|---|---|---|
| 87 s, loop-1 log | `INSUFFICIENT_LIGHT` / `INSUFFICIENT_FEATURES` | 1.5 s |
| 82.6 s, loop-2 log | `INSUFFICIENT_LIGHT` then `INSUFFICIENT_FEATURES` | until the session was paused |

Pose stability says nothing about depth accuracy, so they are reported
separately.

## G. Loop endpoint residual (not a complete drift measurement)

The target was 5 m; the operator chose a whole-room loop.

| Attempt | Duration | Path | Farthest from start | **End offset** | **Rotation diff.** | Losses | Pose rate |
|---|---|---|---|---|---|---|---|
| 1 | 50.5 s | 7.89 m | 3.17 m | **5.9 cm** (0.74% of path) | **5.8 deg** | 0 | 30.0/s |
| 2 (whole room) | 61.1 s | 9.63 m | 2.60 m | **3.4 cm** (0.35% of path) | **11.1 deg** | 0 | 30.0/s |

- Offsets include **unmeasured hand re-placement error** at the end mark (the
  placement test was not run). They are upper bounds on drift, **not drift
  measurements**.
- Residuals were recomputed from the saved start and end poses (5.9 / 3.4 cm),
  matching the logged values.
- The path is the sum of 30 Hz pose steps and includes hand motion.
- Camera height was not recorded.

## H. Ten-minute unplugged thermal test

Log `probe_20261202_115844`, session 1, unplugged throughout.

| Item | Result |
|---|---|
| Start | battery 40%, **35.7 C** (started about 2 min after the cool-down instruction, so not cooled), thermal NONE |
| Thermal status | LIGHT at 33 s, MODERATE at 193 s, **SEVERE at 474 s (7 min 54 s)** |
| End | 579 s (9 min 39 s), battery **35%** (-5 points), **37.5 C** |
| Probe CPU / frame rate | median 142% of one core (max 180%) / median **30.0 fps** (min 28.9): no throttling visible in frame rate |
| Tracking | 100% TRACKING |
| Raw depth | 153 images with data, **4,976 empty**, 12,200 repeated. The phone was mostly still, so raw depth was mostly empty |

**Result: not thermally stable for 10 minutes.** Two deviations are recorded,
not hidden:
- the run continued about 105 s past SEVERE;
- it began warm.

Battery fell 5 points in 9.7 minutes. Projecting full-charge runtime from that
would be an unverified extrapolation.

## I. Comparison with milestone 1

| Finding | Milestone 1 | Milestone 2 |
|---|---|---|
| Distance samples with ground truth | 1 (1.20 m -> 1.165 m) | **48** over 0.5-2.5 m (nominal truth) |
| Accuracy | n = 1 | RAW MAE 11.5 cm / 10.6% overall. **8.1%** when centre confidence >= 128 |
| Confident raw coverage | 0-32% | **48-83%** (textured target, good light, motion) |
| AUTOMATIC gross errors | about 43 m once (first 5 s) | **4.75 m sample at 2.0 m; images with median > 10 m (max pixel 49.5 m) and empty images in the first 2-8 s of sessions** |
| Raw needs motion | yes | yes (thermal run: 4,976 empty vs 153 with data) |
| Low-light / low-texture loss | yes | yes (outside the tests) |
| Loop drift | not measured | **endpoint residual 3.4-5.9 cm** over 7.9-9.6 m (drift not separable from re-placement) |
| Thermal | SEVERE in 1.5-2.3 min (warm, charging) | **SEVERE in 7.9 min unplugged** (started at 35.7 C) |

## J. Limitations

- **Nominal ground truth.** No exact tape readings at any distance. Errors
  include any nominal-vs-actual difference.
- Hand-held sampling with up to about 60 deg of view change at 0.5-1.5 m.
  Pose compensation is valid only at 2.0 m (7 deg).
- Probe v0.3 records one aggregated value per SAMPLE. It does not record, per
  sample, the AUTOMATIC mean, centre high-confidence share, or empty raw
  frames in the window. Whole-image statistics and session totals were used
  instead.
- Loop offsets include unmeasured re-placement error; camera height was not
  recorded.
- The thermal run started warm, lasted 9.7 min, and continued past SEVERE.
- One room, one device, one day. Nothing was measured beyond 2.5 m.

## K. Recommendation on production integration

**Methodology note.** The approved FYP architecture (README.md,
ARCHITECTURE.md, CLAUDE.md section 2) streams camera frames to a laptop and
uses **MiDaS** for depth. Making ARCore the primary depth and/or pose source
would change the proposal's sensing method and research contribution. **It
requires supervisor approval before Phase 5 work begins.** The MiDaS
metric-depth experiment (PHASE4B_M3_METRIC_DEPTH_EXPERIMENT.md) is relevant
evidence for that discussion.

**Do not integrate yet.** If ARCore is pursued, use this architecture:
- **use ARCore pose** (strong: 0 losses, 3-6 cm loop closure);
- **use RAW depth only, gated by confidence >= 128** (about 8% relative error
  on gated samples over 0.5-2.5 m);
- **do not use AUTOMATIC depth for mapping**: it produced a 2.75 m sample
  error, whole-image medians above 10 m, and empty frames, concentrated in
  the first seconds of sessions.

Blocking issues before any production work:
1. **Thermal.** SEVERE in under 8 minutes. It needs duty-cycling or a reduced
   load, and a proper cool-start re-test.
2. **Depth needs motion and texture.** A stationary or blank-wall view yields
   no new depth.
3. **Exact-tape validation.** The accuracy figures rest on nominal distances.
   One short repeat with exact readings, the phone on a support and no
   rotation, would turn "about 8%" into a defensible number.

Recommended next step: **approve or reject this pose + gated-raw design in
principle**, then do that one exact-tape and cool-start session before any
integration code.

## Evidence

`~/FYP-data/phase4_evidence/phase4b_arcore_controlled/`:
- `logs/` (probe logs from today);
- `ground_truth.jsonl` (verbatim operator statements);
- `analyse_distances.py`, `distance_analysis.txt`, `confidence_vs_error.txt`;
- `loop_attempt1.txt`, `loop_attempt2.txt`, `thermal_analysis.txt`;
- `previous_logs.sha256`: all 7 milestone-1 logs verified **unchanged**;
- `verify_claims.py` / `verification.txt`: independent re-verification of every figure;
- `sparse_pointcloud.py` / `sparse_pointcloud.txt`: see `PHASE4B_POINT_CLOUD_FEASIBILITY.md`.

No images were captured, and nothing was committed.
