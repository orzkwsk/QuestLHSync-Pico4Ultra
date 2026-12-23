"""Forward-project a known alignment through real A9210 intrinsics and check the PC solver."""
import json
import math
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from calibration import encode


def turn(angle, point):
    x, y, z = point
    c, s = math.cos(angle), math.sin(angle)
    return c*x+s*z, y, -s*x+c*z


def minus(a, b):
    return tuple(x-y for x, y in zip(a, b))


def cross(a, b):
    x, y, z = a
    i, j, k = b
    return y*k-z*j, z*i-x*k, x*j-y*i


def project(head, camera):
    params, (w, i, j, k, *translation) = camera
    center = (-0.01874, 0.05057, 0.05194)
    rig = (head[1], -head[0], head[2])
    ray = minus(rig, minus(translation, center))
    q = (-i, -j, -k)
    v = cross(q, ray)
    x, y, z = (r+2*(w*a+b) for r, a, b in zip(ray, v, cross(q, v)))
    if z <= 0:
        return None
    f, g, cx, cy, *coeffs = params
    radius = math.hypot(x, y)
    theta = math.atan2(radius, z)
    dist = theta + sum(k*theta**(3+2*i) for i, k in enumerate(coeffs[:6]))
    a, b = x*dist/radius, y*dist/radius
    p, q = coeffs[-2:]
    u = cx + f*(a + 2*p*a*b + q*(3*a*a+b*b))
    v = cy + g*(b + 2*q*a*b + p*(3*b*b+a*a))
    if 5 < u < 635 and 5 < v < 475:
        return round(10*u+5), round(10*v+5)


def check(apk, recording, replay, peaks=(255, 255, 255), expect_lock=True, offset_us=25000):
    # Read the recorded camera geometry independently of the wire encoder.
    with open(recording, "rb") as stream:
        data = stream.read(1229678)
    cameras = [(struct.unpack_from("<12d", data, 307351+i*307333),
                struct.unpack_from("<7d", data, 1229454+i*56)) for i in range(4)]
    with zipfile.ZipFile(apk) as z:
        profile = encode(recording)
        if "assets/calibration.json" in z.namelist():
            assert z.read("assets/calibration.json") == profile
    stations = [(-1.9, 2.45, -1.6), (1.6, 2.1, -2.1), (0.7, 2.55, 2)][:len(peaks)]
    yaw = math.radians(23)
    shift = (0.35, -0.14, 0.28)
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        (root / "cal.json").write_bytes(profile)
        state = root / "state.json"
        if not expect_lock:
            state.write_text(json.dumps({"pose_timing": {"replay": -0.0093}}))
        with (root / "motion.txt").open("w") as log:
            for i, st in enumerate(stations):
                half = math.atan2(st[0], st[2])/2  # The emitting face points along local -Z.
                print(100000000000, "S", f"LHB-{i+1:08d}", *st, math.cos(half), 0, math.sin(half), 0, file=log)
            for k in range(6000):
                t = k/100
                ns = 100000000000 + k*10000000
                if k == 200 and not expect_lock:
                    print(ns, "I recalibrate", file=log)
                angle = 1.75*math.sin(t*.49)
                s, c = math.sin(angle), math.cos(angle)
                pos = (.55*math.sin(.64*t), 1.55+.12*math.cos(.85*t), .49*math.cos(.53*t))
                print(ns, "P 0", c, 0, s, pos[0], 0, 1, 0, pos[1], -s, 0, c, pos[2], file=log)
                print(ns, "B 1", *turn(-yaw, minus(pos, shift)), file=log)
                if k % 25 == 0:
                    print(ns, "Q", ns/1e9-.001, ns/1e9+.001, ns/1e9, file=log)
                if k % 4:
                    continue
                for cam, camera in enumerate(cameras):
                    spots = []
                    for j, st in enumerate(stations):
                        if (k//4 + cam + j*2) % 7:
                            continue
                        ray = minus(turn(yaw, st), minus(pos, shift))
                        uv = project(turn(-angle, ray), camera)
                        if uv:
                            spots.extend([*uv, 20, peaks[j]])
                    print(ns, "F", cam, k//2, ns//1000+offset_us, 50, len(spots)//4, *spots, file=log)
        args = [replay, root/"motion.txt", "--calib", root/"cal.json", "--dir", root,
                "--out", root/"out.txt", "--pings"]
        if not expect_lock:
            args.append("--learn")
        result = subprocess.run(args, check=True, stdout=subprocess.PIPE, text=True)
        print(result.stdout, end="")
        rows = (root/"out.txt").read_text().splitlines()
        if not expect_lock:
            assert not rows, "Dim-only observations must not start a correction"
            saved = json.loads(state.read_text())
            assert saved["quest_stations"] == {} and saved["pose_timing"]["replay"] == -0.0093
            print("Dim-only pair rejected, timing retained after Force")
            return
        assert rows, "No alignment"
        assert f"A9210 acquired: {offset_us/1000:.1f} ms " in result.stdout, "Wrong initial timing"
        _, degrees, *translation = map(float, rows[-1].split())
        error = math.dist(translation, shift)
        print(f"Final error: {abs(degrees-23):.4f} deg, {error*1000:.2f} mm")
        assert abs(degrees-23) < .1 and error < .005


if __name__ == "__main__":
    check(*sys.argv[1:])
    check(*sys.argv[1:], peaks=(255, 140))
    check(*sys.argv[1:], peaks=(255, 140), offset_us=-10000)
    check(*sys.argv[1:], offset_us=0)
    check(*sys.argv[1:], peaks=(140, 140), expect_lock=False, offset_us=-10000)
