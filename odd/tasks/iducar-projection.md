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
- [x] T4 Car ergonomics + runtime crash isolation: rotary/D-pad and steering media keys,
      keep the screen on, night mode from AA, voice-first big targets; a runtime exception in
      the car UI must not kill the IDUPI process. Check: DHU `dpad`/`keycode` commands.
- [x] T4b Driving-state signal: parked vs moving from the car (SDK sensors such as gear,
      parking brake or speed, if the aar exposes them), with phone GPS speed as fallback.
      Exposed as a StateFlow on the host. Check: DHU and car.
- [x] T4c Apps hub on the car screen (owner request 2026-12-03): IDUCar is the centre of the
      car. It uses the Fermata Auto technique, clean-room: web apps run INSIDE IDUCar as a
      WebView with a tuned UA and autoplay allowed, and injected JS controls the `<video>`
      (play/pause/seek), bridged to a native media session so the steering keys and IDUPI
      voice control them. Apps: YouTube, YouTube Music, Google Maps web, Waze live map, plus
      sites the owner adds. Owner usage rule: PARKED = video free; DRIVING = audio only
      (video surface hidden, audio continues); video while driving ONLY when the user asks
      for it for a third party (passenger) and signs a usage consent, recorded with date and
      trip and expiring at the end of the trip. Gate on `DrivingStatePolicy` and
      `carForbidsVideo` (car DRIVE_STATUS_NO_VIDEO bit). Web maps have no turn-by-turn voice;
      offer a jump to the native Waze/Maps AA apps for that.
- [x] S1 Spike (read-only): how to show a third-party app on the car surface on Android 17.
      Options: (1) own VirtualDisplay plus accessibility `dispatchGesture` with a displayId,
      (2) MediaProjection mirror like Fermata Mirror, (3) built-in Web tab.
      Result: the owner pointed at Fermata Auto running YouTube on the DHU. Fermata uses
      option 3 (m.youtube.com in a WebView with JS control), so the spike's claim that
      "YouTube web fails in WebView" was wrong. Option 1 (own VirtualDisplay) stays as
      plan B for native-only apps and has not been probed.
