# IDUCar Auto section: vehicle signals, GPS speed now, ELM327 OBD2 ready

Branch: `feat/iducar-projection` (it builds on the projection cockpit).
Research: Engram `idupi/iducar/litedash-study`. LiteDash is GPL-3.0, so we learn the
techniques only and never copy code, wording or icons.

## Objective

Give IDUCar an "Auto" data layer and gauges.

- Speed works today from GPS.
- An ELM327 OBD2 dongle bought later just plugs in (Bluetooth classic first) and feeds
  the same gauges: speed, RPM, coolant, voltage, throttle.

## Problem and why

- The owner has no OBD dongle yet (2026-12-03) but wants the section built, so that the
  GPS-backed speed works now and OBD is ready later.
- Today the speed only feeds the driving-state reducer. Nothing is shown, and there is no
  common place for vehicle data with source priority.

## Scope

- In:
  - signal bus with source priority and refcounted demand;
  - GPS speed publisher;
  - speedometer and gauges in the projected cockpit;
  - ELM327 protocol core and Bluetooth SPP link;
  - OBD repository with reconnect policy;
  - phone-side dongle picker in Vehículo.
- Out (later docs or tasks):
  - BLE, Wi-Fi and USB links;
  - DTC/readiness/trips/0-100;
  - TPMS;
  - factory TPMS over OBD (never from OBDb, which is CC BY-SA).

## Constraints

- Apache-2.0: our own code, written from the public protocol (ELM327 datasheet, SAE
  J1979/J2012). No third-party serial/BLE library.
