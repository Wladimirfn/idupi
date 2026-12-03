# IDUCar as an Android Auto PROJECTION app (usable while driving)

Locator: `odd/tasks/iducar-projection.md` · Engram mirror: `odd/iducar-projection/tasks`
Branch: `feat/iducar-projection` (from `feat/ui-redesign-icons-colors` @ 886684e)

## Objective

The owner sees IDUCar in the Android Auto launcher of their Suzuki, opens the full
IDUCar Compose cockpit on the car screen, and keeps using it while driving. It works
inside `com.idupi.app`, with direct access to the IDUPI ecosystem (alerts, assistant,
voice, home, vehicle).

## Problem and why

- The parked CAR_LAUNCHER activity is hidden. AA logs `Skipping ... IduCarActivity ...
  due to a conflicting driving optimized app` because `IdupiCarMediaService` is in the
  same package. Parked apps also close on motion.
- The Gemini steering button cannot reach IDUPI: there is no voice routing, and media
  keys go to the last player.
- PROJECTION apps (`CATEGORY_PROJECTION_OEM`) coexist with media in the same package and
  are not closed while driving. This was proven 2026-12-03 in the owner's car with
  Fermata Auto 2.0.2, which played YouTube while driving.

## Constraints

- AA admits PROJECTION only when the installer record is the Play Store
  (`installerPackageName=com.android.vending`). On the owner's S24 / Android 17 this
  works with KingInstaller CLASSIC mode; the Shizuku mode fails there. Every IDUPI
  update must be installed the same way, or IDUCar disappears from AA. `adb install`
  and `idupi-push` reset the installer.
- `com.google.android.apps.auto.sdk` (CarActivity, CarActivityService, CarUiController)
  exists only as the unpublished 2019 `aauto.aar`. It must be bundled in the APK, and it
  is unlicensed Google code. It lives in `local-libs/aauto.aar` (gitignored) and
  must NEVER be committed. The projection code compiles only when that file is present.
  Without it, IDUPI builds exactly as before.
- Do not copy Fermata code (GPL-3.0). Use clean-room implementations from the API
  shape only.
- No Jetifier (it would rewrite `android.support.car.*`). Add R8 keep rules for
  `com.google.android.apps.auto.sdk.**`, `com.google.android.gms.car.**` and
  `android.support.car.**`.
- The DHU skips the installer gate and does not simulate speed. Driving behaviour must
  be tested in the car.

## Tasks

- [x] T1 Opt-in build wiring: when `local-libs/aauto.aar` exists, add it plus the
      `src/projection/java` source dir, enable the projection service through a
      manifest placeholder (`android:enabled="${iducarProjectionEnabled}"`), and add
      `<uses name="projection"/>`. Checks: `assembleRelease` succeeds with the aar and
      with it temporarily moved away.
- [x] T2 Hello projection: `IduCarProjectionService : CarActivityService` and
      `IduCarProjectionActivity : CarActivity` hosting a ComposeView. Hide the AA app
      header and menu button. Check: it appears in the DHU launcher and renders.
- [x] T3 Host the real cockpit: extract the shared state/controller from `IduCarActivity`
      so both the phone activity and the projection activity render
      `IduCarCockpitScreen`. Check: DHU touch on the tabs, alerts, assistant and voice.
- [ ] T4 Car ergonomics + runtime crash isolation: rotary/D-pad and steering media keys,
      keep the screen on, night mode from AA, voice-first big targets; a runtime exception in
      the car UI must not kill the IDUPI process. Check: DHU `dpad`/`keycode` commands.
- [ ] T4b Driving-state signal: parked vs moving from the car (SDK sensors such as gear,
      parking brake or speed, if the aar exposes them), with phone GPS speed as fallback.
      Exposed as a StateFlow on the host. Check: DHU and car.
- [ ] T4c Apps hub on the car screen (owner request 2026-12-03): IDUCar is the centre of the
      car. Show the Apps tab and quick apps in projection, with each app rendered ON the car
      screen. The method is decided by the spike (S1). Usage rule: parked means free access
      (YouTube, navigation); driving means access only after an explicit consent that states
      the intended use (audio-only by default; video only if declared for a passenger),
      recorded and expiring per trip.
- [ ] S1 Spike (read-only): how to show a third-party app on the car surface on Android 17.
      Options: (1) own VirtualDisplay plus accessibility `dispatchGesture` with a displayId,
      (2) MediaProjection mirror like Fermata Mirror, (3) built-in Web tab.
- [ ] T5 Delivery path: document and, if possible, script the release build plus the
      KingInstaller classic install, and verify the installer record via adb. Then
      test in the real car while driving.
- [ ] T6 (later) Official fallback: `androidx.car.app` NAVIGATION + `ACCESS_SURFACE`
      rendering of the cockpit in a separate package, in case Google closes PROJECTION.

## Checks

TDD: not configured for this feature. Use ordinary functional checks: unit tests for
pure logic (`./gradlew :app:testDebugUnitTest`), `:app:assembleRelease`, DHU visual
checks, and the real-car drive test.

## Progress

- 2026-12-03: branch created; `aauto.aar` copied to `local-libs/` (gitignored, verified
  with `git check-ignore`).

- 2026-12-03: T1 + T2 done (idu-pi work-1 + parent fix). `assembleRelease` passes with the
  aar and without it; `assembleDebug` passes without it (service `enabled="false"`, no
  projection classes in dex); `testDebugUnitTest` reports 2344 tests, 0 failures. On the DHU,
  AA lists `IduCarProjectionService` as `appCategory=OEM, isParkedOnly=false`.
- Parent fix: the first DHU launch crashed the whole IDUPI process (bubble included) with
  `ViewTreeLifecycleOwner not found from com.google.android.gms.car.cy`, because Compose
  resolves the owners from the window ROOT view, not from the ComposeView. The owners are
  now installed on the ComposeView, `rootView` and `c().decorView`. After the fix the DHU
  renders "IDUCar · Proyección activa" with a live clock and no crash.
- Risk noted for T3: projection runs in the IDUPI process, so any crash there also kills the
  bubble and services. Guard the car UI against crashes.

- 2026-12-03: T3 done (idu-pi work-1). New `IduCarCockpitHost` (main source set) owns all
  cockpit state and actions plus `IduCarCockpitHostContent`; `IduCarActivity` is now a thin
  adapter (-638 lines). The `IduCarPlatform` seam covers mic permission, exit, main app and
  settings; the projection redirects them to the phone. A crash guard shows "IDUCar no pudo
  iniciar" if the host fails to start. `onKeyDown`/`onKeyUp` are forwarded to
  `handleKeyEvent`. Checks: `testDebugUnitTest` 2344/0 failures; `assembleRelease` with the
  aar; `assembleDebug` without it (sha256 unchanged). DHU: the real cockpit renders with live
  alerts and urgent-alert TTS; touch on the Hogar and Voz tabs works; the voice orb enters
  "Escuchando"; no crash.
- Not covered yet: the crash guard only covers startup, so a runtime exception inside the car
  UI can still kill the IDUPI process (handle in T4). The phone `IduCarActivity` path is
  verified only by build and unit tests, not on device.

## Next step

T4 (writer) and S1 (read-only spike) in parallel; then T4b, T4c, T5.
