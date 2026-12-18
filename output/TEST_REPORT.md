# CameraTrack Studio – Test Report

Build date: 2026-12-18 · App version 1.0.0 (versionCode 1)

## Summary

| Area | Method | Result |
|---|---|---|
| Unit tests (math, tracking, recording, playback, processing, export) | JUnit on the JVM, `./gradlew test` | **58 / 58 passed** |
| Exported files in real Blender | Blender 5.3.1 (`bpy`), `tools/blender_validate.py`, 10 trajectories × FBX, `.py`, BVH | **30 / 30 passed** – max position error 0.001 mm, max rotation error 0.0000° |
| Android build | `assembleDebug`, `assembleRelease` (R8), `bundleRelease` | Pass, release APK signature verified with `apksigner` |
| Android Lint | `lintDebug` | 0 errors, 5 warnings (cosmetic; listed below) |
| **Physical device (Galaxy S24 FE or other)** | – | **NOT PERFORMED** – no device available |
| Emulator | – | **NOT PERFORMED** – no hardware virtualization in the build environment; ARCore motion tracking cannot be meaningfully tested in an emulator anyway |

Nothing in this report should be read as a measurement of real-world tracking accuracy. All motion
data used in tests is synthetic (analytically generated trajectories), clearly separated from the
app: the app itself never generates, simulates or plays back synthetic motion.

## 1. Unit tests (58)

Run: `./gradlew test`. All 58 pass (JDK 21).

**MathTest (14)** – quaternion multiplication vs. matrix product and known value, inverse and
normalisation, vector rotation vs. matrix, matrix↔quaternion round trip, SLERP endpoints / midpoint /
shortest path, rotation-vector small angles, Euler round trip for all 6 orders, Euler unwrapping,
4×4 multiplication and rigid inverse, pose inversion, relative pose `inverse(T₁)·T₂`,
pitch/yaw/roll conventions, horizon levelling removes heading only.

**ReferenceFrameManagerTest (6)** – Position 1 at origin with identity; movement after RECENTER
expressed in the Position 1 camera frame; rotation after RECENTER; locked reference cannot be
recentered/reset; initial tilt captured; anchor keeps the reference attached when the ARCore world
frame shifts (relocalization).

**OrientationTrackerTest (4)** – constant-rate quaternion integration, gravity initialisation and
tilt correction, gyro bias estimation while stationary, large gaps not integrated.

**TimestampAndStreamTest (3)** – same-clock streams not shifted, different clock offset, gap /
duplicate / ordering detection.

**TrackingStateManagerTest (2)** – state machine transitions, UNSUPPORTED and orientation-only.

**TrackingPipelineTest (5)** – output rate and Position 1; gyro propagation between camera frames;
tracking loss holds position and marks UNCERTAIN, recovery flagged; 3DOF fallback never reports
position; display rotation maps device to camera frame.

**RecordingTest (5)** – every field and order preserved through the binary format; metadata JSON
round trip; **30 minutes at 120 Hz (216 000 samples)** written and read back; crash in the middle of
a record is recoverable (partial record dropped, rest intact); foreign files rejected.

**PlaybackTest (5) / ProcessingTest (4)** – pose at sample times exact, interpolation between;
cubic passes through samples; transport play/pause/stop/loop/speed/markers; frame and sample
stepping; duplicate timestamps excluded; RAW is identity and input untouched; smoothing reduces
noise while preserving timing and Position 1; smoothing does not cross discontinuities; loop closure
returns to Position 1.

**CoordinateConverterTest (5) / ExportTest (5)** – Blender, Unity and Unreal axis mapping on known
motions (forward, right, up, yaw, pitch, roll); conversion preserves rigid motion; custom mapping
equals Blender preset when configured so; FBX write → parse → on-device self-validation; CSV and
JSON exports (JSON round trip); BVH and Blender-script structure; resampler fps / range / levelling;
generation of the Blender validation set.

## 2. Blender validation (30)

`ExportTest.generateBlenderValidationSet` writes 10 synthetic takes, each exported as FBX, Blender
Python and BVH, to `core/build/test-exports/`:

| Case | Motion | fps | Unit |
|---|---|---|---|
| forward_50fps | 1 m forward (−Z of Position 1) | 50 | m |
| right_30fps | 1 m right | 30 | m |
| up_30fps | 1 m up | 30 | m |
| yaw_left_30fps | 90° yaw left | 30 | m |
| tilt_up_30fps | 45° pitch up | 30 | m |
| roll_right_30fps | 30° roll | 30 | m |
| spin_60fps | full 360° yaw (continuity) | 60 | m |
| walk_turn_30fps_m | combined walk + turn + tilt | 30 | m |
| walk_turn_24fps_cm | same | 24 | cm |
| walk_turn_25fps_mm | same | 25 | mm |

`tools/blender_validate.py` imports each file into a fresh Blender 5.3.1 scene and, for every frame,
compares the camera's `matrix_world` with an **independently derived** expectation
(`location = (x, −z, y) · scale`, `rotation = Rx(90°) · R_recording`), checks the scene fps, that
the camera starts at Position 1 and actually moves, and that BVH imports as an animated armature.

Result: **30 / 30 PASS**, max position error ≤ 0.001 mm, max rotation error 0.0000°.
Full log: `validation/blender_validation_report.txt`. One complete sample set is in
`validation/samples/` (synthetic data).

Observation: Blender's FBX importer sets the scene fps but leaves the frame range at 1–250; this is
Blender behaviour and documented in the README. The `.py` export sets the range.

## 3. Android build and static checks

- Debug APK, release APK (R8 minified + resource shrinking) and AAB build successfully.
- `apksigner verify`: release APK signed (APK Signature Scheme v2), certificate *CN=CameraTrack Studio*.
- Manifest: only `android.permission.CAMERA`; ARCore and gyroscope declared not required.
- Lint warnings remaining: Compose modifier-parameter order in one component; fixed orientation
  ignored on Android 16 large screens; `mipmap-anydpi-v26` folder naming; `usableSpace` hint;
  KTX `createBitmap` suggestion. None affects behaviour on the target phone.

## 4. Not tested – required on a physical device

The following require an ARCore-certified phone (ideally the Galaxy S24 FE) and have **not** been done:

1. ARCore session start, camera configuration selection (60 fps), intrinsics.
2. Real tracking accuracy: tape-measure tests (1 m forward/right/up), 90° rotations, return-to-start
   drift over 1, 5 and 30 minutes.
3. Achieved sample rates at 30/60/90/120 Hz targets and CPU/thermal/battery behaviour during long takes.
4. Tracking loss and relocalization in real conditions (covering the lens, dark room, white wall).
5. Lifecycle: home button / incoming call during recording, process death and recovery on restart.
6. Permission flows (deny, deny permanently, grant from settings).
7. UI usability on the device screen, OpenGL viewport performance and gestures.
8. End-to-end: record on the phone → export FBX → import in Blender → compare with the real move.

Suggested acceptance procedure: mark Position 1 on the floor, RECENTER, walk a measured 2 m square
returning to the mark, export FBX (cm), import in Blender and measure the closing error and the side
lengths.
