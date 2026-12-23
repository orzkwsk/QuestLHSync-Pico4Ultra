"""Build PicoLHSync with Unity's Android toolchain."""
import argparse
import getpass
import ipaddress
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

from calibration import encode

ROOT = Path(__file__).resolve().parent / "android"


def run(*args):
    subprocess.run(args, check=True)


def build(unity, recording, pc, output, keystore, release=False):
    if not keystore.is_file():
        raise FileNotFoundError(f"Signing keystore required: {keystore}")
    if release:
        password = os.environ.pop("PICOLHSYNC_STORE_PASS", None) or getpass.getpass("Release keystore password: ")
        alias = "picolhsync"
    else:
        password, alias = "android", "androiddebugkey"
    calibration = encode(recording) if recording else None
    sdk = unity / "SDK"
    tools = sdk / "build-tools/32.0.0"
    jar = sdk / "platforms/android-32/android.jar"
    jdk = unity / "OpenJDK/bin"
    java = jdk / "java.exe"
    clang = unity / "NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe"
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        classes, dex = work / "classes", work / "dex"
        classes.mkdir()
        dex.mkdir()
        run(clang, "--target=aarch64-linux-android29", "-std=c++17", "-O3", "-fno-strict-aliasing",
            "-Wall", "-Wextra", "-Werror", "-fno-exceptions", "-fno-rtti", "-nostdlib++", "-s",
            ROOT / "capture.cpp", "-ldl", "-o", work / "capture")
        run(jdk / "javac.exe", "-encoding", "UTF-8", "--release", "8", "-classpath",
            jar, "-d", classes, *sorted(ROOT.glob("*.java")))
        run(java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--lib", jar, "--min-api",
            "29", "--output", dex, *sorted(classes.rglob("*.class")))
        unsigned = work / "unsigned.apk"
        manifest = ROOT / "AndroidManifest.xml"
        rename = []
        if not release:
            tree = ET.parse(manifest)
            app = tree.find("application")
            app.set("{http://schemas.android.com/apk/res/android}label", "PicoLHSync Unlimited (debug)")
            manifest = work / "AndroidManifest.xml"
            tree.write(manifest, encoding="utf-8")
            # aapt2 keeps relative activity and service names bound to the Java package.
            rename = ["--rename-manifest-package", tree.getroot().get("package") + ".debug"]
        run(tools / "aapt2.exe", "link", "-I", jar, "--manifest", manifest, *rename, "-o", unsigned)
        with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as apk:
            apk.write(dex / "classes.dex", "classes.dex")
            apk.write(work / "capture", "assets/capture")
            apk.write(ROOT.parents[1] / "LICENSE", "assets/LICENSE.QuestLHSync")
            if calibration:
                apk.writestr("assets/calibration.json", calibration)
            apk.writestr("assets/pc.txt", str(pc or ""))
        aligned = work / "aligned.apk"
        run(tools / "zipalign.exe", "-p", "4", unsigned, aligned)
        apk = output / ("PicoLHSync-unlimited.apk" if release else "PicoLHSync-unlimited-debug.apk")
        signer = [java, "-jar", tools / "lib/apksigner.jar"]
        signed = work / "signed.apk"
        subprocess.run([*signer, "sign", "--ks", keystore, "--ks-key-alias", alias,
                        "--ks-pass", "stdin", "--v4-signing-enabled", "false", "--out", signed, aligned],
                       input=password + "\n", text=True, check=True)
        run(*signer, "verify", "--print-certs", signed)
        apk.write_bytes(signed.read_bytes())
        print(apk)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android", type=Path, required=True, help="Unity AndroidPlayer directory")
    parser.add_argument("--recording", type=Path, help="Preconfigure for one A9210 instead of calibrating on device")
    parser.add_argument("--pc", type=ipaddress.IPv4Address, default=None, help="Initial allowed PC IPv4")
    parser.add_argument("--out", type=Path, required=True)
    keys = parser.add_mutually_exclusive_group()
    keys.add_argument("--keystore", type=Path, default=Path.home() / ".android/debug.keystore",
                      help="Debug keystore (alias androiddebugkey)")
    keys.add_argument("--release-keystore", type=Path, help="Sign PicoLHSync-unlimited.apk with the picolhsync key")
    args = parser.parse_args()
    build(args.android, args.recording, args.pc, args.out,
          args.release_keystore or args.keystore, release=args.release_keystore is not None)