- [x] T4f Immersive web on the car screen (owner car test 2026-12-03: "queda un espacio muy
      pequeño para moverme en la web"). In projection, the Web surface gets a full-screen
      mode: the rail and top bar are hidden, and a small floating pill gives back to the
      cockpit, play/pause and a toggle for the merged chrome row. The driving pill, the
      AUDIO_ONLY overlay and the consent gate keep working in immersive mode.
- [x] T4g Alerts heard once (owner car test 2026-12-03): the same HIGH alert is re-announced
      on every car start.
      - Root cause: `lastAutoSpokenNoticeId` and `autoSpeakThrottle` in
        `IduCarCockpitHost` are in-memory, and a new host is created on each projection
        session.
      - Fix: persist the auto-spoken notice ids (bounded, with timestamps) and never
        auto-announce one twice.
      - When an alert finished speaking in the car (TTS utterance done, not interrupted),
        dismiss it automatically, both local notices and bridge mode.
      - Pure policy plus tests.
- [x] T4h YouTube/Google account for the car web apps (owner request 2026-12-03): sign in
      once on the phone and have the car ready.
      - The projection WebView shares the app's CookieManager, so a phone-side "Conectar
        cuenta" screen in Vehículo -> IDUCar opens a full-screen WebView at the Google
        sign-in with the tuned Chrome-Mobile UA, continuing to m.youtube.com.
      - Then `CookieManager.flush()`, plus a "Cerrar sesión" action.
      - Risk: Google may block sign-in in embedded WebViews ("este navegador no es
        seguro"). The owner verifies on the phone; if it is blocked, report the
        alternatives instead of faking it.
- [x] T4i Web apps polish (owner DHU review 2026-12-03, after signing in to YouTube Premium
      on the phone; the shared session works in the car).
      (a) Real icons. Priority order:
          1. the installed native app's icon from PackageManager (YouTube, YouTube Music,
             Google Maps, Waze, Google);
          2. the site's own /favicon.ico or apple-touch-icon, fetched from the site and
             disk-cached;
          3. the brand-colour mark.
          The rail, the Apps grid and the immersive pill all use the same icons.
      (b) "YouTube appears twice": the projected rail repeats every web app below the
          separator with a generic globe (`projectedWebApps` in `IduCarCockpitUi`).
          Remove that list. The Web rail button shows the current web app's real icon
          and label.
      (c) The immersive pill covers YouTube's search/cast buttons (top-end). Make it a
          translucent floating bubble:
          - collapsed by default to one 56dp semi-transparent bubble with the app icon
            or a play state;
          - tap expands it to [Salir] [play/pause] [⚙], and it auto-collapses after 4 s;
          - draggable anywhere, snapping to the nearest screen edge, with the position
            persisted in IduCarConfig.
      (d) Bug seen on the DHU: tapping "Salir" leaves immersive and the same tap
          position lands on the top-bar "Volante" button, which started the
          steering-key learning mode. Guard against tap-through: ignore top-bar input
          for ~400 ms after leaving immersive, or make sure the exit control never sits
          over a top-bar action.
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

- 2026-12-03: T4 + T4b done (idu-pi work-1 + parent fixes).
  - `SupervisorJob` + `CoroutineExceptionHandler` on the projection scope.
  - `runAction` guard on car UI callbacks.
  - `FLAG_KEEP_SCREEN_ON`.
  - Car night mode via uiMode and the NIGHT sensor, as a non-persisted override.
  - Focus rings and 56dp targets in projection only.
  - `DrivingStatePolicy` + `IduCarProjectionSensors` using the support-car `CarSensorManager`
    obtained through `Car.createCar().connect()`.
- Parent fixes:
  - The host rejected `SENSOR_RATE_UI` ("Illegal sensor rate 2"). Rates are now tried
    NORMAL, UI, FAST, FASTEST.
  - The DHU only reports sensors [9 NIGHT, 11 DRIVING_STATUS]. DRIVING_STATUS is now a
    driving signal: 0 = Parked, restricted = Moving with unknown speed.
  - Added `carForbidsVideo` (the NO_VIDEO bit).
- Checks:
  - `testDebugUnitTest`: 2361 tests, 0 failures (17 in `DrivingStatePolicyTest`).
  - `assembleRelease` with the aar passes. The worker verified `assembleDebug` without
    the aar.
  - DHU: the pill shows "Estacionado", and after `restrict all` it shows "En movimiento";
    day theme follows the car; no crash.
- NOT verified:
  - D-pad focus on the DHU: `dpad down/click` showed no visible focus change.
  - Composition-time exceptions still crash the process. Compose rejects try/catch around
    composables, so there is no supported boundary.
  - The GPS fallback is inactive because ACCESS_FINE_LOCATION is not granted.
- Roadmap, separate features later (owner 2026-12-03):
  - "Auto" telemetry: OBD-II over Bluetooth (ELM327) and monitoring devices.
  - Chilean vehicle records with alerts: revisión técnica, SOAP, permiso, multas, recalls.
    alertavehiculo.cl only names registrocivil.cl, prt.cl and mtt.gob.cl as sources, so a
    source-verification spike comes first.

- 2026-12-03: T4d (owner-reported fixes, idu-pi work-1).
  - Web tab crash fixed: `No OnBackPressedDispatcherOwner` came from `BackHandler` in
    IduCarParkedWebPanel. The projection activity now owns an `OnBackPressedDispatcher`,
    installed on the view tree and provided as a CompositionLocal, and the car BACK key is
    routed to it. An audit found no other Activity-only API reachable from the car UI.
  - Theme: persisted `IduCarThemeMode` AUTO/DAY/NIGHT replaces `nightMode`, migrated from
    the legacy key (existing installs keep NIGHT/DAY). AUTO uses the car NIGHT signal, then
    NOAA sunrise/sunset at the last location, then 19:00-07:00. It is re-evaluated every
    30 s, and the button cycles the modes.
  - GPS fallback: FINE/COARSE location uncapped (the cap came from the Xiaomi scale BLE
    scan, which still requests it only on SDK <= 30). Requested from Vehículo ->
    Configuración de IDUCar only; while-in-use only; starts on the next resume after a late
    grant.
  - Checks: 2375 tests, 0 failures; `assembleRelease` with the aar; `assembleDebug` without
    it (sha256 unchanged).
  - DHU: Web tab opens YouTube inside IDUCar with no crash; theme cycles
    Noche -> Auto (light at midday) -> Día.
  - Not verified: dusk auto-switch, GPS permission flow on the phone, WebView fullscreen
    and IME on the car display.

- 2026-12-03: T4c (idu-pi work-1).
  - VideoAccessPolicy + TripLifecyclePolicy: a trip ends after 10 min parked or at session
    end, and the consent dies with it.
  - Append-only consent log at `noBackupFilesDir/iduCar-video-consents.jsonl` (never
    uploaded).
  - Projected Apps grid: YouTube, YouTube Music, Google Maps, Waze live map, Google,
    Noticias, plus owner-added sites; native nav handoff.
  - Own JS media bridge (`window.__idupiMedia`, re-injected every 4 s for SPAs) with a
    native transport bar.
  - Chrome-Mobile UA (no `wv` token).
  - Steering single-press debounced after the 850 ms double-tap window.
  - Spanish voice intents ("pon X en YouTube", pausa, siguiente...).
  - Checks: 2402 tests, 0 failures; release with the aar and debug without it pass.
  - DHU: Apps grid renders and YouTube opens. `restrict all` covers the video with
    "Solo audio mientras manejas" plus transport and "Habilitar video para un pasajero";
    the consent sheet opens.
  - BUGS found on DHU (800x400 car surface):
    (a) the "Firmar consentimiento" button is below the fold and unreachable;
    (b) the web toolbar plus transport bar leave YouTube about 130 px tall;
    (c) the tiles use a generic globe icon.
  - Not exercised: actual playback, the JS transport on a real video, voice intents,
    native nav handoff, custom-site add/remove.
  - Safety note: `Unknown` state with no car DRIVING_STATUS returns SHOW_VIDEO. Real AA
    head units report DRIVING_STATUS (the DHU does), so the car signal normally decides.
    If the car does not report it, only GPS speed > 5 km/h gates video.
- [x] T4e Compact car layout for 800x400/800x480:
      - one-row web toolbar with the transport merged in, or an auto-hiding overlay;
      - consent sheet with an always-visible sign button (no scrolling needed);
      - favicons on the tiles.

- 2026-12-03: T4e (idu-pi work-1), projection-only layout.
  - One 56dp web chrome row: back, forward, host label, prev, play/pause, next, overflow
    (reload, add site, seek ±10 s). The WebView gets ~83% of the panel at 400 dp and ~77%
    at 320 dp.
  - Two-column consent sheet with a pinned [Cancelar] [Firmar consentimiento] footer.
  - Compact AUDIO_ONLY overlay.
  - Brand-colour marks for the built-in tiles; `/favicon.ico` from the site itself for
    custom tiles, falling back to a letter.
  - Previews at 800x400 and 533x320.
  - 2402 tests, 0 failures.
  - DHU verified end to end: Apps -> YouTube (web takes most of the height); `restrict all`
    -> audio-only overlay; consent sheet with the sign button visible and disabled until
    purpose + checkbox are set; after signing, the video shows while moving with the badge
    "Video habilitado por consentimiento (pasajero)". No crash.
  - Not verified: the consent log on disk (release build is not debuggable; covered by
    tests), real video playback and JS transport, voice intents, native nav handoff.

- 2026-12-03: owner drove with release 2.33 installed via KingInstaller
  (installer=com.android.vending verified).
  - "probé el sistema y funciona".
  - Issues: the web area is too small (T4f) and the same alert repeats on every car start
    (T4g).
  - Request: YouTube account login (T4h).
  - No crashes in the crash buffer. The sensor logs had rotated out before they could be
    read.
  - Test loop from now on: adb install for the DHU (the DHU ignores the installer), then
    push the APK to Downloads and the owner reinstalls with KingInstaller before driving.

- 2026-12-03: T4f + T4g (idu-pi work-1).
  - T4f: immersive web in projection. The rail and top bar collapse to 0 and the WebView
    fills the surface. A top-end pill holds [Salir] [play/pause] [chrome toggle]. BACK
    leaves immersive first. `IduCarConfig.immersiveWeb` defaults to true.
  - T4g: `IduCarHeardAlerts` persisted in `noBackupFilesDir/iduCar-heard-alerts.json`
    (200 ids, 7 days). The id is marked before speaking. Dismiss happens only on TTS
    `onDone` of that exact utterance, for auto-spoken alerts and "Leer"; the "Resumen"
    never dismisses.
  - Tests: 2408, 0 failures.
  - DHU verified:
    - YouTube fills the car surface in immersive and a video plays; the pill shows pause
      while it plays.
    - `restrict all` gives a full-surface "Solo audio" overlay with the real song title.
    - "Salir" returns to the cockpit.
    - "Leer" on the Mercado Pago alert removed it after full speech (Alertas 2 -> 1).
    - No crash.
  - Not verified: heard ids across a real car restart; the BACK key path on a real head
    unit.

- 2026-12-03: T4h (idu-pi work-1).
  - Phone row in Vehículo -> Configuración de IDUCar: "Cuenta para apps web (YouTube,
    Google)", with Conectar cuenta / Cerrar sesión and a status line.
  - `IduCarWebAccountActivity`: a WebView with the tuned UA at the Google
    ServiceLogin -> m.youtube.com.
    - Success = a YouTube page with SAPISID/SID/__Secure-3PSID, then flush.
    - Blocked = /signin/rejected, disallowed_useragent, or the "no seguro" text; shows
      a clear Spanish message. No bypass is attempted.
  - Sign-out expires only the Google/YouTube auth cookies.
  - The car WebView accepts cookies and third-party cookies.
  - Tests: 2416, 0 failures. The app launches without crash.
  - PENDING (owner): a real sign-in on the phone. Google may block embedded-WebView
    sign-in.

