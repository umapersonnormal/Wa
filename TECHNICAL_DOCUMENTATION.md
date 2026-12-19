# CameraTrack Studio – Technical Documentation

## 1. Architecture

Two Gradle modules:

| Module | Type | Responsibility |
|---|---|---|
| `core` | Kotlin/JVM library, no Android dependencies | Math, tracking pipeline, reference frame (Position 1), sample file format, session metadata, playback, processing, coordinate conversion, all exporters (FBX, Blender .py, CSV, JSON, BVH, VMD). 100 % unit-testable on the JVM. |
| `app` | Android application | Sensors, ARCore, recorder thread, Room database + file storage, OpenGL ES viewport, Compose UI, sharing/SAF export. |

```
 SensorEngine (HandlerThread) ──┐                         ┌─> TrackingEngine.live (StateFlow → UI, 10 Hz)
                                ├─> TrackingPipeline ─────┤
 ARCoreTracker (own thread,     │   (core, synchronized)  ├─> MotionRecorder (sample sink → writer thread → .ctrk)
   headless EGL, BLOCKING) ─────┘                         └─> ViewportScene (live pose, trajectory) → GL thread
```

Main app classes (`app/src/main/kotlin/com/cameratrack/studio`):

- `core/sensor/SensorEngine` – registers accelerometer, gyroscope, magnetometer, rotation vector,
  game rotation vector, gravity, linear acceleration at the fastest rate on a dedicated
  high-priority `HandlerThread`; maps timestamps to `elapsedRealtimeNanos`; monitors rate, gaps,
  duplicates and non-monotonic timestamps per stream.
- `core/tracking/ARCoreTracker` – ARCore session on its own thread with a headless EGL pbuffer and an
  OES camera texture (no camera preview is rendered). Update mode BLOCKING, camera configuration
  preferring 60 fps when supported, plane finding / light estimation / depth disabled, fixed focus.
  Delivers `displayOrientedPose` so the camera frame matches the landscape display. Creates an ARCore
  **anchor** at Position 1.
- `core/tracking/TrackingEngine` – owns the pipeline, sensors and ARCore; publishes live state and
  events; RECENTER / reset Position 1.
- `core/recording/MotionRecorder` – REC/PAUSE/RESUME/STOP; samples are queued to a writer thread,
  appended to the binary file and **fsync-checkpointed every second**; metadata JSON rewritten at
  checkpoints; interruption handling.
- `storage` – Room (`projects`, `sessions` tables; schema exported to `app/schemas`, no destructive
  migration) + per-session directories.
- `rendering` – OpenGL ES 3 viewport: grid, axes, ground plane, camera model with frustum,
  forward/up vectors, Position 1 marker, trajectory, axis labels; `OrbitCamera` navigation camera
  (orbit/pan/zoom, perspective/top/front/side, follow) – independent of the tracked camera.
- `ui` – Compose screens: Capture, Calibration, Projects, Session (playback/timeline/processing/export),
  Settings, Diagnostics.

## 2. Coordinate systems

| Frame | Definition |
|---|---|
| Android device frame | Sensor frame: +X right, +Y top, +Z out of the screen in natural (portrait) orientation. |
| ARCore world | Gravity-aligned, Y up, right-handed, metres; origin where the session started; may be re-anchored by ARCore. |
| ARCore camera (display-oriented) | +X right, +Y up, −Z forward in the current display orientation. |
| **Recording frame** | The display-oriented camera frame **at Position 1**: origin = camera optical centre at RECENTER, +X right, +Y up, −Z forward, right-handed, metres. |
| Export frames | Blender, Unreal, Unity, Y-up, Custom (§6). |

Rotations are unit quaternions (Hamilton convention, x,y,z,w), camera→reference. Euler angles
are derived only for display/export and never used for computation.

### Position 1

On RECENTER the current world pose `T_P1` is stored (and an ARCore anchor created at it). Every
subsequent pose is expressed as

```
T_relative = T_P1⁻¹ · T_current        (4×4 homogeneous / Pose3D composition)
```

so the first sample is exactly position (0,0,0), identity rotation. While recording the reference
is **LOCKED**: RECENTER/reset are refused. If ARCore relocalizes and moves the anchor, the anchor
offset is tracked so that the original Position 1 frame is preserved (`ReferenceFrameManager.onAnchorUpdate`).

Display pitch/yaw/roll: `R = Ry(yaw) · Rx(pitch) · Rz(roll)` (intrinsic yaw–pitch–roll for a −Z-forward camera).

Viewport/optional export **horizon levelling**: `L = Ry(yaw₀)⁻¹ · q_P1` removes the initial pitch and
roll of Position 1 while keeping its heading; applied only to display and, if selected, to exports.
Recorded data are never levelled.

## 3. Sensor fusion and tracking states

