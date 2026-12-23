"""Convert an A9210 SLAM recording header to the QuestLHSync PICO protocol."""
import json
import math
import struct


def read_cameras(stream):
    def read(fmt):
        n = struct.calcsize("<" + fmt)
        data = stream.read(n)
        if len(data) != n:
            raise ValueError("Truncated SLAM calibration")
        return struct.unpack("<" + fmt, data)

    version = b"CommitID_4b828d51-dirty_OFFLINE_SLAM_0.0.0"
    if read("Q") != (len(version),) or stream.read(len(version)) != version:
        raise ValueError("Unsupported A9210 recording version")
    if read("Q") != (0,) or read("48xQ") != (4,):
        raise ValueError("Expected four A9210 tracking cameras")
    intrinsics = []
    for i in range(4):
        if read("4I3iB") != (i, 5, 640, 480, 480, 640, 0, 1):
            raise ValueError("Unexpected Equi62 camera or image mask")
        stream.seek(640 * 480, 1)
        if read("2i") != (12, 1):
            raise ValueError("Unexpected camera coefficients")
        p = read("12d")
        if not all(map(math.isfinite, p)) or min(p[:2]) <= 0:
            raise ValueError("Invalid focal length or distortion")
        intrinsics.append(p)
    if read("Q") != (4,):
        raise ValueError("Expected four camera poses")
    cameras = []
    for i, p in enumerate(intrinsics):
        w, x, y, z, tx, ty, tz = read("7d")
        if not math.isclose(math.hypot(w, x, y, z), 1, abs_tol=1e-6) or not math.hypot(tx, ty, tz) < 0.3:
            raise ValueError("Invalid camera pose")
        # Preserve the original A9210 packet layout for cached device profiles.
        # The driver converts from IMU axes and removes the wire offsets.
        wire_origin = (-0.02, 0.05, 0.04)
        ultra_origin = (-0.01874, 0.05057, 0.05194)
        a, b, c = (t + ref - origin for t, ref, origin in zip(
            (tx, ty, tz), wire_origin, ultra_origin))
        transform = [
            1-2*(y*y+z*z), 2*(x*y-z*w), 2*(x*z+y*w), a,
            2*(x*y+z*w), 1-2*(x*x+z*z), 2*(y*z-x*w), b,
            2*(x*z-y*w), 2*(y*z+x*w), 1-2*(x*x+y*y), c,
            0, 0, 0, 1,
        ]
        fx, fy, cx, cy = p[:4]
        ir = 1 - 0.0058
        cameras.append({
            "Id": i, "ImageSize": [640, 480], "DeviceFromCamera": transform,
            "Projection": {"Model": "PinholeXY", "Coefficients": [fx*ir, fy*ir, cx, cy+1]},
            "Distortion": {"Coefficients": [*p[4:10], p[11], p[10]]},
        })
    return {"kind": "pico", "Device": {"DeviceType": "A9210"}, "PicoCameraCalibration": cameras}


def encode(recording):
    with open(recording, "rb") as stream:
        profile = read_cameras(stream)
    return json.dumps(profile, allow_nan=False, separators=(",", ":")).encode("ascii")
