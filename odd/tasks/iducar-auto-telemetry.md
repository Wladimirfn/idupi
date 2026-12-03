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
- [ ] A2 ELM327 core + Bluetooth SPP link + OBD repository (ready for a future dongle).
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
- [ ] A3 Gauge family + cockpit design pass.
      - Design tokens with contrast clamping.
      - A gauge composable: animated fraction drawn in `drawWithCache` with no
        recomposition per reading; arc and compact one-row ring below 130dp; digital.
      - Cockpit gauge column: speed always; RPM/coolant/voltage only while OBD is on.
      - Fit-to-box text helper.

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

## Next step

Projection T4i (web app icons, translucent draggable bubble), then A2 (ELM327 core,
Bluetooth SPP link, OBD repository).
