"""
CameraTrack Studio – VMD camera validation with the mmd_tools Blender add-on.

For every <name>.vmd next to a <name>.json export, imports the VMD with mmd_tools' own VMD
importer (the same code path as File > Import > MMD Motion), which builds the MMD camera rig
(pivot empty + camera at `distance`, view-angle driver), and checks frame by frame that the
resulting Blender camera reproduces the recorded trajectory. Expected poses are derived
independently from the JSON export's recording-frame data:

    Blender location = (x, -z, y)            (metres; mmd_tools import scale 0.08 m/unit)
    Blender rotation = Rx(+90deg) * R_rec

VMD keys are at 30 fps; comparisons use the timestamps shared with the JSON frames.

Usage (bpy wheel):
    python tools/vmd_mmdtools_validate.py <dir containing the mmd_tools package folder> <export_dir>
"""
import json
import math
import os
import sys

import bpy
from mathutils import Matrix, Quaternion, Vector

POS_TOL_M = 1e-3
ROT_TOL_DEG = 0.05
FOV_TOL_DEG = 1e-3


def expected_pose(frame):
    x, y, z = frame["recPosition"]
    qx, qy, qz, qw = frame["recQuaternion"]
    return Vector((x, -z, y)), Matrix.Rotation(math.radians(90.0), 3, 'X') @ Quaternion((qw, qx, qy, qz)).to_matrix()


def main():
    addon_parent, d = sys.argv[1], sys.argv[2]
    sys.path.insert(0, addon_parent)
    import mmd_tools  # noqa: E402
    mmd_tools.register()
    from mmd_tools.core.vmd import File as VmdFile
    from mmd_tools.core.vmd.importer import VMDImporter
    print(f"Blender {bpy.app.version_string}, mmd_tools {getattr(mmd_tools, 'bl_info', {}).get('version', '?')}")

    total = failures = 0
    for name in sorted(os.listdir(d)):
        if not name.endswith(".vmd"):
            continue
        base = name[:-4]
        jpath = os.path.join(d, base + ".json")
        if not os.path.exists(jpath):
            continue
        total += 1
        errors = []
        with open(jpath) as fh:
            meta = json.load(fh)
        fps = meta["exportSettings"]["fps"]
        scale = meta["exportSettings"].get("scaleMultiplier", 1.0)
        vpath = os.path.join(d, name)

        # mmd_tools' own parser
        vf = VmdFile()
        vf.load(filepath=vpath)
        keys = vf.cameraAnimation
        if vf.header.model_name != "カメラ・照明":
            errors.append(f"model name {vf.header.model_name!r}")

        bpy.ops.wm.read_factory_settings(use_empty=True)
        scene = bpy.context.scene
        scene.frame_current = 0
        cam_data = bpy.data.cameras.new(base)
        cam = bpy.data.objects.new(base, cam_data)
        scene.collection.objects.link(cam)
        bpy.context.view_layer.objects.active = cam
        VMDImporter(vpath, scale=0.08, frame_margin=0).assign(cam)

        max_pos = max_rot = 0.0
        compared = 0
        for fr in meta["frames"]:
            t = fr["frame"] / fps
            f30 = t * 30.0
            if abs(f30 - round(f30)) > 1e-6:
                continue
            scene.frame_set(int(round(f30)))
            bpy.context.view_layer.update()
            mw = cam.matrix_world
            loc_e, rot_e = expected_pose(fr)
            loc_e = loc_e * scale
            rot = mw.to_3x3().normalized()
            max_pos = max(max_pos, (mw.to_translation() - loc_e).length)
            look = rot @ Vector((0, 0, -1)); up = rot @ Vector((0, 1, 0))
            ang = max(math.degrees(look.angle(rot_e @ Vector((0, 0, -1)), 0.0)), math.degrees(up.angle(rot_e @ Vector((0, 1, 0)), 0.0)))
            max_rot = max(max_rot, ang)
            compared += 1
        if compared < 2:
            errors.append("too few comparable frames")
        if max_pos > POS_TOL_M:
            errors.append(f"max position error {max_pos:.6f} m")
        if max_rot > ROT_TOL_DEG:
            errors.append(f"max rotation error {max_rot:.4f} deg")
        if cam.data.type != 'PERSP':
            errors.append("camera not perspective")
        fov_y = math.degrees(cam.data.angle_y) if cam.data.sensor_fit == 'VERTICAL' else None
        if fov_y is None or abs(fov_y - keys[0].angle) > FOV_TOL_DEG:
            errors.append(f"view angle {fov_y} != {keys[0].angle}")
        if errors:
            failures += 1
        print(f"{'PASS' if not errors else 'FAIL'} {name}: keys={len(keys)} compared={compared} "
              f"maxPosErr={max_pos*1000:.3f}mm maxRotErr={max_rot:.4f}deg fovY={keys[0].angle}deg {'; '.join(errors)}")
    print(f"RESULT: {total - failures}/{total} passed")
    sys.exit(1 if failures or total == 0 else 0)


if __name__ == "__main__":
    main()
