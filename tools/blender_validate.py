"""
CameraTrack Studio – Blender import validation.

Imports every exported FBX (and runs every generated Blender .py script) found in a directory
into a fresh Blender scene and checks, frame by frame, that the camera reproduces the recorded
trajectory. Expected values are derived independently here from the JSON export's
recording-frame data ("recPosition"/"recQuaternion", Y-up, camera looking along -Z):

    Blender location  = (x, -z, y) * scaleMultiplier          (metres)
    Blender rotation  = Rx(+90deg) * R_rec                      (Blender cameras also look along -Z)

Usage:
    blender --background --factory-startup --python tools/blender_validate.py -- <export_dir>
or, with the `bpy` wheel from PyPI:
    python tools/blender_validate.py <export_dir>

Exit code 0 when every file passes.
"""
import json
import math
import os
import sys

import bpy
from mathutils import Matrix, Quaternion, Vector

POS_TOL_M = 1e-3     # float32 keys
ROT_TOL_DEG = 0.05


def expected_pose(frame):
    x, y, z = frame["recPosition"]
    qx, qy, qz, qw = frame["recQuaternion"]
    loc = Vector((x, -z, y))
    r_rec = Quaternion((qw, qx, qy, qz)).to_matrix()
    rx90 = Matrix.Rotation(math.radians(90.0), 3, 'X')
    return loc, rx90 @ r_rec


def reset_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def check_camera(cam, frames, fps, scale, label, first_frame):
    errors = []
    scene = bpy.context.scene
    if abs(scene.render.fps / scene.render.fps_base - fps) > 1e-3:
        errors.append(f"scene fps {scene.render.fps}/{scene.render.fps_base} != {fps}")
    ad = cam.animation_data
    if ad is None or ad.action is None:
        errors.append("camera has no animation")
        return errors, 0, 0
    max_pos = 0.0
    max_rot = 0.0
    for fr in frames:
        f = first_frame + fr["frame"]
        scene.frame_set(f)
        mw = cam.matrix_world
        loc_exp, rot_exp = expected_pose(fr)
        loc_exp = loc_exp * scale
        loc = mw.to_translation()
        rot = mw.to_3x3().normalized()
        max_pos = max(max_pos, (loc - loc_exp).length)
        # compare look (-Z) and up (+Y) axes in world space
        look = rot @ Vector((0, 0, -1)); look_e = rot_exp @ Vector((0, 0, -1))
        up = rot @ Vector((0, 1, 0)); up_e = rot_exp @ Vector((0, 1, 0))
        ang = max(math.degrees(look.angle(look_e, 0.0)), math.degrees(up.angle(up_e, 0.0)))
        max_rot = max(max_rot, ang)
    if max_pos > POS_TOL_M:
        errors.append(f"max position error {max_pos:.6f} m")
    if max_rot > ROT_TOL_DEG:
        errors.append(f"max rotation error {max_rot:.4f} deg")
    # starts at Position 1 (origin, looking along +Y horizontal)
    scene.frame_set(first_frame)
    mw = cam.matrix_world
    start_loc_err = (mw.to_translation() - expected_pose(frames[0])[0] * scale).length
    if start_loc_err > POS_TOL_M:
        errors.append(f"start pose error {start_loc_err}")
    # camera actually moves
    moved = False
    p0 = mw.to_translation().copy(); r0 = mw.to_quaternion().copy()
    for fr in frames[1:]:
        scene.frame_set(first_frame + fr["frame"])
        if (cam.matrix_world.to_translation() - p0).length > 1e-4 or cam.matrix_world.to_quaternion().rotation_difference(r0).angle > 1e-4:
            moved = True
            break
    if not moved:
        errors.append("camera does not move")
    return errors, max_pos, max_rot


def validate_fbx(path, meta):
    reset_scene()
    bpy.ops.import_scene.fbx(filepath=path)
    cams = [o for o in bpy.context.scene.objects if o.type == 'CAMERA']
    if len(cams) != 1:
        return [f"expected 1 camera, found {len(cams)}"], 0, 0, None
    cam = cams[0]
    settings = meta["exportSettings"]
    errs, mp, mr = check_camera(cam, meta["frames"], settings["fps"], settings["scaleMultiplier"], path, first_frame=1)
    fc = len(cam.animation_data.action.fcurves) if cam.animation_data and cam.animation_data.action and hasattr(cam.animation_data.action, "fcurves") else None
    info = {"camera": cam.name, "fcurves": fc, "frame_range": (bpy.context.scene.frame_start, bpy.context.scene.frame_end),
            "lens_mm": round(cam.data.lens, 3)}
    return errs, mp, mr, info


def validate_py(path, meta):
    reset_scene()
    with open(path) as fh:
        code = fh.read()
    exec(compile(code, path, "exec"), {"__name__": "__ctrk__"})
    cams = [o for o in bpy.context.scene.objects if o.type == 'CAMERA']
    if len(cams) != 1:
        return [f"expected 1 camera, found {len(cams)}"], 0, 0, None
    settings = meta["exportSettings"]
    errs, mp, mr = check_camera(cams[0], meta["frames"], settings["fps"], settings["scaleMultiplier"], path, first_frame=1)
    sc = bpy.context.scene
    if sc.frame_end - sc.frame_start + 1 != len(meta["frames"]):
        errs.append("frame range does not match frame count")
    return errs, mp, mr, {"frame_range": (sc.frame_start, sc.frame_end)}


def main():
    argv = sys.argv
    args = argv[argv.index("--") + 1:] if "--" in argv else argv[1:]
    d = args[0] if args else "."
    failures = 0
    total = 0
    print(f"Blender {bpy.app.version_string}")
    for name in sorted(os.listdir(d)):
        if not name.endswith(".json"):
            continue
        base = name[:-5]
        with open(os.path.join(d, name)) as fh:
            meta = json.load(fh)
        for ext, fn in (("fbx", validate_fbx), ("py", validate_py)):
            p = os.path.join(d, f"{base}.{ext}")
            if not os.path.exists(p):
                continue
            total += 1
            try:
                errs, mp, mr, info = fn(p, meta)
            except Exception as e:  # noqa
                errs, mp, mr, info = [f"exception: {e!r}"], 0, 0, None
            status = "PASS" if not errs else "FAIL"
            if errs:
                failures += 1
            print(f"{status} {base}.{ext}: frames={len(meta['frames'])} fps={meta['exportSettings']['fps']} "
                  f"unit={meta['exportSettings']['unit']} maxPosErr={mp*1000:.3f}mm maxRotErr={mr:.4f}deg {info or ''} {'; '.join(errs)}")
        # BVH: import check only (armature, not camera; see limitations)
        bvh = os.path.join(d, f"{base}.bvh")
        if os.path.exists(bvh):
            total += 1
            reset_scene()
            try:
                bpy.ops.import_anim.bvh(filepath=bvh, axis_forward='-Z', axis_up='Y', update_scene_fps=True, update_scene_duration=True)
                arm = [o for o in bpy.context.scene.objects if o.type == 'ARMATURE']
                ok = len(arm) == 1 and arm[0].animation_data is not None
                print(f"{'PASS' if ok else 'FAIL'} {base}.bvh: imported armature with animation={ok}")
                if not ok:
                    failures += 1
            except Exception as e:  # noqa
                failures += 1
                print(f"FAIL {base}.bvh: {e!r}")
    print(f"RESULT: {total - failures}/{total} passed")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