- **ARCore pose** (camera rate, 30/60 Hz) – authoritative for position and orientation; flag `AR_POSE`.
- **Gyroscope propagation** – between camera frames the orientation is propagated from the last AR
  pose with bias-corrected gyro integration (quaternion exponential map, real `dt` from timestamps,
  dt > 100 ms not integrated). Flag `IMU_PROPAGATED`.
- **Position** is extrapolated with the last AR velocity for at most 50 ms; after that it is held
  (`POSITION_HELD`). The accelerometer is never double-integrated.
- **Orientation-only (3DOF)** fallback: complementary filter (gyro + accelerometer tilt correction,
  τ = 2 s; optional magnetometer heading only when its accuracy is reliable). Flag `ORIENTATION_ONLY`.
- **Gyro bias** is estimated while stationary.
- **Output scheduler** – samples are emitted at a fixed cadence (target 30/60/90/120 Hz) on real
  timestamps; the measured rate is reported and stored.
- **States**: INITIALIZING → TRACKING; LIMITED (ARCore paused-with-reason / insufficient features /
  excessive motion), RELOCALIZING (recovering after loss), LOST, UNSUPPORTED. Each sample stores the
  state and a confidence (0–1). Transitions produce `DISCONTINUITY` / `RECOVERED` flags and
  `UNCERTAIN` for samples during degraded tracking.

Sample flags (`SampleFlags`): `AR_POSE`, `IMU_PROPAGATED`, `ORIENTATION_ONLY`, `POSITION_HELD`,
`UNCERTAIN`, `DISCONTINUITY`, `RESUME_CUT`, `RECOVERED`.

## 4. Recording format

Each session directory `filesDir/projects/<projectId>/sessions/<sessionId>/` contains:

### `samples.ctrk` (binary, little-endian, append-only)

Header (64 bytes): magic `CTRKSMP\x01`, u16 format version (1), u16 record size (96), u32 flags,
i64 creation epoch ms, reserved.

Record (96 bytes): i64 timestamp (elapsedRealtimeNanos), i64 session time (pauses excluded),
f32 px,py,pz (m), f32 qx,qy,qz,qw, f32 pitch,yaw,roll (deg), f32 linear acceleration xyz (m/s²,
device), f32 angular velocity xyz (rad/s, device), u8 tracking state, u8 reserved, u16 flags,
f32 confidence, i64 ARCore frame sequence.

Readers honour the header's record size (forward compatible) and ignore a partially written
trailing record, which is how crash recovery works.

### `session.json`

Versioned metadata: id, name, creation time, target/measured rate, sample count, duration,
coordinate system description, Position 1 (world pose, gravity vector, levelling rotation),
camera intrinsics (focal length, principal point, image size → FOV), device info (model,
Android, ARCore version), tracking summary (seconds per state, losses, discontinuities, uncertain
samples, mean confidence), pause intervals, recovered flag.

### Database

Room tables `projects` and `sessions` (metadata copy for listing; files are the source of truth).

### Safety

- Samples are appended continuously and fsync'ed every second → at most ~1 s can be lost on
  power loss/crash.
- Uncaught exception handler flushes the recorder before the process dies.
- On next start, sessions left in RECORDING/PAUSED are repaired (trailing partial record removed,
  statistics recomputed) and marked RECOVERED. Data are never deleted automatically.
- Leaving the foreground auto-pauses and checkpoints (Android releases the camera to background apps).
- Low battery and `onTrimMemory` trigger a checkpoint.

## 5. Playback and processing

- `MotionTrack` – structure-of-arrays track with quaternion hemisphere continuity.
- Interpolation: position linear or cubic Hermite, rotation SLERP. Used only for playback display
  and for export resampling to animation frame rates. Recorded samples are never modified.
- `TimelineController` – play/pause/stop/seek, sample and frame stepping, speeds 0.25×–4×, loop,
  IN/OUT markers.
- `MotionProcessor` (non-destructive, returns a new track):
  - RAW – unchanged.
  - SMOOTH – σ 40 ms position / 30 ms rotation Gaussian + Hampel spike removal.
  - CINEMATIC – σ 300 ms / 220 ms.
  - Strength multiplier, optional loop-closure drift correction (only valid if the take ends back
    at Position 1).
  - Zero-phase and timestamp-aware; the kernel shrinks towards segment ends so Position 1 and
    segment boundaries (`DISCONTINUITY`, `RESUME_CUT`) are preserved exactly.

## 6. Export

All exporters take the same resampled frames (`Resampler`: fixed fps, optional range, optional
re-base to origin, optional levelling, processing applied) and a `CoordinateConverter`:

```
p' = M · p · scale            R' = M · R · L        (det M · det L = +1)
```

| Preset | M (rows map recording xyz) | Camera local L | Euler order |
|---|---|---|---|
| Blender | (x, −z, y) – Z up | I (Blender cameras look −Z, up +Y) | XYZ |
| Unity | diag(1, 1, −1) – Y up, left-handed | diag(1, 1, −1) (camera looks +Z) | ZXY |
| Unreal | X fwd = −z, Y right = x, Z up = y | camera looks +X, up +Z | FRotator (pitch/yaw/roll) |
| Y-up | I | I | XYZ |
| Custom | user-chosen signed axes, camera look/up axes, Euler order; validated: each axis used exactly once, look ≠ up, and det M · det L = +1 | | |

