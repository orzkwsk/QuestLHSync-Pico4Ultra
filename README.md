# PicoLHSync Unlimited

**Experimental APK for testing unverified PICO headsets and firmware.**
Unlimited removes the A9210 / build `1786140970` restriction. It still assumes
the same camera ABI, four-camera layout and calibration format. Other models
and firmware may fail, crash the camera helper or give incorrect tracking.
Compatibility is not guaranteed. Check the actual model and firmware with
`adb logcat -s PicoLHSync` after starting capture.

At capture start, the app reads the head origin from `config_head.txt`.
If that fails, it uses built-in values for PICO 4 Ultra, PICO 4, Neo 3
and G3. For an unrecognized model with no usable file, it tries capture
with a zero head origin (`source=zero` in the log). This mode is for
checking camera access only. Positions may be offset even when locked.

This experimental fork of [QuestLHSync by CreoleVR](https://github.com/CreoleVR/QuestLHSync)
uses the headset's tracking cameras to align Lighthouse controllers and
trackers with your headset in SteamVR. You don't need a tracker on your headset
or a separate space calibrator.

**No root or Magisk required.** PicoLHSync uses **ADB on the headset** to access
the cameras. Enable USB debugging and make sure the headset can reach its own
ADB service at `127.0.0.1:5555`. After installation, you can disconnect ADB
on the PC. Keep USB debugging enabled on the headset.

**[Releases](https://github.com/orzkwsk/QuestLHSync-Pico4Ultra/releases)**
· [Setup](#pico-setup) · [Quest and Steam Frame](#questlhsync)

## PICO setup

You'll need a Windows x64 PC with SteamVR, at least two visible base stations and a powered
Lighthouse controller or tracker. Use a trusted local network.

1. Download `PicoLHSync-unlimited.apk` from the `-unlimited` release and
   `QuestLHSync-steamvr-<version>.zip` from the matching stable release
   (same tag without `-unlimited`). Skip step 2 if that driver is registered.
2. Close SteamVR. Extract the ZIP to a permanent location. Open PowerShell in
   the folder containing `questlhsync` and register the driver once. Adjust
   the SteamVR path if needed.

   ```powershell
   $vrpathreg = "C:\Program Files (x86)\Steam\steamapps\common\SteamVR\bin\win64\vrpathreg.exe"
   & $vrpathreg adddriver (Resolve-Path .\questlhsync).Path
   ```

3. Connect the headset to your PC over ADB. From the APK's folder, run
   `adb install -r PicoLHSync-unlimited.apk`. PICO OS may need internet access on the
   first launch. Open PicoLHSync, enter the PC's IPv4 address and tap
   **カメラ取得を開始** (Start capture). Review the calibration prompt and
   authorize the local ADB connection.
4. Disable other space correction tools. Start PCVR streaming and SteamVR.
   Hold the controller or wear the tracker. Slowly look between the base
   stations while moving your head until the QuestLHSync dashboard shows
   **Locked**.

Unlimited and the matching stable APK share the application ID
`io.github.orzkwsk.questlhsync.pico`, version code and signing key.
Installing either with `adb install -r` replaces the other and keeps app data.
Unlimited stores its own calibration per model and firmware build.
Its signing certificate has this SHA-256 fingerprint
(`apksigner verify --print-certs PicoLHSync-unlimited.apk`).

```text
a6569edf9d337c46f27e6b3f207f74893e35735541937177845bb8de9948f639
```

Capture stops on disconnect. Tap **停止** (Stop) in the app or its notification
to stop waiting for the PC. On PICO 4 Ultra, **Force recalibrate** clears
the alignment and observations but keeps the learned camera timing.

<details>
<summary>Camera access and privacy</summary>

A helper runs under the headset's ADB shell account. First-time calibration
temporarily records about four seconds of camera images in `/sdcard/maps`.
It stops if that directory already exists. The app saves calibration in
private storage and removes the recording on success. Check for leftover
files after an interruption.

Images stay on the headset. Only the configured PC address can discover
(UDP 47281) and connect to the app (TCP 47280). Light spot and timing data,
calibration, a calibration-derived ID and compatibility identifiers travel in
plaintext. The protocol still reports PICO 4 Ultra / A9210 / `1786140970`
to the PC. Use the headset log for the actual device information.

</details>

<details>
<summary>Uninstall or build from source</summary>

To remove the packaged driver, close SteamVR and repeat the registration
command from the same folder with `removedriver` in place of `adddriver`.
To remove the APK, run `adb uninstall io.github.orzkwsk.questlhsync.pico`.

To build from source, use Visual Studio C++, Python 3.10+, Unity 2022.3
AndroidPlayer (OpenJDK, NDK, SDK platform 32 and Build Tools 32.0.0) and
the standard Android debug keystore. Close SteamVR, connect the headset
over ADB and run these commands from the repository root. Register only
one copy of the driver.

```powershell
.\build.bat
python -B pico4ultra/build.py --android "<AndroidPlayer directory>" --out out
adb install -r out/PicoLHSync-unlimited-debug.apk
python install.py
```

The debug APK uses the `.debug` application ID suffix. Stop capture in one
version before starting the other. To sign `PicoLHSync-unlimited.apk` for distribution,
pass `--release-keystore <path-to-keystore>` to the build script. It uses
the `picolhsync` alias and prompts for the keystore password unless
`PICOLHSYNC_STORE_PASS` is set. Keep the keystore and password outside
the repository.

To unregister a source build, close SteamVR and run `python install.py remove`.

For an offline solver test, run `build_replay.bat` followed by
`python -B pico4ultra/tests/replay.py out/PicoLHSync-unlimited-debug.apk <offline_data_0.offline> out/qlhs_replay.exe`.
Keep diagnostic recordings and APKs built with `--recording` or `--pc` private.

</details>

The PICO camera transform, light filtering and alignment checks are adapted
from [UndefinedSignal's PICO 4 Pro port](https://github.com/UndefinedSignal/QuestLHSync-pico4pro).

---

The original QuestLHSync README follows. Its installation and update
instructions apply to Quest and Steam Frame.

# QuestLHSync

Lighthouse trackers, controllers and base stations aligned to a Quest's or a
Steam Frame's own tracking, with nothing mounted on the headset. The headset's
tracking cameras see the laser flashes of SteamVR base stations, and
QuestLHSync uses them to keep the lighthouse space lined up with the
headset's while you play. No SpaceCalibrator, no tracker strapped to your head.

It has two parts: a **headset part**, which serves what the cameras see on your
local network (a Magisk module on a Quest, a user service and a small SteamVR
driver on a Steam Frame), and a **SteamVR driver** for the PC, which solves the
alignment, applies it to every lighthouse device and adds a page to the SteamVR
dashboard.

Steam Frame support is by [@NotZoeyDev](https://github.com/NotZoeyDev).

Galaxy XR support is by [@stearnsbq](https://github.com/stearnsbq), with the
[questlhsync-galaxy-xr](https://github.com/stearnsbq/questlhsync-galaxy-xr)
headset module.

![The QuestLHSync dashboard page](docs/dashboard.png)

## Requirements

- A **Quest Pro, Quest 3 or Quest 3S**, rooted with
  [Magisk](https://github.com/topjohnwu/Magisk).
- Or a **Steam Frame**. No root, no developer password: everything installs as
  your user.
- **SteamVR base stations**, 1.0 or 2.0.
- **Windows with SteamVR**, with the headset streamed by anything: Steam Link,
  Link, Air Link, Virtual Desktop, ALVR, CreoleCast...
- The PC and the headset on the **same local network**.
- At least **one lighthouse device switched on** (a tracker or an Index
  controller). SteamVR only shows base stations while one is on.

## Install

Each device has its own file in
[Releases](https://github.com/CreoleVR/QuestLHSync/releases).

1. **Headset:**
   - **Quest:** install `QuestLHSync-quest-module-<version>.zip` in the Magisk
     app (**Modules > Install from storage**) and reboot. Or over adb:

     ```
     adb push QuestLHSync-quest-module-<version>.zip /sdcard/Download/
     adb shell su -c "magisk --install-module /sdcard/Download/QuestLHSync-quest-module-<version>.zip"
     adb reboot
     ```

   - **Steam Frame:** in Desktop Mode, open `QuestLHSync-frame-installer.flatpak`
     in Discover, then start **QuestLHSync Installer** and click **Install**. Or
     copy `QuestLHSync-frame-module-<version>.tar.gz` to the Frame and, in a
     terminal on it or over ssh:

     ```
     tar xzf QuestLHSync-frame-module-<version>.tar.gz
     QuestLHSync-frame/install.sh
     ```

     Either way, SteamVR on the headset restarts once to load its driver.

2. **PC:** run `QuestLHSync-steamvr-installer.exe`. It downloads the latest
   release, installs the driver to `%LOCALAPPDATA%\QuestLHSync\questlhsync`,
   registers it with SteamVR (in place of a copy you registered by hand) and
   offers an update whenever a newer release is out. It closes SteamVR if it's
   running.

   Or by hand: extract the `questlhsync` folder from
   `QuestLHSync-steamvr-<version>.zip` somewhere permanent and, with SteamVR
   closed, register it:

   ```
   "C:\Program Files (x86)\Steam\steamapps\common\SteamVR\bin\win64\vrpathreg.exe" adddriver "C:\path\to\questlhsync"
   ```

3. Turn off SpaceCalibrator, OpenVR-SpaceSync or anything else that moves
   lighthouse devices. Two tools correcting the same devices fight each other.

## Use

Start SteamVR as usual. QuestLHSync finds the headset by itself. Its page is in
the SteamVR dashboard, with a copy on the desktop.

The first time, look around so the cameras catch both base stations (the
Frame uses only its two upper cameras: the lower pair looks at the floor, not
at the base stations). It locks within about half a minute,
and after that starts from the saved alignment. Wear a tracker or hold a
controller meanwhile: when two base stations could be either way round, the
devices you wear or hold decide.

With three base stations, glance at the third one too. QuestLHSync's reference
frame keeps whatever tilt SteamVR's lighthouse space had when it was first
seen, and with two base stations in view a tilt of 1.5° puts trackers on the
floor 15 cm to the side. Once the cameras have seen three base stations well
enough to tell, QuestLHSync levels the reference frame with the headset's
gravity and keeps the level in `stations.json`. With two, the lighthouse
controllers' and trackers' accelerometers level it as they move about.

- **Pause corrections** holds lighthouse devices where they are.
- **Record session** saves what the driver receives to a file, for bug reports.
- **Force recalibrate** drops everything learned about the alignment and starts
  over, for when it sits stuck on a wrong fit. It clears the sightings, the fit,
  the headset's saved alignment and pose timing, and an automatic reference frame
  (`stations.json`: pinned again from SteamVR's base stations, its level found
  again). Lighthouse devices go back to SteamVR's own places until the cameras
  have found the base stations again. A reference frame you measured yourself
  stays.

What a headset's cameras have seen is kept per headset, in
`%LOCALAPPDATA%\QuestLHSync\headsets\<model>-<id>\state.json` (the id is a hash
of its serial number), so switching between headsets doesn't seed one with the
other's alignment or pose timing. The `state.json` of earlier versions moves to
the first headset that connects. `stations.json`, the reference frame of your
base stations, is shared by all headsets.

## Settings

Optional, in `steamvr.vrsettings` under `"driver_questlhsync"`:

| Key | Default | |
|---|---|---|
| `enable` | `true` | `false` turns QuestLHSync off |
| `host` | `""` | The headset's IP address(es), comma-separated, for networks that drop broadcasts |
| `headset` | `""` | A headset serial to prefer when several answer |
| `anyHmd` | `false` | Use SteamVR's headset even when it isn't named a Quest Pro, 3, 3S or Steam Frame |
| `record` | `false` | Record every session (same as the button) |
| `gravity` | `true` | `false` turns levelling by the lighthouse devices' accelerometers off |
| `steadyStations` | `true` | `false` lets SteamVR move base stations by each new measurement instead of their average |

With a wired headset (SteamVR's headset is a lighthouse one, or tracked by a driver that isn't a streamer's: Index, Vive, Windows Mixed Reality, ...), QuestLHSync switches itself off: no corrections, no levelling, no base station averaging, and the dashboard closes. `anyHmd` keeps it on for a headset it wouldn't otherwise accept (never a lighthouse one).

## Troubleshooting

- **"Looking for the headset":** the headset must be awake and on the same
  network. If your router drops broadcasts, set `host`.
- **"No camera frames":** the cameras only run while the headset tracks. Put it
  on. If it stays there, check `%LOCALAPPDATA%\QuestLHSync\questlhsync.log`:
  a `no camera buffers found` line means the headset part doesn't know this
  headset or OS build yet. Please open an issue with that line. On the Frame, a
  "questlhsync_frame SteamVR driver isn't running" line means SteamVR on the
  headset hasn't restarted since the install:
  `systemctl --user restart steamvr.service`.
- **"Waiting for base stations":** switch on a tracker or controller.
- **"Finding the base stations" for a long time:** face each base station for a
  few seconds.

## Privacy and security

The PC side writes only to `%LOCALAPPDATA%\QuestLHSync` and only talks to the
headset. The headset part answers anyone on the local network without
authentication. It sends bright-spot positions (never images), the camera
calibration, and the headset's serial number, model and firmware. Use it on a
network you trust. It only reads the cameras while a PC is connected, and
patches nothing on disk. On the Frame, `lhsyncd` logs to the user journal
(`journalctl --user -u questlhsync`).

## Uninstall

- **Quest:** remove the module in the Magisk app and reboot.
- **Steam Frame:** click **Uninstall** in QuestLHSync Installer, or run
  `QuestLHSync-frame/uninstall.sh` on the headset.
- **PC:** with SteamVR closed, click **Uninstall** in the installer, or run
  `vrpathreg removedriver "C:\path\to\questlhsync"` and delete
  `%LOCALAPPDATA%\QuestLHSync`.

## Building

Visual Studio 2022 with C++, the Android NDK, [Zig](https://ziglang.org) and
Python 3:

```
build.bat                        SteamVR driver + dashboard app (SteamVR closed) + out\QuestLHSync-Installer.exe
build.bat installer              only the installer
python magisk\build_module.py    Quest module (Magisk), into out\
python frame\build.py            Steam Frame package, into out\
python release.py                the release files, into out\release-<version>\
python install.py                register driver\questlhsync with SteamVR
python install.py headset        install the module over adb, no reboot
```

Zig cross-compiles the Steam Frame package (`zig` on PATH, or `ZIG` set to it).
On the Frame itself or any arm64 Linux, `frame/build.py` uses `cc` and `c++`
instead.

The Steam Frame's installer app is a Flatpak, built on Linux for the machine's
own architecture (so on the Frame, or any arm64 Linux) with
`python3 frame/installer/build.py`, into
`out/QuestLHSync-frame-installer-<version>.flatpak`. It needs flatpak-builder
and the GNOME SDK:
`flatpak install --user flathub org.flatpak.Builder org.gnome.Sdk//50`.
`release.py` adds it to the release files as `QuestLHSync-frame-installer.flatpak`
when it's in `out/`.

`lhsyncd`'s core (`src/headset/lhsyncd.c`) is shared by both headsets; each adds
its own side behind `src/headset/headset.h` (`magisk/src/quest.c`,
`frame/src/frame.c`).

## License

MIT, see [LICENSE](LICENSE). Third-party code is listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

QuestLHSync is not affiliated with Meta or Valve. Meta Quest is a trademark of
Meta Platforms, Inc.; Steam Frame and SteamVR are trademarks of Valve
Corporation. Rooting a headset and running code inside its system services is
at your own risk.
