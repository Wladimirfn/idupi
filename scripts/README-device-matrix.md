# Device matrix

Runs the IDUPI smoke test on the emulator fleet before an APK reaches the
owner's phone. It proves that a fresh install starts, every drawer destination
opens (including Ajustes, the 1.96 regression) and no crash is logged.

## Requirements

- Android SDK at `%LOCALAPPDATA%\Android\Sdk` (or set `ANDROID_HOME` /
  `ANDROID_SDK_ROOT`) with `emulator`, `platform-tools` and the AVDs:
  `idupi-small-29`, `idupi-pixel-31`, `idupi-pixel8-34`, `Pixel_8`,
  `idupi-large-36`, `idupi-tablet-34`.
- CPU virtualization enabled. At most two emulators run at a time.

## Usage

```powershell
# All six prototype phones.
powershell -File scripts/device-matrix.ps1

# One or more AVDs.
powershell -File scripts/device-matrix.ps1 -Avds idupi-small-29,idupi-large-36

# An APK built elsewhere (the androidTest APK is still built from this tree).
powershell -File scripts/device-matrix.ps1 -Apk C:\builds\idupi.apk
```

`-FontScale` (default `1.3`) is applied only to AVDs whose name contains
`large`; the other AVDs are reset to `1.0` before the test.

## What it does

1. `./gradlew :app:assemblePersonalDebug :app:assemblePersonalDebugAndroidTest` once.
2. For each AVD (two in parallel): boot headless
   (`-no-window -no-snapshot -no-audio -gpu swiftshader_indirect`), wait for
   `sys.boot_completed`, disable animations, apply the font scale, install both
   APKs with `-r -t`, clear app data, run
   `DeviceMatrixSmokeTest`, pull screenshots, dump the crash buffer, kill the
   emulator.
3. Write `build/device-matrix/summary.md` and per-AVD folders with
   `screenshots/`, `instrumentation.log`, `crash.log` and the emulator logs.

The smoke test opens the drawer, scrolls to each destination, asserts its top
bar, and writes one PNG per screen to the app's external files dir; the script
pulls them to `build/device-matrix/<avd>/screenshots/`.

Exit code is non-zero when an install fails, the instrumentation test fails,
the app crashes, or fewer than 11 screenshots are produced.
