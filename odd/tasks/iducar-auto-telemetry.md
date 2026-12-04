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
- [x] S2 Spike (read-only): a 3D renderer usable inside the aauto CarActivity, which is a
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
- [x] A7 Home v2 (owner request 2026-12-03, after the litedash.dev review).
      - Three panels: a large car stage, a small status panel on the side, and a mini
        map under it.
      - Remove the A3 Canvas car: with no model the stage stays blank, and the phone
        keeps only a short import hint.
      - Voice: ONE mic button. Grabar (offline voice note), Resumen and Auto become
        voice commands.
- [ ] A8 Mini map: the web version of the owner's preferred map inside our WebView.
      - Waze has an official embed: embed.waze.com/iframe?zoom&lat&lon&pin, HTTP 200.
      - Google Maps web loads as a top-level page. X-Frame-Options only blocks
        iframes, not a WebView.
      - Position from our GPS; geolocation bridged in the WebView.
      - View-only while moving; a tap opens the native app for navigation.
      - Watch data use and the memory of a second WebView.
- [ ] A9 Charts: live line charts (speed; rpm/coolant/voltage with OBD) over 5/15
      min, plus per-trip charts from A6. Own Canvas.
- [ ] A10 Ficha técnica per vehicle in IDUPI Vehículo, shared with IDUCar and the
      agent.
      - Paste text, the AI extracts the fields, the owner confirms; manual editing too.
      - The owner's car is the Celerio 5MT GL:
        - factory economy 20.1 city / 22.7 mixed / 24.6 highway km/l (20.3 is the AMT
          city figure);
        - 32 L tank, 165/70 R14 tyres, final drive 4.471, gears 3.545/1.864/1.240/
          0.906/0.718;
        - K10C engine, 998 cc, 65 hp, Euro 6c.
      - Uses: range, wheel radius, a gear estimate from OBD rpm and speed, agent
        context.
- [ ] A11 Car analyst agent.
      - The question sends a structured snapshot (spec sheet, live signals, trips,
        real consumption, maintenance, DTCs) to a large model with a car skill. The
        owner requires DeepSeek V4.1 Flash or better; the PC agent default is already
        opencode-go/deepseek-v4.1-flash.
      - Real consumption: a fill-up log without OBD; MAF with OBD.
      - Laboratory figures are optimistic. Injector claims need OBD fuel trims and
        misfire data; otherwise list possible causes only.
      - Owner decision 2026-12-03: when the PC is unreachable, run through the agent
        CLIs in the phone shell (opencode, cmdc, claude, ...) with the owner's own
        providers and keys. This is the planned IDUPI improvement "agents work
        directly from the phone"; A11 depends on it.
- [ ] A5 3D car (code committed 89a94d7; the on-device render check is pending).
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

