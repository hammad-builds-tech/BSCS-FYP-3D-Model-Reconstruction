# Phase 4B -- ARCore point-cloud feasibility (offline, from saved evidence)

Date: 2 Dec 2026. Branch `phase-4-android`. Analysis only: no code, phone or
production change.

## Recommendation for Phase 5: **NO-GO (not ready to begin)**

The saved evidence supports the **depth + camera-to-world pose chain at
sample level**. It does **not** support a validated point cloud, because **no
per-pixel depth or confidence frames were ever saved**.

Phase 5 integration should start only when all four conditions hold. Then the
recommendation becomes **CONDITIONAL GO**:

1. **Supervisor approval** of the methodology change (section 7).
2. **A dense raw-depth capture experiment** (section 6) shows that
   multi-frame accumulation produces coherent geometry: planar targets flat
   to a few cm, walls aligned across frames, sensible free space.
3. **Exact-tape ground truth** with the phone on a support, replacing the
   nominal distances used so far.
4. **A cool-start thermal run and a load plan.** The phone reached SEVERE in
   7 min 54 s from a warm start.

## 1. What evidence exists (inspected, not assumed)

Location: `~/FYP-data/phase4_evidence/phase4b_arcore_controlled/` (outside
Git), plus milestone 1 in `.../phase4b_arcore_probe_20261128/`.

| Data | Present? | Detail |
|---|---|---|
| Per-pixel RAW depth frames | **NO** | Probe v0.3 logs statistics only; no image or array files exist in any evidence folder |
| Per-pixel confidence maps | **NO** | Only an 8-bin whole-image histogram per analysed image |
| AUTOMATIC depth frames | **NO** | Statistics only |
| Whole-image depth statistics | yes | 2,927 records: size, format, strides, valid %, min / median / p90 / max, confidence histogram, `depth_ts`, `frame_ts` |
| Centre-box depth per SAMPLE press | yes | 48 analysed samples: raw and smoothed medians of the central 16x9 px box; centre confidence median |
| Camera poses | yes | 33,479 poses at 30 Hz: translation (m), quaternion [x, y, z, w], `frame_ts`, Android camera timestamp |
| Camera intrinsics | yes | CPU 640x480 (fx 447.58, fy 449.47, cx 317.87, cy 239.92) and texture 1920x1080. **Depth intrinsics are derived** (texture x1/12: fx about 111.9, fy about 112.4, cx about 79.6, cy about 45.1), not reported by ARCore |
| Tracking states and failure reasons | yes | every transition |
| Ground truth | partial | **nominal** distances 0.5 / 1.0 / 1.5 / 2.0 / 2.5 m from the operator; no exact tape readings |

**Consequence: a dense point cloud cannot be built or validated from this
evidence.** The requested assessments therefore take two forms: what can be
done at sample level, and what is missing.

## 2. Method (what was possible)

Script: `sparse_pointcloud.py`; output: `sparse_pointcloud.txt`.

For each SAMPLE press, one world point is formed:

    X = mean camera position over the sample window
        + (mean viewing direction) * d

- The viewing direction is camera -Z in ARCore's OpenGL convention, rotated
  by the logged quaternion.
- `d` is the raw centre median. ARCore depth is optical-axis Z (documented),
  and the centre box lies within about 0.4 px of the derived depth principal
  point, so the ray is taken as the optical axis.
- Points are never merged across sessions: each session is a separate ARCore
  world.

Tests:

1. **Frame association.** Does every depth record's `frame_ts` match a
   logged TRACKING pose?
2. **Along-view-axis consistency.** For a flat target facing the camera,
   every point should sit at the same position along the mean viewing
   direction. Its spread is compared with the spread of the depth values
   alone. If pose and depth agree, camera motion visible in the pose should
   cancel motion-induced depth changes.
3. **Plane fitting.** Attempted, then **rejected as invalid** (section 3).

## 3. Results

| Nominal | Points | Depth-only SD | Pose + depth SD (all) | Pose + depth SD (centre conf >= 128) | Frame association |
|---|---|---|---|---|---|
| 0.5 m | 13 | 6.1 cm | 6.0 cm | **5.6 cm** (6 pts) | 223/223 |
| 1.0 m | 9 | 8.9 cm | **6.0 cm** | **6.0 cm** (9) | 168/168 |
| 1.5 m | 8 | 18.2 cm | **7.9 cm** | **7.9 cm** (8) | 160/160 |
| 2.0 m | 9 | 15.6 cm | 16.3 cm | **4.8 cm** (7) | 202/202 |
| 2.5 m | 9 | 11.6 cm | 11.0 cm | **6.9 cm** (8) | 160/160 |

**Findings:**
- **Frame association is exact.** 913/913 depth records share a `frame_ts`
  with a TRACKING pose. RGB, depth and pose come from the same ARCore frame.
- **Pose and depth are mutually consistent.** Where the hand moved the camera
  (1.0 m and 1.5 m, up to about 60 deg of view change), adding the pose
  **reduced** the spread: 8.9 to 6.0 cm and 18.2 to 7.9 cm. The motion in the
  pose explains the motion in the depth. This is the expected behaviour if
  camera-to-world transformation is applied correctly.