- 2026-12-03: T4i (idu-pi work-1).
  - Icons: IduCarWebAppIcons = native app icon (host->package pure map) ->
    custom-site /favicon.ico then /apple-touch-icon.png (own site, HTTPS,
    cacheDir disk cache) -> existing brand mark. Manifest <queries> gains the six
    packages. Apps grid, Web rail button and immersive bubble share it.
  - Rail: removed the repeated projected web-app list. The Web button shows the
    current/last app icon and a short label (fallback globe + "Web").
  - Immersive bubble: collapsed 56 dp circle (alpha 0.55) with app icon and
    play/pause dot; tap expands to [Salir][play/pause][chrome] (alpha 0.85, 56 dp
    targets), auto-collapses 4 s after the last interaction; draggable with
    snap-to-edge + vertical clamp; edge + y fraction persisted once on drag end
    (default right, y=0.45). Hidden while the consent sheet is open.
  - Tap-through: top-bar actions ignore input for 400 ms after Salir/BACK leaves
    immersive; Salir consumes its whole gesture.
  - Tests: 2441, 0 failures (16 new). Release OK; debug without the aar OK; aar
    sha256 unchanged.
  - Not verified on the DHU: icon appearance, bubble drag/snap, and the guard in
    the real projection input path.

- 2026-12-03: T4i (idu-pi work-1).
  - Icons: the native app icon via PackageManager (6 packages added to <queries>), else
    the site's own favicon/apple-touch-icon disk-cached, else the brand mark.
  - The rail repeat list was removed; the Web button shows the current app's icon and
    label.
  - Translucent bubble:
    - collapsed 56dp at alpha 0.55, expanded row at 0.85;
    - auto-collapses after 4 s;
    - drag snaps to the nearest edge and is persisted once, as fractions;
    - default position: right edge at 0.45.
  - `IduCarTapThroughGuard` blocks the top bar for 400 ms after leaving immersive.
  - Tests: 2441, 0 failures.
  - DHU verified:
    - real icons for YouTube, YT Music, Maps, Waze and Google; Noticias falls back to
      "N" because the app is not installed;
    - YouTube Premium is signed in through the shared phone session;
    - the bubble no longer covers search, expands on tap and can be dragged down;
    - "Salir" returns to the cockpit without triggering learning mode;
    - the rail Web button shows the YouTube icon;
    - no crash.