- 2026-12-03: S2 (explore-1, no web tool; versions verified separately on Maven
  Central).
  - GO on raw Filament + gltfio 1.81.0 (Apache-2.0).
  - TextureView in projection, SurfaceView on the phone; Filament touched only from
    its own render thread.
  - `jniLibs.pickFirsts` for libc++_shared.so; abiFilters arm64-v8a and x86_64.
  - Runtime GLES 3 check; a crash guard that falls back to the Canvas car.
  - NO-GO: model-viewer (frame jitter, WebView memory, file:// GLB fetch).
    SceneView: SurfaceView only and it would force Compose 1.7.
  - Pipeline: gltf-transform (MIT): weld, then simplify (body about 0.08, wheels about
    0.3), then resize 512-1024. Never run `optimize` join/flatten, which would merge
    the wheels. Skip meshopt/draco below 4 MB.
  - Fallback for zones: 2D markers projected over the view.

- 2026-12-03: A5 (idu-pi work-1).
  - Offline pipeline `tools/iducar-model` (our code; gltf-transform/meshoptimizer/sharp,
    MIT/Apache): prints the tree, removes 49 interior roots (144 nodes), splits the
    baked rear wheels into `wheel_rl`/`wheel_rr`, names the fronts
    `wheel_fl`/`wheel_fr` with `spin_*` + `brake_*`, prefixes the
    `light_head`/`light_fog`/`light_brake` subtrees, welds, simplifies per primitive
    (wheels 0.3, body auto-tuned to 0.018 to hit the target), resizes textures and
    prunes. Source 47,344,528 B -> **8,106,676 B (7.73 MB), 100,979 triangles**
    (targets <=120k / <=8 MB). Wheels (world pivots): FL 0.00703,0.00584,-0.00559;
    FR -0.00703,...; RL 0.00707,0.00584,-0.02993; RR -0.00707,... . The rear split
    succeeded; no model file is in the repo.
  - App import: ACTION_OPEN_DOCUMENT for `.glb`, pure validator (magic/version/length,
    JSON chunk, mode-4 triangle count; <=15 MB and <=150k triangles), atomic copy to
    `filesDir/iducar/car-model.glb`; Autor/Licencia persisted; "Quitar modelo"; the
    phone preview uses the same renderer with a SurfaceView.
  - Renderer: raw Filament + gltfio 1.81.0 on one HandlerThread; TextureView in
    projection, SurfaceView on the phone; swapchain per surface; neutral cubemap IBL +
    SH, sun and bloom; auto-framed three-quarter camera; 20 s turntable when parked;
    wheel spin with the 0.29 m radius when moving; night emissive on the prefixed light
    materials; 2D alert markers projected at 10 Hz with pure tested math; p50/p95 frame
    time to logcat every 10 s; GLES3 check and any init/load failure falls back to the
    A3 Canvas car (visible until the first frame).
    - Deviations: filament-utils 1.81.0 is Kotlin 2.4 metadata and this project's
      compiler is 2.2, so the renderer uses raw Filament/gltfio only and implements the
      helpers; compileSdk bumped to 37 (Filament AAR metadata); kotlin-stdlib pinned
      to 2.2.10.
  - APK: 132,749,505 baseline -> 156,130,203 with Filament for all ABIs ->
    **141,629,709 with arm64-v8a + x86_64** (+8.88 MB vs baseline).
  - Tests: 2512, 0 failures (14 new: GLB validator 8, projection 6). Release OK.
  - Not verified on hardware: real GL rendering/import on the phone/DHU, the IBL look,
    wheel/turntable motion, and p50/p95 on the DHU.

- 2026-12-03: A5 (idu-pi work-1).
  - Pipeline `tools/iducar-model` (gltf-transform, MIT):
    - 47.3 MB → 7.73 MB, 100,979 triangles;
    - the body was auto-tuned to a 0.018 ratio;
    - 49 interior roots removed.
  - Wheels:
    - fronts were separate nodes;
    - the rears were baked into both-side meshes and split by lateral sign;
    - result: wheel_fl/fr/rl/rr with spin_* and brake_* children.
  - Lights renamed to light_head/fog/brake with prefixed descendants.
  - Renderer: raw Filament + gltfio 1.81.0, one HandlerThread, TextureView in
    projection, SurfaceView on the phone, a GLES3 check, the Canvas fallback until the
    first frame, alert anchors projected at 10 Hz, and p50/p95 frame times logged.
  - Import: GLB validator (≤15 MB, ≤150k triangles), stored at
    filesDir/iducar/car-model.glb, Author/Licence credit line.
  - Build:
    - compileSdk 37 (Filament AAR metadata);
    - abiFilters arm64-v8a + x86_64;
    - pickFirst libc++_shared;
    - kotlin-stdlib forced to 2.2.10;
    - filament-utils dropped (Kotlin 2.4 metadata).
  - APK 132.7 → 141.6 MB (+8.9 MB; all ABIs would add 23.4 MB).
  - Tests: 2512, 0 failures. Release OK; debug without the aar OK; aar sha unchanged.
  - DHU: the app starts with Filament linked, the home is unchanged without a model,
    no crash.
  - NOT verified: the real render after import (the phone was locked). The optimised
    GLB was sent to the phone through Entregas (dlv-a7896c065689) for the owner to
    import.

- 2026-12-03: A7 Home v2 (idu-pi work-1).
  - Three panels, sized for 800x400 and 533x320 (stage 482x326, status 220x212, map
    220x100 dp).
  - IduCarCarStage (Canvas car) deleted: the stage is blank without a model.
  - The dock is the mic orb plus a status line. CarVoiceCommandIntentParser handles
    the recorder ("graba una nota"), the vehicle briefing ("cómo está mi auto") and the
    alerts summary ("dame el resumen") before the media/general assistant.
  - Tests: 2517, 0 failures. Release OK; debug without the aar OK; aar sha unchanged.
  - DHU verified: three panels, one mic, credit line, empty "Mapa" slot, no crash.
- 2026-12-03: A5 on-device bug 1, fixed.
  - Engine.create failed with "No implementation found ... nCreateBuilder": no JNI
    libs were loaded once filament-utils was dropped.
  - Added Filament.init() and Gltfio.init() before Engine.create().
  - Both renderers now run on the phone (Adreno 750, GLES 3.2): p50 about 8-17 ms,
    p95 about 18 ms.
- 2026-12-03: A5 on-device bug 2, open: the car is not visible. The phone preview is
  black and the DHU stage is blank, although frames render. Suspected camera framing
  or scale: the Sketchfab model is tiny, with a bbox of about 0.02 units.

- 2026-12-03: A5 on-device bugs 2-4.
  - 41f448a: the View was never bound to the Scene, and gltfio got a heap buffer.
    The decal sheet spanning the car is now hidden.
  - Pipeline v3:
    - error-bounded meshopt with lockBorder plus a quality gate;
    - the body went from 1,214 back to 12k triangles; 149,983 triangles total,
      9.2 MB;
    - tyres are limited by about 1.3-5.5k disconnected tread islands.
  - Owner idea: a clean Blender re-export (scratchpad scripts/clean_export.py):
    - one `car` root, applied transforms, metres (3.695 m);
    - spin_* empties at the wheel centres;
    - delivered as "Celerio 3D limpio" (dlv-c3e8d7ff1452), imported by the owner.
  - 95039c3: root cause of the "giant tyre", proven with a transform log. The
    separate pivot entity's transform instance (145) collided with the FL rim's
    instance, so the 97.5x pivot matrix was written into the rim's local transform.
    - The pivot is now asset.root.
    - The wheel spin composes with the cached base matrix.
  - Phone after the fix: four normal wheels and a clean background; the body glows
    neon (lighting/emissive still to tune).
  - The DHU after the fix is NOT verified: adb wireless dropped and the phone is
    disconnected.
- TODO: fold the Blender clean-export step into tools/iducar-model.
- 2026-12-03: A5 look fixes (verified on the DHU with the owner's clean model).
  - Floating mirrors and antenna: the wheel spin cached Filament transform
    instances, which can be reordered, so the spin matrices landed on other
    nodes (offset = the wheel pivot). Fix: cache the spin entities and resolve
    the instance every frame.
  - Neon glow on rims and frames:
    - gltfio shares one MaterialInstance per material;
    - the light_* keyword match always hit "light";
    - lens instances shared with body parts are now excluded;
    - non-light emissive (the decal atlas) is cleared.
  - Dark paint:
    - there was no reflection environment;
    - new IduCarStudioEnvironment: a procedural cubemap with mips (overhead
      soft box, side strips, high front/back boxes) plus matching 2-band SH;
    - weak top key light (20k lux), sunny-16 exposure, PBR Neutral tonemapper,
      no bloom.
  - Framing: same distance as before, aimed lower so the car clears the mic bar.


## Next step

- A4 (detail screen in IDUCar and IDUPI).
- Real-phone import + DHU visual check of A5; the phone OBD card and a real dongle are
  still unverified.