- **Confidence filtering removes the remaining inconsistency.** At 2.0 m,
  where the phone barely rotated (7 deg), the spread was depth error
  dominated by two low-confidence samples. Filtering to centre confidence
  >= 128 cut it from 16.3 to **4.8 cm**. **With filtering, every distance is
  within 4.8-7.9 cm.**
- **Plane fit rejected.** The singular values show the points are nearly
  collinear at 0.5 m (s2/s1 = 0.088). Elsewhere the smallest axis is not
  clearly separated from the others: for example 0.071 vs 0.167 at 1.0 m. Nine
  hand-held centre points along a sideways slide do not define a target plane,
  so fitted "thickness" and "normal" values would be meaningless. They are
  **not** reported as results.
- **Camera-to-target distance along the mean axis** (1.30 m at 1.5 m nominal,
  and so on) mixes oblique rays when the view rotates, so it is **not** used
  as an accuracy figure. Accuracy is reported in
  PHASE4B_ARCORE_CONTROLLED_EXPERIMENT.md.

## 4. Assessment of the requested criteria

| Criterion | Status | Basis |
|---|---|---|
| Depth coverage | **Partially verified** | Whole-image raw valid 98.9-99.9% while moving; 0% while still (milestone 1); 4,976 empty vs 153 with data in a mostly-still 10-min run |
| Confidence filtering | **Verified at sample level** | conf >= 128 share of all pixels 48-83%; filtering cuts RAW MRE from 10.6% to 8.1% and pose+depth spread to 4.8-7.9 cm. Per-pixel filtering in a cloud: **not tested** (no maps) |
| Outliers | **Verified (statistics)** | RAW max sample error 43 cm. AUTOMATIC: a 4.75 m sample, whole-image medians > 10 m and empty images in the first 2-8 s of sessions (warm-up). Per-pixel outlier rate: **not tested** |
| Frame association | **Verified** | 913/913 depth records match a pose `frame_ts`; depth timestamps differ from frame timestamps by about 1.5 ms typical (milestone 1) |
| Camera-to-world pose use | **Verified at sample level** | Pose compensation reduces spread where the camera moved (section 3) |
| Multi-frame accumulation produces coherent geometry | **NOT TESTED** | Needs per-pixel depth from many frames (section 6). One point per sample cannot show surfaces, edges, walls or free space |
| Depth intrinsics | **Partially verified** | Derived from texture intrinsics; ARCore does not report them. They differ 2.0-2.8% from Camera2 calibration (milestone 1) |

## 5. Limitations

- **No dense data.** All statements about point clouds are inferences from
  one centre point per sample.
- **Nominal ground truth.** No exact tape readings.
- **Window averaging.** Each point uses window-averaged pose and median
  depth, not per-frame pairs.
- **Target orientation assumed.** The target normal is assumed to equal the
  mean viewing direction; it was not measured.
- **Scope.** One room, one device, one day, 0.5-2.5 m only.

## 6. Experiment required to validate a point cloud

1. **Probe change** (needs approval; not done here). On every **fresh raw
   image with data**, save the 160x90 uint16 depth (28.8 KB), the 160x90
   confidence (14.4 KB), `frame_ts` / `depth_ts`, the pose, and the image
   intrinsics. Use app-private storage, at most about 5 frames/s, with no RGB
   images.
2. **Capture.** A slow walk past 2-3 **measured planar targets** (a wall and
   a door at tape-measured positions) and one corner, under good light, with
   the phone **cool and unplugged**, for 60-90 s.
3. **Offline analysis.**
   - Back-project with the derived depth intrinsics.
   - Transform with the per-frame pose.
   - Filter: confidence >= 128, depth 0.5-5 m, fresh frames only, and discard
     the first 10 s.
   - Voxel-accumulate.
   - Report: planarity of each target (RMS to plane), the angle between
     walls, the distance between parallel surfaces against tape, outlier rate
     per frame, and coverage per voxel. Also project a 2D occupancy slice.

## 7. Consistency with the FYP methodology

- The approved architecture (CLAUDE.md section 2, README.md,
  ARCHITECTURE.md) is: **phone camera -> Wi-Fi -> FastAPI -> MiDaS -> ROS 2 ->
  Nav2**. ARCore appears in none of those documents, and this analysis does
  not change them.
- PHASE4B_M3_METRIC_DEPTH_EXPERIMENT.md showed that MiDaS calibrated to metric
  depth does not generalise across scene changes (13-23% error).
- Using **ARCore pose and/or depth as the primary source** moves depth and
  pose estimation onto the phone, changes what the laptop does, and changes
  the project's research contribution. It is a **methodology change requiring
  supervisor approval**.
- One option to discuss is a hybrid: ARCore pose and confidence-gated raw
  depth for metric geometry, with MiDaS retained as the documented baseline
  or for dense relative depth. Its benefit is **not** demonstrated here.

## 8. Evidence files

| File | Content |
|---|---|
| `verify_claims.py`, `verification.txt` | Independent re-verification of all reported figures |
| `sparse_pointcloud.py`, `sparse_pointcloud.txt` | This analysis |
| `distance_analysis.txt`, `confidence_vs_error.txt` | Accuracy statistics |
| `logs/*.jsonl` | Raw probe logs (outside Git) |