- 800x400 to 800x480 projected canvas, and 56dp targets in projection.
- Keep `DrivingStatePolicy` behaviour. The bus feeds it; the reducer is not replaced.
- Permissions:
  - `BLUETOOTH_CONNECT` (runtime, requested on the phone only);
  - `BLUETOOTH_SCAN` is not needed, because we list bonded devices only;
  - legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` capped at maxSdk 30.
  - The car screen never asks for permissions.
- No hardware is available. The ELM327 core is verified with a scripted fake link in JVM
  tests that replays real-format replies (echo, `SEARCHING...`, multi-frame, `NO DATA`,
  `?`, late `>`).
- Never commit `local-libs/`. Each task is a work-unit commit; push and PR are the owner's
  decision.

## Tasks

- [x] A1 Signal bus + GPS speedometer (works now).
      - `IduCarSignals`: signal ids; sources GPS < OBD < CAR with a priority; publish and
        clear per source; value and source per signal; refcounted `want`/`unwant`.
      - GPS speed and the car sensors publish to the bus; the driving-state signals read
        from it.
      - A speedometer gauge in the projected cockpit: big number plus km/h plus a source
        tag "GPS"/"OBD"/"AUTO", and "—" when there is no data.
      - JVM tests.
- [x] A2 ELM327 core + Bluetooth SPP link + OBD repository (ready for a future dongle).
      - AT init: ATZ, ATE0, ATL0, ATS0, ATH0, ATAT1, ATSP0, then a 0100 probe with a long
        deadline extended on SEARCHING/BUS INIT. Resync is silence followed by ATI.
      - Supported-PID page walk; ATDPN and ATRV.
      - Fast PIDs (0D, 0C, 11) and slow PIDs (05, 42/ATRV), polled only when wanted.
      - Bounded failures, and a "car silent" state.
      - SPP link: secure, then insecure, then channel-1 fallback; remember the flavor per
        MAC; close() cancels.
      - Repository states OFF/CONNECTING/ON/ERROR, with a retry policy (pure, tested) and
        a reconnect when Bluetooth turns back on.
      - Phone UI in Vehículo -> IDUCar: "Adaptador OBD2" lists the bonded devices; pick,
        connect/disconnect, status.
      - Cockpit pill: OBD state.
      - Tests run the core against a fake link.
- [x] A3 "Mi Auto" home (owner request 2026-12-03).
      In IDUCar the centre is the user's car. The rail "Voz" tab becomes "Auto", with a
      car+AI icon; voice stays as the AI inside that tab, as a compact orb.
      - The home shows the car in the centre: the 3D model from A5 when imported,
        otherwise our own flat car illustration.
      - Status around the car:
        - speed;
        - OBD live values when connected (coolant, voltage, RPM);
        - alerts count;
        - next maintenance from the garage;
        - km;
        - a check-engine/DTC state.
      - The existing "Auto" quick button opens this view.
      - A "Ver detalle" entry goes to A4.
      - Includes the gauge component: animated fraction in `drawWithCache`, compact ring
        below 130dp, design tokens with contrast clamping, fit text.
- [ ] A4 Car detail screen, in BOTH IDUCar (car screen, parked only for the deep parts)
      and IDUPI (phone, Vehículo).
      - Live OBD values: speed, RPM, coolant, intake air, battery/module voltage, engine
        load, throttle, fuel level when PID 2F is supported, run time.
      - Check-engine (MIL); DTC read (modes 03/07/0A) with our own Spanish explanation per
        code family; DTC clear with confirmation, parked only.
      - Readiness monitors, useful before the revisión técnica.
      - Trip log: distance, time, average speed; fuel when MAF/5E is available.
      - Only PIDs the car reports as supported are shown.
      - Note: lights, doors and seatbelts are NOT in standard OBD; they need
        manufacturer CAN and are out of scope. "Lights on" in the 3D view follows the
        car's NIGHT sensor or the theme.
- [ ] S2 Spike (read-only): a 3D renderer usable inside the aauto CarActivity, which is a
      ContextWrapper and not an Activity, and inside the phone app.
      - Compare SceneView/Filament vs `<model-viewer>` in a WebView.
      - Criteria: license, APK size, FPS on the car surface, node access (wheels,
        lights, body), emissive materials, TextureView vs SurfaceView in projection.
      - Also the offline optimisation pipeline (gltf-transform: simplify, texture
        resize, meshopt/draco) and what Filament's gltfio decodes.
- [ ] A6 Trips, automatic odometer and maintenance reminders (owner idea 2026-12-03).
      - Trip detection from the bus speed (any source):
        - per trip: start/end, moving time vs stopped time, distance, average and max
          speed;
        - persisted log; parked stops shorter than N minutes stay in the same trip.
      - Distance: GPS fix-to-fix distance, filtered by accuracy and by tiny moves while
        parked; OBD speed integration when connected; OBD PID A6 (odometer) when the car
        supports it, which then wins.
      - Odometer: the owner's last confirmed odometer plus accumulated trip km, labelled
        "estimado". It only counts while IDUPI/IDUCar runs in the car, so after about 30
        days, or on a big jump, ask "¿Cuánto marca tu odómetro?". A confirmation
        re-anchors it.
      - Maintenance onboarding: ask once for the last oil change, brakes, tyre rotation,
        air filter, coolant, battery, revisión técnica, SOAP and permiso de circulación
        (date and km). Intervals are editable; generic defaults only, no
        manufacturer-specific claims unless verified. Reuse the existing
        MaintenanceRecord nextDueKm/nextDueDate.
      - Reminders:
        - in IDUCar, spoken only while parked or at trip end ("Te faltan 500 km para el
          cambio de aceite");
        - an IDUPI phone notification;
        - shown on the Mi Auto home chips (A3).
- [ ] A5 3D car.
      - The owner's model is "2024 Suzuki Celerio GL" by Ddiaz Design on Sketchfab:
        CC BY-NC-SA 4.0, about 1.02M faces, no animations.
        - Personal use only, with credit shown in the app.
        - NEVER bundle it in the repo or a Play build.
        - The owner imports the (optimised) GLB from the phone: Vehículo -> "Modelo 3D
          de mi auto"; it is stored in the app's files.
      - A PC script optimises it to about 80k faces and 1k textures.
      - Procedural animation:
        - wheels spin with speed;
        - an idle turntable while parked;
        - headlights emissive at night;
        - alert zones glow: engine (DTC), battery (low voltage), coolant (hot),
          tyres (later TPMS).
      - The credit line shows on the model view.

## Checks

- `./gradlew.bat :app:testDebugUnitTest -q`
- `./gradlew.bat :app:assembleRelease -q` with the aar.
- With the aar renamed: `./gradlew.bat :app:assembleDebug -q`, then restore the aar.
- DHU visual check of the projected cockpit.
- TDD: not configured for this project (no session or project setting); ordinary
  functional checks plus new JVM tests per task.

## Delivery

Forecast is about 1200 authored lines over 3 commits. Strategy: ask-on-risk; a PR or
chain is decided by the owner when they want to merge.

## Progress

- 2026-12-03: the GLB was downloaded to the PC Downloads folder: 2024_suzuki_celerio_gl.glb,
  47 MB.
  - gltf-transform inspect: a Sketchfab configurator export with 50 named parts, about
    695k upload vertices and 28 textures at 1024 px.
  - Separate nodes for: YNC_ZXIP_EX_FL_RIMS, YNC_ZXIP_EX_FR_RIMS, EX_HEAD_LAMPS,
    EX_FOG_LAMPS, REAR_BREAKLIGHT_GLOW, ORVM light glow, doors.
  - 25 interior parts can be dropped. The rear wheels' naming is still to be located.
- 2026-12-03: the owner wants a full car view, not just the speedometer.
  - The IDUCar centre must be "my car" with its state.
  - Details live in both IDUCar and IDUPI.
  - Making IDUCar the default system launcher is noted for later.
  - Model license checked via the Sketchfab API: CC BY-NC-SA 4.0, so it is imported at
    runtime and never bundled.
- 2026-12-03: doc created after the LiteDash study. The owner has no dongle yet.

- 2026-12-03: A1 (idu-pi work-1).
  - `IduCarSignals`: SPEED_KMH plus RPM/COOLANT_C/VOLTAGE_V/THROTTLE_PCT;
    sources GPS(1) < OBD(2) < CAR(3). publish(null) removes only that source;
    value/source/reading apply a 5 s staleness check; clear(source); refcounted
    want/unwant; StateFlow snapshot with the reading timestamp for Compose.
    NaN/Inf/negative values and speed > 300 km/h are rejected.
  - Host: updateGpsSpeedKmh publishes GPS and updateCarSpeedKmh publishes CAR;
    DrivingStatePolicy and its reducer tests are unchanged. The projection
    reports the phone GPS permission to the host for the "no data" hint.
  - Projected cockpit: compact 46 dp speedometer card above the alerts column
    (COCKPIT tab only; hidden in immersive, absent on the phone). Big number
    animated with animateFloatAsState (250 ms), "km/h", source tag
    GPS/AUTO/OBD, "—" plus hint when stale or missing, want/unwant in a
    DisposableEffect. Previews at 800x400 and 533x320.
  - Tests: 2425, 0 failures (9 new for IduCarSignalBusTest). Release OK; debug
    without the aar OK; aar sha256 unchanged.
  - DHU verified at 800x400: the card shows a live "0 km/h · GPS" reading from the
    phone above the alerts; no crash. Not verified: 533x320, and a moving speed.

- 2026-12-03: A2 (idu-pi work-1).
  - New `data.vehicle.obd` package: `ObdLink`, `FakeObdLink` (tests),
    `Elm327Session` + parser, `ObdPids`, `ObdRetryPolicy`/`ObdState`,
    `ObdBondedDevice`, `ObdPollingEngine`, `BluetoothSppObdLink` + factory,
    `ObdRepository` + provider.
  - Session: ATZ 4 s (ATI fallback), ATE0/ATL0/ATS0/ATH0/ATAT1/ATSP0 2 s each,
    0100 10 s extended up to 3x on SEARCHING/BUS INIT, ATDPN/ATRV 2 s, PID 2 s.
    `supportedPids` walks 0100..01E0 while the page's last bit is set. Resync is
    150 ms of silence (max 1.5 s) then ATI. Echo/spaces/prompt/frames are parsed;
    NO DATA is a miss, `?`/ERROR a failure.
  - Poll: demand from `IduCarSignalBus.wanted`; fast 0D/0C/11 every round with a
    60 ms gap; slow 05 and 42/ATRV every 2 s; three consecutive failures are
    swallowed with a resync, the fourth declares the link lost, clears OBD values
    and closes. A Mutex serializes link access.
  - Retry: 8 s for five attempts, then 15/30/60 s capped; NO_PERMISSION and
    NOT_PAIRED stop. Bluetooth STATE_ON reconnects after a 2 s settle.
  - Config: `obdEnabled = false`, `obdDeviceAddress = null`, migration test added.
  - Phone: Vehiculo -> IDUCar "Adaptador OBD2 (ELM327)" with bonded devices (name
    + MAC), radio pick, on/off switch, live Spanish state, BLUETOOTH_CONNECT
    runtime request, and the pairing hint. The manifest already had
    BLUETOOTH_CONNECT and the legacy BLUETOOTH/ADMIN capped at 30.
  - Cockpit: OBD badge in the speedometer card (green when ON, amber otherwise,
    hidden when disabled); OBD speed already shows the "OBD" source tag.
  - Repository runs only while the phone or projection surface is resumed; no
    service. Host attaches/detaches its bus.
  - Tests: 2471, 0 failures (30 new). Release OK; debug without the aar OK; aar
    sha256 unchanged.
  - Not verifiable without hardware: the real SPP sockets/flavor fallback, real
    ELM timings/replies, and the ECU's actual supported PIDs and polling cadence.

- 2026-12-03: A3 "Mi Auto" home (idu-pi work-1).
  - Rail: the first tab is "Auto" (DirectionsCar + AutoAwesome badge in
    projection; the Mic stays on the phone), still the default. The Auto tab is
    also selected while the new detail view is open.
  - Home (projected COCKPIT): the car stage takes the content width; a compact
    56 dp orb, one-line strip and [Resumen][Grabar][Auto] row sit over the stage
    bottom; the right column holds the compact speed gauge (A1 value/source/hint)
    and the status chips (alerts, MIL, maintenance, OBD state, coolant, voltage,
    rpm, km). Four chips at 533x320, up to seven at 800x400; "Ver detalle" opens
    the DETAIL tab.
  - The big alerts column left the home only. The alerts tab, the rail badge and
    the auto-speak are unchanged; the "Alertas N" chip opens the tab.
  - Car stage: own Canvas hatchback; wheels spin from the bus with a 0.29 m
    radius (clamped), 4 s idle bob while parked, night headlight glow, pulsing
    halos for engine/battery/coolant/tyres. Thresholds: coolant >105 C WARN and
    >115 C DANGER; battery <11.8 V engine off, <13.0 V running WARN, <11.0 V
    DANGER; MIL DANGER; tyre input WARN.
  - IduCarGauge: arc dial, compact ring below 130 dp, fraction animated in the
    draw phase, "—" without data. IduCarTokens adds radii/type and a tested WCAG
    contrast helper.
  - Detail: every bus signal with value/unit/source/freshness, OBD state and
    protocol. A4 seam: extraSections. A5 seam: modelRenderer on the stage.
  - Demand: home wants speed/coolant/voltage/rpm; detail wants all signals.
  - Previews: 800x400 and 533x320 parked-GPS, moving-OBD and coolant-hot.
  - Tests: 2498, 0 failures (27 new). Release OK; debug without the aar OK; aar
    sha256 unchanged.
  - Not verified on the DHU: both layouts, animation smoothness and the real car
    stage look.

- 2026-12-03: A3 DHU verified at 800x400.
  - Rail "Auto" with the car+AI icon; the Canvas car hero.
  - Right column: speed ring "0 km/h GPS", chips Alertas 2 / Mantención Al día /
    Kilometraje 24.532 km, and "Ver detalle".
  - Compact voice dock with Resumen/Grabar/Auto.
  - The detail panel shows the 4 gauges, "OBD: deshabilitado en el teléfono" and the
    signal table with source and freshness.
  - No crash. Not verified: 533x320, wheel spin at a real speed.

## Next step

- S2 renderer spike: running.
- The owner downloads the Celerio GLB (1k).
- Then A4 (detail screen in IDUCar and IDUPI) and A5 (3D car).
- The DHU check of A2 passed: the cockpit is unchanged, the OBD badge is hidden while
  disabled, and there was no crash. The phone OBD card and a real dongle are still
  unverified.
