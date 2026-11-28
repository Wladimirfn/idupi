# Device matrix (emulator prototype phones)

Locator: `odd/tasks/device-matrix.md` · Engram mirror: `odd/device-matrix/tasks`
Branch: `feat/alert-actions`

## Objective

Before an APK reaches the owner's phone, run it on a fleet of virtual
phones (small, normal, large, tablet; Android 10 to 16) and prove it
installs, starts, every drawer section opens without a crash, and nothing
is cut off (the 1.96 drawer hid Ajustes on the owner's S24). Owner request
2026-11-28 15:05.

## Current state

- SDK at `%LOCALAPPDATA%\Android\Sdk`: emulator, platform-tools, system
  images android-34 and android-36 (google_apis_playstore x86_64), AVD
  `Pixel_8`; no cmdline-tools (sdkmanager / avdmanager); CPU virtualization
  enabled. App minSdk 29, targetSdk 36.

## Tasks

- [x] T1 Tooling: install SDK cmdline-tools, system images android-29 and
      android-31 (google_apis x86_64); create AVDs: `idupi-small-29`
      (4.7" 720x1280), `idupi-pixel-31`, `idupi-pixel8-34`, `Pixel_8` (36),
      `idupi-large-36` (6.9" + font scale 1.3), `idupi-tablet-34`.
- [x] T2 Instrumented smoke test (`app/src/androidTest`, Compose UI test +
      UiAutomator): launch MainActivity, open the drawer, scroll and open
      every destination (Terminales ... Ajustes), assert each title renders
      and no crash; screenshot per screen into test storage; tolerate "no
      server" states.
- [x] T3 Runner `scripts/device-matrix.ps1`: for each AVD boot headless
      (`-no-window -no-snapshot -gpu swiftshader_indirect`), wait for boot,
      install the APK under test, run the smoke test, pull screenshots and a
      logcat crash filter (`AndroidRuntime`, `FATAL EXCEPTION` for
      com.idupi.app), shut down; write a summary table (device, API,
      install, launch, screens ok/failed, crashes) under
      `build/device-matrix/`.
- [ ] T4 Wire it in: run the matrix before each release (documented in
      the release checklist); first full run with findings fixed.

## Checks

- `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`.
- `scripts/device-matrix.ps1` summary all green.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | (tooling, no repo change) | cmdline-tools 11076708 into `Sdk/cmdline-tools/latest`; images android-29/31 google_apis x86_64; AVDs idupi-small-29 (Nexus 4), idupi-pixel-31 (pixel_5), idupi-pixel8-34 (pixel_7 profile: pixel_8/pixel_9 profiles absent in this avdmanager), idupi-large-36 (pixel_7_pro; font scale set at run time), idupi-tablet-34 (pixel_tablet), plus the existing Pixel_8 (36). |
| T2+T3 | 61c28d3, f9406fd | work-1: `DeviceMatrixSmokeTest` (no server, drawer scroll, 11 destinations, screenshots), `scripts/device-matrix.ps1` (+ README). First real run 16:19: 6/6 PASSED, 0 crashes, 66 screenshots in `build/device-matrix/<avd>/screenshots/` (small-29, pixel-31, pixel8-34, Pixel_8 = API 34, large-36 font 1.3, tablet-34). Runner mitigates a framework crash on uninstall during BOOT_COMPLETED. Parent review of screenshots: Ajustes and Hogar render fine on the 4.7" API 29 and the 1.3 font API 36; finding: an error banner from another screen (Proyectos/Terminales 401) stays visible on later screens -> polish-round T7. |
