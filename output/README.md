# CameraTrack Studio

CameraTrack Studio is a native Android app (Kotlin, Jetpack Compose, OpenGL ES 3) that turns a
phone into a **6DOF camera motion-capture device**. It records the phone's position and
orientation relative to a user-defined **POSITION 1**, shows it live in a 3D viewport, plays
recordings back on an editable timeline, and exports them as an animated camera for Blender and
other 3D tools (FBX, a Blender Python script, CSV, JSON, BVH) and as **VMD camera motion for
MikuMikuDance**.

Primary target: Samsung Galaxy S24 FE (Android 14+). Minimum: Android 12 (API 31).

> **Validation status.** The tracking math, recording format, processing and every exporter are
> covered by automated tests, and the exported FBX / Python / BVH files were imported into real
> **Blender 5.3.1** and checked frame by frame (33/33 passed); the VMD camera export was imported with the
> mmd_tools add-on (11/11 passed). **The app has not been run on a
> physical phone or an emulator in this build environment** (no device and no hardware
> virtualization were available). Real-world tracking quality on the S24 FE has therefore not been
> measured. See [TEST_REPORT.md](TEST_REPORT.md).

## Deliverables

| File | Description |
|---|---|
| `output/CameraTrackStudio.apk` | Debug build (`com.cameratrack.studio.debug`), installable next to release |
| `output/CameraTrackStudio-release.apk` | Release build, R8-minified, signed with the project release key |
| `output/CameraTrackStudio.aab` | Release Android App Bundle (Play Store upload format) |
| `README.md` | This file |
| `TECHNICAL_DOCUMENTATION.md` | Architecture, coordinate systems, tracking, file formats, export math |
| `LICENSES.md` | Third-party licences and terms |
| `TEST_REPORT.md` | What was tested, how, and the results; what still needs a device |

Install: `adb install output/CameraTrackStudio-release.apk` (or the debug APK).

## How it tracks

- **Position + orientation (6DOF):** Google **ARCore** visual-inertial odometry (camera image +
  IMU). Requires a device certified for ARCore and *Google Play Services for AR* (the app offers
  to install it). ARCore is the only source of position; the app never integrates the
  accelerometer twice to invent position.
- **Between camera frames:** orientation is propagated with the gyroscope so the output can run at
  60–120 Hz. Every such sample is flagged `IMU_PROPAGATED`. Position is not extrapolated more than
  50 ms; beyond that it is held and flagged `POSITION_HELD`.
- **Without ARCore (unsupported device / camera denied):** 3DOF orientation-only mode from the
  gyroscope + accelerometer (optionally the magnetometer). Position stays at the origin and every
  sample is flagged `ORIENTATION_ONLY`. The UI says so explicitly.
- **Tracking states:** INITIALIZING, TRACKING, LIMITED, RELOCALIZING, LOST, UNSUPPORTED — shown with
  colour **and** text. Uncertain intervals are marked in the data and on the timeline; nothing is
  interpolated silently.

## Workflow

1. Launch, grant camera access. (Optional: **CALIBRATE** runs an 8-step guided check.)
2. Point the camera at a lit, textured area and move slightly until the status shows **TRACKING**.
3. Hold the phone where the shot begins and press **RECENTER** → “POSITION 1 ESTABLISHED”.
   That pose becomes the origin (0,0,0) with identity rotation. All recorded poses are
   `T_relative = inverse(T_P1) × T_current`.
4. Press **REC**. Position 1 is locked while recording. **PAUSE/RESUME** creates a marked cut
   (`RESUME_CUT`); paused time is excluded from the timeline.
5. Press **STOP**. The take is already on disk (it was written and checkpointed while recording);
   rename it, open it, or discard it.
6. In the session screen: play/pause/stop, frame and sample stepping, scrubbing, 0.25×–4× speed,
   loop, IN/OUT markers, translation and rotation curves, sample inspector, RAW / SMOOTH /
   CINEMATIC processing (non-destructive) with RAW comparison.