Owner tries the T4h sign-in and the T4i web-app polish on the DHU; meanwhile
odd/tasks/iducar-auto-telemetry.md A2-A3, then T5: release build installed with KingInstaller CLASSIC, verify
`installerPackageName=com.android.vending`, enable IDUCar in AA "Personalizar launcher",
then a drive test in the Suzuki.

- 2026-12-03: T4h (idu-pi work-1).
  - Vehiculo -> IDUCar gains "Cuenta para apps web (YouTube, Google)" with the
    Conectada/Sin conectar status, "Conectar cuenta" and "Cerrar sesion".
  - The phone sign-in is a full-screen activity WebView with the car panel's tuned
    Chrome-Mobile UA (no "wv"), JS/DOM storage on, third-party cookies accepted, https
    only and no file access. It loads the YouTube ServiceLogin and succeeds on a
    YouTube URL with Google auth cookies (SAPISID/SID/__Secure-3PSID + Google session
    names); then CookieManager.flush() and "Cuenta conectada".
  - Google block: URL contains /signin/rejected or disallowed_useragent, or the page
    text matches (English/Spanish); it shows the fixed message and never loops.
  - "Cerrar sesion" expires the Google/YouTube cookie names on .google.com,
    .youtube.com, accounts.google.com and m.youtube.com (plus host-only variants),
    then flushes; removeAllCookies is not used.
  - Car panel now calls setAcceptCookie(true) and acceptThirdPartyCookies(webView,
    true) so it consumes the same session.
  - Tests: 2416, 0 failures (8 new for IduCarGoogleSessionPolicy). Release OK; debug
    without the aar OK; aar sha256 unchanged.
  - Not verified on the owner phone: whether Google allows the sign-in inside this
    WebView, and the car YouTube account end to end.
