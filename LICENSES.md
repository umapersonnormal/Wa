# Third-party licences

CameraTrack Studio's own source code is in this repository. The following third-party components are
distributed inside the APK/AAB or were used during development.

## Bundled in the app

| Component | Version | Licence |
|---|---|---|
| Google ARCore SDK for Android (`com.google.ar:core`) | 1.51.0 | [Google APIs Terms of Service](https://developers.google.com/terms) and the [ARCore Additional Terms of Service](https://developers.google.com/ar/develop/terms) |
| AndroidX Activity Compose | 1.11.0 | Apache License 2.0 |
| AndroidX Core KTX | 1.17.0 | Apache License 2.0 |
| AndroidX Lifecycle (runtime-ktx, runtime-compose, viewmodel-compose, process) | 2.9.4 | Apache License 2.0 |
| AndroidX Room (runtime, ktx; compiler at build time) | 2.8.3 | Apache License 2.0 |
| Jetpack Compose (BOM 2025.10.01: UI 1.9.4, Material 3 1.4.0, material-icons-core) | – | Apache License 2.0 |
| Kotlin standard library | 2.2.21 | Apache License 2.0 |
| kotlinx.coroutines (core, android) | 1.10.2 | Apache License 2.0 |
| kotlinx.serialization (json) | 1.9.0 | Apache License 2.0 |

Transitive AndroidX / Kotlin dependencies of the above are also Apache License 2.0.

### ARCore user disclosure

As required by the ARCore terms, the app shows: *“This application runs on Google Play Services for
AR (ARCore), which is provided by Google LLC and governed by the Google Privacy Policy.”*
Google Play Services for AR is installed and updated separately by the user through Google Play and
is not bundled with the app.

## Build and test tools (not distributed)

| Tool | Licence | Use |
|---|---|---|
| Gradle 8.14.3, Android Gradle Plugin 8.13.2, KSP 2.3.2 | Apache License 2.0 | Build |
| JUnit 4.13.2 | Eclipse Public License 1.0 | Unit tests |
| Blender 5.3.1 (`bpy` Python module) | GNU GPL v2 or later | Independent import validation of exported files only (`tools/blender_validate.py`). No Blender code is part of the app. The FBX binary layout constants were taken from the FBX file-format conventions documented by Blender's `io_scene_fbx` exporter; the app's FBX writer is an independent Kotlin implementation. |
| mmd_tools 4.5.14 (Blender add-on) | GNU GPL v3 | Reference for the MMD camera conventions and independent import validation of VMD exports (`tools/vmd_mmdtools_validate.py`). No mmd_tools code is part of the app; the VMD writer is an independent Kotlin implementation of the file format. |

## Apache License 2.0

The full text is available at <https://www.apache.org/licenses/LICENSE-2.0>.

## Trademarks

FBX is a trademark of Autodesk, Inc. Blender is a trademark of the Blender Foundation. Unity is a
trademark of Unity Technologies. Unreal Engine is a trademark of Epic Games, Inc. MikuMikuDance is by Yu Higuchi; VOCALOID is a trademark of Yamaha Corporation. ARCore and Android
are trademarks of Google LLC. CameraTrack Studio is not affiliated with or endorsed by any of them.