Units: metres, centimetres, millimetres, × an extra scale multiplier.

### FBX (binary 7.4)

- Written by `FbxBinary`/`FBXExporter` in `core`; structure follows the FBX 7.4 binary layout used by
  Blender's own exporter (header, FileId, CreationTime, footer, 13-byte null sentinels).
- Scene axis system: Y-up, right-handed (recording frame); `UnitScaleFactor` 100 / 1 / 0.1 for
  m / cm / mm. Importers (Blender) convert to their own axes and units.
- One `Camera` NodeAttribute + Model with animated `Lcl Translation` / `Lcl Rotation` (Euler XYZ,
  unwrapped with `compatibleEuler` to avoid ±180° flips). The camera node rotation is
  `R_rec · Ry(+90°)` to compensate FBX's +X-looking camera convention.
- Time in FBX ticks (46 186 158 000 / s); TimeMode matches 24/25/30/50/60 fps (custom otherwise).
- Field of view from ARCore intrinsics (or the export override), film aspect from image size.
- Self-check (`BlenderValidator`) re-parses the written file on the device and verifies structure,
  key counts, key times on frame boundaries, stored fps, first key = Position 1, and that every key reproduces the trajectory.

### Blender Python script

Creates a camera, sets fps, frame range, sensor fit/FOV and inserts quaternion keyframes directly in
Blender's frame (`rotation_mode = 'QUATERNION'`). Run from Blender's Text Editor.

### CSV

Raw samples: all recorded fields + flags (numeric and names) + the converted pose in the chosen
export frame. An additional `.frames.csv` lists the exact exported (resampled) frames.

### JSON

Full `session.json` metadata + every sample; can be re-imported (Projects → IMPORT JSON).

### BVH

Single root joint, channels `Xposition Yposition Zposition Zrotation Xrotation Yrotation` in the
recording frame. Limitation: BVH is skeletal; importers create an armature, not a camera.

### VMD (MikuMikuDance camera motion)

`VMDExporter` follows the MMD camera rig convention of the mmd_tools Blender add-on so that the
file behaves exactly like a camera baked by mmd_tools:

- File: header `"Vocaloid Motion Data 0002"` (30 bytes) + model name `カメラ・照明` in Shift-JIS
  (20 bytes); 0 bone keys, 0 morph keys, N camera keys, 0 light, 0 self-shadow, 0 property keys.
- Camera key (61 bytes): u32 frame, f32 distance, f32×3 location, f32×3 rotation (rad),
  24 bytes interpolation (6 curves × x1,x2,y1,y2; linear = 20,107,20,107), u32 view angle (deg),
  u8 perspective flag (0 = perspective).
- Geometry: camera pose in Blender space (`(x, −z, y)`), pivot rotation `R_cam · Rx(−90°)` as Euler
  YXZ (Blender, R = Rz·Rx·Ry), pivot = camera position − distance · look direction (distance ≤ 0,
  default 0 = pivot at the camera). VMD stores `location = (x, z, y) / unit`,
  `rotation = (rx, rz, ry)`, `distance / unit`, unit 0.08 m.
- Euler values are unwrapped frame to frame (MMD interpolates Euler angles).
- Always resampled at 30 fps; view angle = vertical FOV rounded to whole degrees.

## 7. Lifecycle, permissions, privacy

- Only the **CAMERA** permission is requested. Denied / permanently denied states are handled with
  explanation and an “Open app settings” route. No storage permission: files are in app storage and
  exported through `FileProvider` sharing or the Storage Access Framework.
- No foreground service: Android does not allow camera access from the background for this use
  case, and ARCore requires a resumed activity. Recording therefore pauses with the app, which is
  communicated to the user.
- Screen kept on while the app is visible. Cloud backup / device transfer excluded (`data_extraction_rules.xml`).
- No network access, no analytics. ARCore disclosure shown in the app (Google Privacy Policy).

## 8. Diagnostics and logging

`AppLog` keeps a 1500-entry ring buffer and a rotating log file in `filesDir/logs`. The Diagnostics
screen shows tracking state, ARCore availability/configuration/intrinsics/frame statistics, every
sensor (availability, max rate, live rate, gaps, duplicates, ordering errors, accuracy), clock
offsets, IMU–visual disagreement, gyro bias, recorder statistics, export state, memory, storage and
the log (shareable).

## 9. Performance notes

- Sensor, ARCore, writer and GL each run on their own thread; the UI observes 10 Hz state.
- Recording allocates per-sample only small objects; writes use a reusable direct buffer.
- 30 minutes at 120 Hz = 216 000 samples ≈ 20 MB on disk, tested on the JVM for write/read/repair.
- Viewport trajectory uses a bounded ring buffer and a scratch vertex buffer (no per-frame allocation).