7. **EXPORT**: choose formats, 24/25/30/50/60 fps, m/cm/mm (+ scale), Blender / Unreal / Unity /
   Y-up / custom axes, full take or IN–OUT range, horizon levelling, interpolation, processing.
   Files can be shared or saved anywhere with the system file picker.

### Using the VMD in MikuMikuDance / mmd_tools

Select **VMD** in the export dialog. The file contains camera motion only (model name
"カメラ・照明"), one key per MMD frame at **30 fps** (MMD's fixed rate), linear interpolation.
Position 1 becomes the MMD origin; 0.08 m = 1 MMD unit by default (the mmd_tools standard), so
load it in MMD with *File → Load motion data* on the camera, or in Blender with mmd_tools
*Import → MMD Motion (.vmd)* at scale 0.08. Turn on *Level horizon* so the MMD floor stays level.
The view angle is the vertical FOV in whole degrees (MMD's resolution).

### Using the FBX in Blender

`File → Import → FBX`, select the file. The result is a camera object named after the session with
one keyframe per exported frame; the scene frame rate is set by the importer. **Blender's FBX
importer does not change the scene frame range** — set *End* to the number of frames shown in the
export dialog (or use the `.py` export, which sets the range, fps, camera and keys itself:
`Scripting → Open → Run Script`).

## Building

Requirements: JDK 17+ (built with JDK 21), Android SDK platform 36 and build-tools 36.0.0.

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew test                 # 64 JVM unit tests (core module)
./gradlew :app:assembleDebug   # debug APK
./gradlew :app:assembleRelease :app:bundleRelease   # release APK + AAB
```

### Release signing

Release builds are signed when `keystore/keystore.properties` exists (this directory is
git-ignored; the key used for the supplied binaries is **not** in the repository):

```properties
storeFile=keystore/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without that file the release build is produced unsigned. For Play Store distribution use Play App
Signing with your own upload key.

### Blender validation (optional)

```bash
python -m venv venv && venv/bin/pip install bpy   # Blender as a Python module
./gradlew :core:test                               # writes core/build/test-exports/
venv/bin/python tools/blender_validate.py core/build/test-exports
# VMD through the mmd_tools add-on (folder containing the mmd_tools package):
venv/bin/python tools/vmd_mmdtools_validate.py /path/to/addons core/build/test-exports
```

## Repository layout

```
core/     Pure Kotlin/JVM: math, tracking pipeline, recording format, playback,
          processing, coordinate conversion, exporters (FBX/py/CSV/JSON/BVH) + tests
app/      Android app: sensors, ARCore, recorder, storage (Room), OpenGL viewport, Compose UI
tools/    blender_validate.py (independent Blender import check)
validation/ Blender validation report and one synthetic sample export set
output/   Built APKs/AAB and documentation copies
```

## Known limitations

- Not yet tested on a physical device (see above). Values like default smoothing presets were
  chosen from first principles and may need tuning on real footage.
- Tracking quality is bounded by ARCore: textureless/dark/reflective scenes, fast motion and
  covering the camera cause LIMITED/LOST tracking; long takes drift slowly. Loop closure can
  correct drift only when the operator physically returns to Position 1.
- Rates above the camera frame rate (30 or 60 fps depending on the device's ARCore camera
  configuration) contain gyro-propagated orientation; their position is extrapolated ≤50 ms.
- Recording stops capturing when the app leaves the foreground (Android releases the camera); the
  take is auto-paused and checkpointed and can be resumed or stopped. No background recording /
  foreground service by design.
- The activity is locked to landscape. On Android 16+ large-screen devices (tablets/foldables) the
  system may ignore the fixed orientation.
- Blender's FBX importer does not set the scene frame range (see above).
- BVH is a skeletal format: it imports as a one-bone armature, not a camera.
- VMD is always 30 fps and stores the view angle in whole degrees; MMD has no notion of
  tracking quality, so uncertain intervals are exported as ordinary keys.
- The camera field of view is taken from ARCore intrinsics (the tracking camera image), which can
  differ from the main photo camera; it can be overridden at export.
- The on-device FBX self-check is structural; full semantic validation was done with Blender on the
  development machine.
