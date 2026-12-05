# IDUCar cockpit redesign

## Objective

Make the IDUCar cockpit feel like a designed car product instead of an
AI-generated dashboard, inspired by (not copied from) the Tesla Model 3 home
screen. The owner's car (a silver 2023/2024 Suzuki Celerio 5MT GL) is the hero.

## Problem

- The current home still "looks like AI": generic cards, chips and pills.
- The top bar repeats information the side panel already shows ("Mi Suzuki",
  the status pill, Volante, Auto).
- The 3D car is always the blue factory paint; the owner's car is silver.
- The mini map is an empty slot.
- Settings such as the steering-wheel button and light/dark mode live in the
  top bar instead of a settings section.

## Why

The owner wants a premium, coherent cockpit that keeps IDUPI's own colours and
works at a glance while driving.

## Scope (owner request, 2026-12-03)

- Paint colour picker with the six Celerio factory colours (Azul Metálico, Rojo
  Perla, Blanco Perla, Marrón, Plata, Gris). Plata is the default.
- Visual language:
  - One UI structure with selective "liquid glass" (frosted, translucent)
    surfaces, not glass everywhere;
  - keep IDUPI's chosen colours.
- Driving scene:
  - parked → the car turns on the turntable;
  - moving → the car is seen from behind, driving on a road that scrolls
    under it;
  - parked again → back to the turntable.
- Mini map working (A8), asking for precise location when used.
- Navigation look:
  - the route drawn big on the map, GTA style;
  - while driving, a rally-style turn arrow with the distance in metres.
- Settings section: the steering-wheel options and light/dark mode move there.
- Top bar:
  - remove "Mi Suzuki", Volante, Auto and the parked/status pill;
  - keep the current height, made longer;
  - one pill with the browser's now-playing title and prev/play/next buttons;
  - the same pill also shows the local temperature, the wind, the phone
    battery and the signal.

## Constraints

- Not an exact Tesla copy: original layout and art.
- Driver distraction: view-only map while moving; large touch targets.
- Artifacts in English; UI copy in neutral Spanish.
- The 3D model is runtime-imported only (CC BY-NC-SA), never bundled.

## Tasks

- [x] R1 Paint colour picker: six factory colours, Plata default, persisted in
  IduCarConfig, applied to the paint material at runtime (phone preview and
  projection).
- [x] R2 Settings section in the cockpit: steering-wheel button options and
  theme (Auto/Claro/Oscuro) move out of the top bar.
- [x] R3 Top bar pill:
  - browser now-playing title plus prev/play/next;
  - temperature and wind for the current location;
  - phone battery and signal.
  - Remove Mi Suzuki, Volante, Auto and the status pill.
- [x] R4 Visual language pass: One UI layout plus selective liquid glass, IDUPI
  palette, Tesla-inspired composition of stage, side panel and map.
- [x] R5 Driving scene: rear chase view with a scrolling road while moving;
  the turntable while parked; animated transitions.
- [x] R6 Mini map (absorbs A8): a live map in the map slot, a precise-location
  request on use, view-only while moving, tap to open the full map.
- [ ] R7 Navigation guidance (owner decision, 2026-12-03: hybrid, Waze
  preferred).
  - The mini map stays OpenStreetMap.
  - Guidance comes from Waze or Google Maps, which keep their live traffic.
    IDUCar reads their navigation notification (next turn, metres, street,
    ETA) and shows a rally-style arrow plus metres on the stage.
  - Route line: when the trip starts from IDUCar ("llévame a X"), IDUCar knows
    the destination. It opens Waze with it (waze:// deep link), geocodes it
    and draws its own OSM route big on the mini map, GTA style.
  - Trips started directly in Waze get the arrow and metres only, unless the
    notification exposes the destination.
  - The owner has a desktop PC, so capture happens on the phone itself. Using
    the existing InboxNotificationListener access, a recorder saves Waze and
    Google Maps navigation notifications locally during real drives, and they
    sync to the PC later.
  - Two providers behind one "next turn" source:
    - Waze notification, when Waze is navigating;
    - otherwise IDUCar's own OSM route (OSRM steps give maneuver plus metres),
      which works without Waze, with no live traffic.
  - The destination always reaches Waze through its public deep link
    (waze.com/ul?ll=lat,lon&navigate=yes). As far as is known, Waze offers no
    public API that pushes turn-by-turn to other apps.
  - Shared contract (done by the parent):
    data/vehicle/nav/IduCarNextTurn.kt holds IduCarManeuver, IduCarNextTurn
    and IduCarNavGuidanceBus (a fresh app reading wins over the own route).
  - [ ] R7a Notification guidance (worktree r7-guidance, work-1):
    - a tolerant Waze/Google Maps notification parser in Spanish and English;
    - a bounded local recorder of raw navigation notifications;
    - wiring in InboxNotificationListener, independent of the followed apps.
  - [ ] R7b Rally arrow on the stage (worktree r7-guidance, work-1): a
    Canvas-drawn maneuver arrow, large metres, the street, and the roundabout
    exit. Shown only while the bus has guidance.
  - [ ] R7c Own route (worktree r7-route, work-3):
    - "llévame a X" from IDUCar geocodes through Nominatim;
    - the route comes from OSRM;
    - a thick GTA-style polyline on the mini map;
    - OSRM steps publish IDUCAR_ROUTE turns from the live position;
    - the Waze deep link opens with the destination.

- [ ] R7d Voice robustness (owner request, 2026-12-04):
  - log the voice routing decision only (route, cancel, PC, local AI,
    command), never the spoken text;
  - cancel a stuck request:
    - tapping the orb while it is thinking, or swiping the mic, cancels it;
    - cancelling stops the PC agent run or the on-device inference;
  - fix the LiteRT-LM SIGSEGV in callback_thread (cancel/close race, seen
    2026-12-04 10:59:54);
  - a manual switch in Ajustes for the on-device AI. It stays the
    fallback when the PC is unreachable (owner decision);
  - wider "take me to X" phrasing, and let the on-device AI hand a
    destination to the route;
  - verify on the DHU that Waze opens through the Android Auto host
    (startCarActivity).
  - PC bridge cancel note (2026-12-04): the bridge has no cancel endpoint.
    Cancelling the cockpit coroutine aborts the OkHttp call and closes the
    connection, but `/iducar/ask` keeps running on the PC. A
    `POST /iducar/ask/cancel` with a turn id is still needed for a true
    remote kill.
- [ ] R7e Smarter routing after the owner's drive test (2026-12-04):
  - Merged in `060acbd` (worker `3976ac6`, `c5ab8c7`, `5decaf9`; parent
    `36bcfe3`: the car releases the local model right after every answer,
    failure or cancel). Installed; 2742 tests green. Waiting for the
    owner's device check.
  - Heat finding: with the model unloaded, the phone still ran hot while the
    DHU projection stayed open (RenderThread 50 %, Filament 21 %, map
    WebView 14 %). Cockpit render cost is a follow-up (frame cap when idle).
  - PC first, implemented:
    - `askPcAgentIfReachable` now returns a typed outcome
      (`Answer` / `Unreachable` / `Failed` / `TimedOut`). A started turn is
      polled for up to 90 s; the cockpit banner switches to
      "Tu PC está pensando…" after 5 s through the coordinator's
      `pcTurnSlow` flow.
    - The pure `CarPcFallbackPolicy` sends only `Unreachable` or `Failed` to
      the on-device model. `TimedOut` answers "Tu PC no respondió a tiempo.
      Inténtalo de nuevo." and never loads the local model.
    - Cancelling the cockpit job still aborts the local long poll. The PC has
      no cancel route for phone-agent turns (only
      `GET /api/v1/phone/agent/turns/{id}`; there is no DELETE or cancel
      call in `IduPiClient`/`RealIduPiClient`), so the remote turn keeps
      running until it finishes. TODO left in the coordinator.
  - City geocoding, implemented:
    - query cleanup drops leading articles/fillers ("la ciudad de", "el",
      "la", "al", "a la", "a") and trailing punctuation;
    - a settlement search (`featureType=settlement`, limit 3, no viewbox)
      runs in parallel with the biased search (limit 5);
    - selection: exact settlement name (accent/case-insensitive), else the
      first biased name containing the query, else an unbounded retry, else
      the settlement's first result;
    - common path is exactly 2 Nominatim requests. The outcome kind is logged
      at `IduCarVoice`: `settlement`, `biased`, `unbounded`, `none` or
      `http-error` (never the query). Pure cleanup/selection tests added.
  - Projection "Abrir mapa", implemented: `openNavigation` now uses the same
    `startCarActivity` chain as `navigateTo`: package launch intent first,
    then `CAR_ACTION_NAVIGATE` with the last known position, then
    `IduCarNativeNavigation.open` last. Attempts are logged.
  - Local AI destinations, implemented: the car system line carries four
    short examples ("quiero ir a Osorno", "llévame al mall", "cómo llego a
    Temuco", "qué hora es") and stays under 400 characters. The hand-off
    parser now accepts "Ruta:", "RUTA -", and leading whitespace or quotes.
    Tests updated.
  - Evidence: owner's logcat, PC health 200 but 14 s budget expired, Gemma
    loaded on GPU; Osorno/Temuco resolved to a volcano/street; "Abrir mapa"
    threw Permission Denial on the virtual display.
  - Not verified on the device: the parent checks it.
- [ ] R8 Cockpit render cost (owner, 2026-12-04). Evidence: with the model
  unloaded, the projected cockpit cost 133 % CPU (RenderThread 50 %,
  Filament 21 %, map WebView 14 %), and the skin reached 42 °C.
  - Parked: the car stops spinning. It rests in a fixed side view and the
    owner can drag it to turn it. Render on demand (drag, state change,
    asset load) instead of every vsync.
  - Driving: cap the 3D frame rate (about 30 fps). Throttle the idle
    marker and orb pulses and the map updates.
  - Implemented on feat/iducar-r8-render (worktree r8-render), pending device
    check:
    - `IduCarFramePacer` (pure, tested): parked and idle only a 1 fps safety
      heartbeat; dragging, drag inertia, the parked/driving blend, asset
      loading/streaming and driving cap at 30 fps; a dirty flag (paint,
      night mode, speed, debug speed, resize, surface attach, asset ready)
      always renders the next vsync. The Choreographer stays registered;
      only `renderer.beginFrame`/`render` and the scene update are skipped.
    - dt is measured since the last rendered frame (clamped to 0.1 s), so
      animations do not jump after a skip.
    - Parked pose: no turntable advance. The default is the driver-side
      profile: `IduCarDriveScene.parkedCarAngle` = 118.0° for a nose at +Z
      (298 on the turntable), -62° for a nose at -Z. It is the parked camera
      azimuth (about 28°) plus 90°, which squares the car's left,
      driver-side flank (+Z nose, left-hand-drive) to the camera.
    - Drag: horizontal drag on the model surface turns the car at 0.4°/px
      plus a short release inertia that stops in about 0.47 s
      (`IduCarParkedPose`, tested). Taps still work: the detector only wins
      after horizontal touch slop, so the voice dock and vertical scrolling
      are untouched. The last angle is remembered in memory per model for
      the app session.
    - `model_markers` pulse removed (static halo); `orb_pulse` only runs
      while LISTENING or THINKING.
    - Mini map: at most one JS position push per second, and while parked
      only after a 5 m move; Leaflet zoom/fade/marker animations disabled.
      R7c route layer untouched. The page had no pulsing marker or other
      always-running CSS/JS animation, so the push throttle is its whole
      change.
    - Debug: `Log.d` under tag `IduCarRender` every 10 s with frames
      rendered, frames skipped, the window and the current mode (no personal
      data).
    - Checks: 2,767 tests green (315 suites, 0 failures, 0 errors,
      0 skipped), assembleDebug green.
- [ ] R8b Fixes from the owner's second DHU test (2026-12-04, branch
  `feat/iducar-r8b-fixes`):
  - Destination fallback: a biased or unbounded result whose name does not
    contain the query is now the last resort. On a miss the geocoder asks
    Photon (`osm_tag=place`, Chile bbox `-76,-56,-66,-17`, limit 5, plus
    lat/lon when the car position is known) and accepts a name within 2 edits
    (3 for queries of 10+ characters) or one that starts with the query.
    "llévame a punta arena" now resolves to Punta Arenas instead of
    "Punta Cerro de Arena". Common path stays at 2 Nominatim requests; the
    outcome logs as `photon` (never the query).
  - Car drag: the R8 detector lived on the AndroidView node, below the
    projection TextureView interop layer, so `onModelDragStart` never ran on
    the DHU (the render log stayed at the 1 fps heartbeat). The gesture now
    lives on the cockpit stage Box, claims in `PointerEventPass.Initial` after
    the horizontal slop, and consumes; the dock band is excluded so its
    swipe-to-cancel still works. `IduCarRender` logs "drag start"/"drag end".
    R8 inertia and pacing untouched.
  - Routing label: `IduCarVoiceDecision.OFFLINE` renamed to `ASSISTANT`; it
    always meant "free-form question, PC first, then on-device".
  - Checks: 2,783 tests green (316 suites, 0 failures, 0 errors,
    0 skipped), assembleDebug green. Pending device check.
- [ ] R8c Waze-grade destinations (owner's third DHU test, 2026-12-04,
  branch `feat/iducar-r8c-places`):
  - Speech matcher tolerates the usted-form mis-hearing "llame al / llame a
    la / llame a" plus "lléveme/llevame/llévanos/lleva me/yévame/llevarme a",
    "quiero ir a", "voy a", "vamos a", "ir a" and "dónde queda/está". The
    tú-form call "llama a <contact>" stays out of navigation and reaches the
    PC call path.
  - Geocoder: on a Nominatim miss Photon now runs without `osm_tag`, so a
    mall, a street or an address can answer. Acceptance: at least 60 % of the
    meaningful query tokens (stopwords and numbers ignored) in name + street
    + city, or the R8b fuzzy name rule. A query with a number prefers the
    matching address feature over the bare street. The fused call also
    covers misspelled cities, so a miss costs one Photon request. Settlement
    first path unchanged.
  - Waze search fallback: when the geocoder still misses, the raw
    destination goes to the car app's own search instead of stopping at "No
    encontré". `IduCarPlatform.searchDestination`: projection asks the car
    host with a `geo:0,0?q=` NAVIGATE intent, then the Waze ul, then the
    phone chain; phone tries the Waze ul, then `geo:0,0?q=`. The reply is
    "Buscando <X> en Waze." and no own-route line is drawn. Attempt labels
    are logged, never the query.
  - Diagnostics: the `geocode miss: ...` shape line is unchanged.
  - Checks: 2,790 tests green (316 suites, 0 failures, 0 errors,
    0 skipped), assembleDebug green. Pending device check.
- [ ] R7f Cancel the PC turn: a server endpoint to cancel a phone agent
  turn, plus a client call from the car cancel and the 90 s expiry.
  - Server: `POST /api/v1/phone/agent/turns/{id}/cancel` (same auth/mount as
    the other phone agent routes) answers `200 {turn}` with `cancelled`, `404`
    for an unknown id and `409 TURN_NOT_ACTIVE` for a turn that already
    finished or was already cancelled. `store.cancel()` alone only flips the
    status; the route also aborts the turn's `AbortController`, whose runner
    listener sends `SIGTERM` to the Claude child, so the agent stops working
    on the PC. A queued turn is marked cancelled and never spawns. The
    owner-turn grant is revoked.
  - Client: `IduPiClient.cancelPhoneAgentTurn(id): Boolean` with a default
    `false`; `RealIduPiClient` posts the route and treats 404/405/501 as
    "not supported" (false, silent), 409 as already over (true).
  - Coordinator: on `CancellationException` (car swipe/orb tap) or the 90 s
    `TimedOut` after the turn started, fires the cancel under
    `NonCancellable` with a 3 s cap. A turn the poll saw DONE/FAILED/CANCELLED
    is never cancelled. Logs only `pc turn cancel: sent|unsupported|failed`
    under `IdupiCarAssistant`, never the prompt. TODO(R7e) removed.
  - Tests: server cancel route (running/queued/terminal/unknown/method/log
    redaction) and Android `CarPcCancelPolicyTest` (decision plus canceller
    plumbing through a seam). Pending device check.
- [ ] R9a Reliability after the owner's place test (2026-12-04):
  - "Abrir mapa" logs "openNavigation WAZE started via car-launch" but the
    car screen does not change: a launcher intent through startCarActivity
    is accepted and ignored. Use the car NAVIGATE intent path that works.
  - Two voice routes stopped right after the geocode: no navigateTo, no
    "searching in the navigation app" line. Something cancels the voice job
    about 2 s in. Find it, log the cancel reason, and fix it.
  - Implemented on feat/iducar-r9a-reliability (worktree r9a-reliability):
    - projection "Abrir mapa": one car NAVIGATE intent whose geo is the
      active own-route destination, else the current position, else
      `geo:0,0?q=` so the navigation app opens its search. The launcher
      intent is gone; the phone launcher remains the last attempt, with the
      same attempt logging.
    - voice cancels: every path funnels through one method that logs
      `voice job cancelled: reason=<orb-tap|swipe|new-prompt|lifecycle|
      other>` (never the words). Navigation runs on a host-lifetime scope,
      apart from the assistant job, and `navigateTo`/`searchDestination` run
      under NonCancellable, so a pause/stop or an unrelated cancel cannot
      kill a route that already started. `IduCarVoiceCancelPolicy` (pure) is
      unit tested.
    - geocoding: optional Google Places (New) Text Search first when the
      owner saved a key (phone Ajustes → IDUCar card, masked field, encrypted
      with the same Android Keystore AES-GCM helper as the connection tokens;
      the car surface has no keyboard, so the field lives where the phone
      config lives).
      `geocode: google` on a hit; a local 4,500-call counter per calendar
      month answers `geocode: google-cap` and never calls Places again that
      month; empty, error or missing key fall through to the unchanged OSM
      chain.
    - candidates for R9b: `IduCarGeocoder.searchCandidates(query, near,
      limit = 3)`, the host's `placeOptions` (up to 3, 15 s TTL, cleared on
      cancel or choose) and `choosePlaceOption(index)`, which reroutes with
      the own route plus navigateTo. `IduCarPlaceOption` is the shared
      contract; distance is straight-line ("1,2 km", "350 m").
    - Still open: the exact cancel trigger needs the next device log; every
      path now logs its reason.
- [ ] R9b Cockpit right column and typing (owner's layout request, 2026-12-04):
  - Type to the agent from the voice dock.
  - The right column becomes equal-width piles: a compact speed pile (speed
    and odometer only); a bigger map pile moved up; an alerts pile at the
    bottom, aligned with the voice dock.
  - When a destination is asked, the candidate places slide out from the
    map pile's side, the way Waze or Google Maps show them; tapping one
    reroutes.
  - Implemented on feat/iducar-r9b-layout (worktree r9b-layout).
    - Three equal-width piles in one Column: speed 72 dp, map 124 dp and
      alerts 64 dp at 800x400 (home height 308 dp, 16 dp gaps, 16 dp bottom
      inset). At 533x320: speed 72, map 86, alerts 64, 8 dp gap/inset.
      The alerts pile copies the dock's 64 dp resting height and its bottom
      inset, so top and bottom edges match; it no longer gets the old extra
      spacer gap. The map beats the old 84 dp mini map.
    - Speed pile shows only the big speed plus "km/h" and
      "Kilometraje 24.532 km". Alerts pile shows the alert count and
      "Mantención: al día"; tapping anywhere on it opens CockpitTab.DETAIL.
    - Candidate panel: slides plus fades 200 ms from the map pile's left
      edge over the stage (finite animation), max 3 rows of 48 dp, label and
      detail ellipsized, distance right, first row highlighted, original
      index passed to onPlaceOptionSelected. Preview with 3 options.
    - Voice dock typing: 48 dp keyboard button with contentDescription
      "Escribir al asistente", single-line field with "Escribe al asistente",
      Send IME action and "Enviar"; blank input is ignored and a submit
      closes the field. The host routes the typed text through the same
      dispatchAssistantPrompt as a recognized spoken prompt.
    - New IduCarAutoHome params with defaults (placeOptions,
      onPlaceOptionSelected, onTypedPrompt) and IduCarPlaceOption in its own
      file. The host candidate source is left to the parallel place branch;
      this branch only renders the supplied list.
    - Checks: 2,799 tests (317 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Pending DHU/phone screenshots.
  - Merged with R9a into feat/iducar-projection (33914cc): 2,820 tests
    green, installed, DHU screenshot shows the three piles and the keyboard
    button. Owner test: candidates and reroute work (268 ms reroute).
- [ ] R9c Owner's review of R9 (2026-12-04):
  - Right column: the map takes the old speed-pile plus map area (top); the
    bottom pile, aligned with the voice dock, shows the speed and the
    odometer instead of alerts and maintenance (the rail bell keeps the
    alert count).
  - Typing opens the phone's own soft keyboard: the dock keyboard button
    opens a small phone-side input screen; its text enters the same
    dispatch as a spoken prompt.
  - Turn guidance moves into the top media pill, sharing its space with the
    player, with redrawn, clearer turn arrows.
  - Places answered HTTP 400 on every call: log Google's error status and
    reason (never the key or the query) to tell a bad key from a bad body.
  - Implemented on feat/iducar-r9c-layout (worktree r9c-layout): layout and
    guidance only. Typing (phone soft keyboard) and the Places log belong to
    the parallel owners.
    - Right column is two equal-width piles. At 800x400 (home 308 dp, 16 dp
      gap and bottom inset) the map is 212 dp and the speed pile 64 dp; at
      533x320 (home 246 dp, 8 dp) the map is 166 dp and the speed 64 dp. The
      map absorbs the old speed + map area, minus the normal gap, and keeps
      "Abrir mapa", the R7c route layer and the place-options slide-out
      anchored to its left edge.
    - The speed pile copies IduCarHomeLayout.DOCK_HEIGHT_DP exactly, so its
      top and bottom edges match the voice dock. Speed is 34/38 sp with
      "km/h" and "Kilometraje 24.532 km", sized to fit 64 dp without
      clipping.
    - The alerts/maintenance pile is gone from the home; the rail bell keeps
      the count and CockpitTab.DETAIL still shows alerts and maintenance.
    - IduCarHomeLayout.pileHeights is now a two-pile helper
      (speedDp, mapDp, bottomInsetDp) and its tests were updated.
    - Turn guidance now lives in the top media pill. CockpitTopBar reads
      IduCarNavGuidanceBus, and its freshness ticker runs only while a
      reading exists (R8 idle rule). With a turn, the pill shows the arrow,
      distance and street on one side and compacts the transport on the
      other, hiding the weather slot; with no turn the pill is unchanged.
    - IduCarRallyArrow was rewritten as IduCarManeuverArrow plus a pure
      IduCarManeuverGeometry: one bold rounded stroke, a filled rounded
      arrowhead, correct shapes for straight, slight/normal/sharp both
      sides, U-turn, roundabout with the exit number, merge, forks and an
      arrival pin, a @Preview gallery with all 14 maneuvers, and unit tests
      for the geometry.
    - The voice dock, its keyboard button and the typed prompt are
      untouched. IduCarCockpitHost.kt is untouched; no home parameter was
      removed.
    - Checks: 2,831 tests (321 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Pending DHU/phone screenshots.
  - Implemented the typing and Places-diagnostics halves on
    feat/iducar-r9c-typing (worktree r9c-typing):
    - Typing: the dock keyboard button (48 dp, "Escribir al asistente") no
      longer opens the inline field; it calls the host's new
      requestTypedPrompt() through IduCarPlatform. Both hosts (IduCarActivity
      and the projection) launch IduCarTypePromptActivity on the phone's
      default display with ActivityOptions.setLaunchDisplayId and
      FLAG_ACTIVITY_NEW_TASK. The activity is exported=false,
      excludeFromRecents, singleTop and stateAlwaysVisible|adjustResize; it
      shows a focused single-line field (placeholder "Escribe al asistente"),
      an "Enviar" button and the Send IME action, hands the trimmed text to
      IduCarTypedPromptBus (SharedFlow, replay 0, extraBufferCapacity 1) and
      finishes. The host collects the bus for its whole life and runs
      submitTypedPrompt -> dispatchAssistantPrompt, the recognized-spoken
      path. Blank input is ignored; Back and Cancel close. Logs only
      "typed prompt: phone input opened" and
      "typed prompt: submitted len=<n>". The phone app uses the same activity,
      so there is one input UI; only the dock's inline field was removed.
      IduCarTypedPromptPolicy is unit tested (trim, blank, log line, bus).
    - Places: a non-2xx response now logs one line
      "places: http <code> status=<status> reason=<reason|none>" parsed from
      Google's error JSON; the message, the key and the query are never
      logged. IduCarPlacesErrorParser is pure and unit tested with the 400
      API_KEY_INVALID sample, a 403 API_KEY_SERVICE_BLOCKED and a non-JSON
      body. The body matches the Text Search (New) spec: pageSize 5 (1-20),
      locationBias circle radius 30,000 m (<= 50,000) and languageCode
      "es"/regionCode "CL"; no body change was needed.
    - Checks: 2,830 tests (321 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Pending DHU/phone check of the phone keyboard.
- [ ] R9d Owner's first real-car drive with R9c (2026-12-04). The system
  works in the car (KingInstaller install, installer=com.android.vending).
  Findings and tasks:
  - Drive log: the phone's 5 MiB logcat ring kept nothing from the drive.
    While the projection runs, IDUCar records its own content-free log
    lines (`logcat --pid` of its own process, IDUCar tags only) into a
    rotating file under the app's external files dir, readable with adb.
  - Version 2.34 so the owner can tell builds apart.
  - Addresses: "presidente ibañez 2191" resolved to the neighbourhood
    "Población Presidente Ibáñez" (house number dropped; verified with a
    live probe). A query with a house number must resolve to that house
    (structured Nominatim / Photon housenumber); otherwise hand the full
    text to the navigation app's search instead of a wrong point.
  - Tapping the mini map does nothing: it must open the navigation app,
    like "Abrir mapa".
  - The IDUPI bubble and agent were off after the reinstall (only the
    notification listener ran), and the alerts summary never arrived:
    restart the owner-enabled services after MY_PACKAGE_REPLACED and boot.
    Implemented on feat/iducar-r9d-reply: StartupServiceRestarter restarts the
    local car bridge when the role is PHONE_HOST (same credential check as the
    Vehículo screen) and requests the accessibility bubble/agent rebind when
    phone control or the bubble is enabled. The summary never arrived because
    the car (CAR_CLIENT) fetches its briefing and reply targets from the phone
    host bridge: with the bridge service dead the cockpit had no link.
  - Reply flow after a message is read aloud: "¿Respondes tú o respondo
    con: <suggested reply>?"; "recomendado" sends the suggestion; "respondo
    yo" asks "¿Qué quieres decir?", dictates, cleans grammar with the AI,
    then confirms "¿Envío: <text>? Sí o no" and sends only on yes.
  - Implemented on feat/iducar-r9d-drive (worktree r9d-drive), pending DHU
    and phone check:
    - Drive log: `IduCarDriveLogRecorder` runs one `logcat -v time
      --pid=<own pid>` with every IduCar* tag found in the code
      (IduCarVoice, IduCarProjection, IduCarCockpit, IduCarActivity,
      IduCarBridge*, IduCarConsent, IduCarDriveLog, IduCarHeardAlerts,
      IduCarLauncher, IduCarMiniMap, IduCarModel, IduCarNav,
      IduCarNavRecorder, IduCarRender, IduCarSensors, IduCarTypePrompt,
      IduCarWebAccount) plus `*:S`, while the projection activity lives.
      Lines stream on a background thread into
      `<external files>/logs/iducar-drive.log`, rotating at 1 MiB and
      keeping one `.1` backup; the size decision is a pure, unit-tested
      object. The activity stops and joins the reader in `onDestroy`, so no
      logcat child survives the projection. The recorded lines stay
      content-free: no words, destinations or keys are added.
      adb pull:
      `/sdcard/Android/data/com.idupi.app/files/logs/iducar-drive.log`.
    - Addresses with a house number: a 1-5 digit token after the street
      words ("presidente ibañez 2191") or a "número"/"#"/"N° 2191" marker is
      detected as a house number. The OSM chain then makes one structured
      Nominatim request (`street=<number> <street>`, `city` from the query
      when known, `countrycodes=cl`, `addressdetails=1`) plus one Photon
      request, and accepts only an addresstype house/building or a matching
      housenumber. Without a house-level result the search answers
      `address-miss`, so `runOwnRoute` hands the full original text to
      `searchDestination` and Waze searches the real address instead of
      returning a street centroid or a neighbourhood. "11 de septiembre"
      stays a street name, and Google Places still answers first when a key
      works.
    - Mini map: a transparent full-surface tap layer in `IduCarMiniMap`
      calls the same `onOpenNavigation` as "Abrir mapa" while parked or
      moving. The permission and hint cards and the place-options panel
      stay above it so their own taps still select; the R8 stage drag is
      untouched.
    - Checks: 2,851 tests (323 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green.
    Implemented on feat/iducar-r9d-reply: pure IduCarReplyDialog state machine
    (states, utterance → next state/action) with the host as a thin driver
    over requestVoiceCapture/PendingVoiceReply. Group chats and conversations
    without a live reply action skip the read-aloud dialog.
- [ ] R9e AI-first voice commands (owner, 2026-12-04): spoken (and typed)
  commands reach the agent first, so a misheard phrase is interpreted by
  an AI instead of a regex. The AI returns one structured intent (route,
  cancel route, command, media, reply, briefing, assistant answer). When
  the AI fails, times out or returns nothing valid, the current
  deterministic policies decide, unchanged. Safety rules stay: sending a
  message still needs the reply dialog's confirmation.
  - Implemented on feat/iducar-r9e-ai-intent (worktree r9e-ai-intent),
    pending DHU/phone check:
    - `IduCarIntentRouter`: a pure parsing/decision layer plus one thin AI
      call. The strict Spanish prompt lists the allowed intents with one
      JSON example each and derives the command names from the existing
      deterministic command policy (`CarVoiceCommandIntent.wireName`:
      toggle_recording, read_alerts_summary, vehicle_briefing), so both
      paths share one vocabulary. Media is play/pause/next/previous;
      briefing is the alerts summary; assistant is any general question.
    - The prompt repairs obvious dictation errors ("llame al mall" means
      "llévame al mall"; "llama a mamá" is a call or command, never a
      route) and tells the model to answer with one JSON object only.
    - The parser extracts the first balanced JSON object (string-aware),
      tolerates code fences, prose and an enclosing array, ignores field
      case, and validates the intent plus its required fields. Garbage,
      partial JSON, unknown intents, unknown command names, invalid media
      actions and blank destinations return null.
    - AI call: PC agent first through the coordinator with a dedicated 4 s
      budget (`IduCarIntentRouter.BUDGET_MS`), never the assistant's 90 s
      turn. The on-device model runs only when the owner enabled local AI
      and only after an unreachable/failed PC, under the remaining budget,
      with `releaseNow` after the turn. The router prompt carries no memory
      context and no conversation id. Timeout, unavailable or invalid
      output returns null immediately.
    - Dispatch order: deterministic cancel phrases ("cancela la ruta" and
      the rest) run instantly before the router, so cancelling never waits
      for a network call; then the router; a valid intent goes through the
      existing handlers (`startOwnRoute` with the AI's destination,
      `cancelOwnRoute`, `handleVoiceCommandIntent`,
      `handleMediaVoiceIntent`, `runAlertsBriefing`, the normal assistant
      turn); null runs the unchanged deterministic dispatch. Typed prompts
      enter the same path. The R9d reply dialog keeps its own
      deterministic, negation-safe matching and is never routed.
    - Logs stay content-free: the router logs
      `intent router: <intent|fallback> source=<pc|local|none> elapsedMs=<n>`,
      and the existing decision line now reads
      `decision=<kind> via=<ai|fallback> elapsedMs=<n>`. Words,
      destinations and model replies are never logged or cached.
    - Tests: `IduCarIntentRouterTest` (21 cases: prompt builder, shared
      command vocabulary, valid fixtures, code fences/prose, garbage,
      partial JSON, unknown intents, wrong fields, media/command maps, log
      line) plus the updated `IduCarVoiceRoutePolicyTest`.
    - Checks: 2,907 tests (327 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Router budget: 4 s.
- [ ] R9f map focus mode and readable arrows (owner DHU review, 2026-12-04):
  - Arrows: bigger in the media pill; turn arrows get a longer final leg
    in the turn direction (reads like "->"), so left and right are told
    apart at a glance.
  - Map tap toggles a focus mode instead of opening Waze (no button):
    the map grows to fill the home area and the 3D car hides behind it;
    the agent pile collapses to the mic orb floating over the map (tapping
    the orb shows the full agent pile); the speed pile shrinks toward its
    nearest edge and turns translucent. A second map tap restores the
    normal layout. Waze still opens when a route starts.
  - Auto zoom: when the car starts moving the map zooms in to show the
    streets; on arrival (or when the route ends) it returns to the normal
    zoom. The focus map keeps showing the destination and route like the
    small one.
  - Implemented on feat/iducar-r9f-map-focus (worktree r9f-map-focus),
    pending DHU (800x400) and phone (533x320) check:
    - Arrows: `IduCarManeuverGeometry.TURN_LEG` is 0.46 of the box; a
      left/right final leg now reaches from the centre line to within 0.04
      of the edge, so the horizontal extent is 0.46 (was 0.34). Normal and
      sharp turns keep a vertical stem and a rounded elbow at the pivot;
      slight turns keep the curved shaft and now meet the head with the same
      long leg. The filled rounded head and the shared stroke are unchanged;
      all normalized points stay inside [0,1]. The media-pill arrow is 36 dp
      compact and 42 dp wide (was 30/34). Tests assert the >= 0.45 horizontal
      extent for LEFT/RIGHT, the long leg for all six turn variants, and the
      box containment.
    - `IduCarMapFocusPolicy` (pure, tested): the focused map fills the home
      (700x308 dp at 800x400, 453x246 dp at 533x320); the orb anchors bottom
      start and the speed chip bottom end, 180/136 x 52 dp at 0.6 alpha; the
      map tap toggles and a repeat inside 600 ms is ignored (the drive log
      showed one tap firing twice).
    - Home layout: one stable map call site now sits above the stage and the
      right column. It animates offset and size over 250 ms from the map pile
      to the full home, so the Leaflet WebView is never recreated and keeps
      the destination pin and the R7c route. The car stays composed and
      fades behind the map (no Filament delete/replace; no pause hook exists).
      The resting dock fades out; a floating orb appears bottom start and
      expands the full voice dock over the map on its first tap. The speed
      pile shrinks into the translucent chip. The MapPanel placeholder keeps
      the normal pile geometry.
    - Mini map: the full-surface tap now calls the focus toggle instead of
      `onOpenNavigation`; the explicit "Abrir mapa" chip still opens Waze
      (top end while focused, bottom end while parked). While moving the chip
      is a view-only hint. Leaflet gets one `invalidateSize` after the focus
      animation settles (350 ms).
    - Auto zoom: `IduCarMapZoomPolicy` (pure, tested) keeps a resting overview
      of 15 and zooms to 17 only after > 8 km/h for 2 s. It exits after 8 s at
      <= 3 km/h or when the own route ends; 3-8 km/h keeps the current zoom
      (hysteresis) and unknown speed freezes the decision. `setZoom`/`setRoute`
      do not animate; the map keeps its route after a new fit when already
      zoomed. Leaflet page exposes `setZoom` and `invalidateSize`.
    - Checks: 2,932 tests (329 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Device verification pending.
- [ ] R9g interactive focus map, night fix and car data pile (owner DHU
  review of 2.36, 2026-12-04):
  - Focus map is interactive: pan and pinch zoom; a plain tap (no drag)
    still leaves focus. Manual pan/zoom pauses follow and auto zoom; a
    recenter button returns to the car at the driving zoom and resumes
    follow (auto recenter after 20 s idle while moving).
  - Remove the "Abrir mapa" chip; routes still open Waze.
  - AUTO theme: night when the car reports night OR the sun has set (or the
    clock rule when there is no location). The DHU always reports day, and a
    real car with headlights off would too.
  - The speed pile has spare room: stack tidy car data next to the speed
    (odometer, this drive's trip distance and time, next service) using only
    data the app already has.
  - Implemented on feat/iducar-r9g-map-interactive (worktree
    r9g-map-interactive), pending DHU (800x400) and phone (533x320) check:
    - Focus map: the transparent tap layer exists only outside focus. In
      focus the Leaflet page keeps `dragging`, `touchZoom`,
      `doubleClickZoom` and `scrollWheelZoom` enabled even while moving, so
      drags and pinches reach the WebView. A Leaflet `click` (suppressed
      after a drag) calls the `IduCarMapBridge.onTap` JavaScript interface,
      which runs the same 600 ms debounced toggle on the UI thread; the
      page's `dragend`/`zoomend` call `onInteraction`.
    - Follow/recenter: new pure `IduCarMapFollowPolicy` (tested). A manual
      gesture pauses follow and the auto zoom; the round
      `Icons.Default.MyLocation` control ("Recentrar", 44 dp) appears
      top-end only while not following, recenters at zoom 17 while moving
      (15 otherwise) and resumes follow. Without a gesture, the map
      recenters after 20 s while moving.
    - Auto zoom: `IduCarMapZoomPolicy` is unchanged; its street/overview
      transitions now push `recenterJs`, so zooming in also centres the car.
      Follow position pushes use `map.setView(point, zoom)`, so zoom 17
      keeps the car centred; the page tests assert the recenter and zoom
      strings.
    - "Abrir mapa" is gone from both variants. The mini map no longer takes
      `onOpenNavigation`; routes still open Waze through `navigateTo`.
    - AUTO theme: `IduCarThemePolicy.isNight` is night when
      `carNight == true` OR the solar window says night (time rule when no
      location). The DHU's constant `false` can no longer keep 2.36 light at
      23:43. Tests cover Puerto Montt 23:43 with `carNight=false`,
      `carNight=true` at noon and `carNight=false` at noon; the settings
      copy now says "o si ya anocheció".
    - Car data pile: the big speed stays left with "km/h" underneath. The
      right side stacks small right-aligned rows from data already present:
      Odómetro, Viaje (R9g trip accumulator: GPS fixes from projection
      start, 3 m jitter floor, 15 s gap and 2 km teleport caps; duration
      from the start; pure and tested) and Próx. servicio (existing
      `VehicleMaintenancePolicy`/records through `nextServiceChip`, omitted
      when there is no target). Rows use 7/8 sp at 533x320 and 9/9 sp at
      800x400; the focus chip keeps speed plus odometer only.
    - Checks: 2,965 tests (332 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Device verification pending.
- [ ] R10a IDUCar car data polish (owner DHU review of 2.37, 2026-12-05):
  bigger, more legible text in the car data pile; tapping the pile opens
  the vehicle data view; the focus-mode translucent chip keeps the car data
  rows instead of dropping them.
  - Implemented on feat/iducar-r10ab-car-data (worktree r10ab-car-data),
    device verification pending:
    - `IduCarCarDataPolicy.style` (pure, tested): the wide 800x400 pile keeps
      all three rows at 11/12 sp (was 9/9); the compact 533x320 pile drops
      the lowest-priority row (Próx. servicio) and uses 10/11 sp (was 7/8);
      the focus chip uses 9/10 sp and keeps the odometer and the trip (was
      speed plus odometer only). The big speed stays 38/32 sp.
    - Tapping the pile (and the focus chip) opens CockpitTab.DETAIL. The
      detail tab now ends with a read-only "Vehículo" section: odometer,
      this drive, last trip (km, duration, end time), next service and open
      maintenance alerts, in the cockpit's card style.
    - Focus chip: IduCarMapFocusPolicy `SPEED_HEIGHT_DP` 52 -> 60 and widths
      200/156 dp so two rows fit without clipping; the R9f tap toggle,
      follow/recenter and route layers are untouched.
    - Checks: 2,979 tests (333 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Device verification pending (DHU 800x400 and
      phone 533x320).
- [ ] R10b odometer auto-sum and a tidy IDUPI "Vehículo" section: each
  drive's trip km is added to the active vehicle's odometer when the drive
  ends (persisted, owner can still correct it); the IDUCar hero card becomes
  a car summary (odometer, last trip, next service) with "Abrir IDUCar en el
  teléfono" as a secondary action; the screen is regrouped (summary,
  maintenance, then IDUCar settings in collapsible groups).
  - Implemented on feat/iducar-r10ab-car-data (worktree r10ab-car-data),
    device verification pending:
    - `IduCarOdometerPolicy` (pure, 11 tests): adds whole kilometres per
      checkpoint; the session keeps its last cumulative km, so a repeated
      call never counts twice and the sub-kilometre remainder carries across
      drives. Trips < 0.1 km are ignored. Settle records the trip summary
      (km, duration, end time) and is idempotent by session id. A manually
      edited odometer is preserved (the commit adds to the current value).
    - `VehicleGarageState` gains `driveSession`, `odometerRemainderKm` and
      `lastTrip` (old files decode with defaults).
      `VehicleGarageRepository.checkpointDriveTrip` writes only when a
      kilometre is crossed; `settleDriveTripInBackground` runs on the
      repository's own IO scope because the projection releases the host
      right after `onDestroy`.
    - `IduCarCockpitHost` credits only the projected surface (the phone
      cockpit can never count the same drive twice), checkpoints from GPS
      fixes and settles in `endProjectionSession` (projection `onDestroy`).
    - Vehículo: `CarSummaryCard` replaces `IduCarHeroCard` (name, auto-summed
      odometer, last trip, next service, status pill and the secondary
      "Abrir IDUCar en el teléfono" launch). Garage management, maintenance
      alerts and records keep their place. `IduCarConfigCard` is five
      collapsible groups (Pantalla y modelo 3D, Voz y controles, Navegación y
      Google Places, Cuenta web, Sensores y adaptador OBD2) and
      `VehicleBridgeCard` is "Puente y launcher"; all start collapsed and
      keep every existing control.
    - Checks: 2,979 tests (333 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Device verification pending.
- [ ] R10c vehicle context for the agent: a compact, content-safe vehicle
  summary (model, odometer, last trip, next service, open maintenance
  alerts) reaches the phone and PC agent prompts so the agent can answer
  questions about the car.
  - Implemented on feat/iducar-r10cd-agent-sound (worktree r10cd-agent-sound),
    device verification pending:
    - `VehicleAgentContextPolicy` (pure, tested) builds a neutral-Spanish
      summary from the garage: car name plus make/model/year, odometer, last
      trip (km, duration, end date/time), next service from the existing
      `IduCarHomeStatus.nextServiceChip`, and up to three short open-alert
      titles. The plate, addresses, destinations and contacts are never read;
      the output is capped at 600 characters and missing fields are omitted.
    - `VehicleAgentContextProvider` reads the current garage state (the
      garage repository now starts loading in `IduPiApp.onCreate`, so the
      first prompt already has the car).
    - `PromptMemoryContext` gained `vehicleContext` and `agentContextText`,
      which places the vehicle block first and then the personal memories.
      `PhoneMemoryRepository.buildPromptContext` injects it, so the PC bubble
      turn, the on-device bubble fallback, the car PC turn and the car
      on-device fallback all carry it. The R9e intent router stays stateless
      and does not receive it. Nothing is logged.
    - Checks: 2,993 tests (336 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Device verification pending.
- [ ] R10d water-drop notification sound: one original, pleasant,
  procedurally generated water-like sound (IDUPI's style is the
  transparency and purity of water) for IDUPI notifications and IDUCar
  alerts, with on/off switches in IDUPI settings and in IDUCar settings.
  - Implemented on feat/iducar-r10cd-agent-sound (worktree r10cd-agent-sound),
    device verification pending:
    - `tools/generate_idupi_water_drop.py` reproducibly writes
      `app/src/main/res/raw/idupi_water_drop.wav`: 0.540 s, 44.1 kHz, mono,
      16-bit PCM, peak -6.0 dBFS, a rising droplet with a soft partial and a
      tiny second droplet.
    - `IduPiWaterDropSound` owns the sound URI and the channel migration:
      Android freezes a channel's sound, so every audible channel is created
      as `<base>_v2` (water drop) and `<base>_v2_silent` (no sound), and the
      pre-R10d `<base>` channel is deleted after the twins exist. Notifications
      post on the twin that matches the switch; already-posted notifications
      stay visible. Audible channels migrated: supervisor alerts, deliveries,
      calendar, IDUCar Bluetooth, Android Auto cards, approvals and the phone
      shell pairing channel. LOW/foreground channels stay silent as before.
    - IDUPI switch "Sonido de gota en notificaciones" in Ajustes → Alertas,
      default ON, persisted in `InboxSettings.waterDropNotificationsEnabled`
      (DataStore) and cached for synchronous channel selection.
    - IDUCar switch "Sonido de gota en IDUCar" in Vehículo → Voz y controles,
      default ON, persisted in `IduCarConfig.waterDropSoundEnabled`.
    - `IduCarAlertChime` (SoundPool, navigation-guidance usage) plays the drop
      once before IDUCar speaks an alert summary or a single spoken alert;
      it is released with the cockpit host.
    - Checks: 2,993 tests (336 suites, 0 failures, 0 errors, 0 skipped),
      assembleRelease green. Device verification pending.
- [ ] R10e vehicle spec sheet (A10 from 2026-12-03, never built): every
  vehicle in IDUPI → Vehículo gets a "Ficha técnica" (dimensions, engine,
  transmission, chassis, capacities) the owner can load from a built-in
  catalog or edit by hand. The owner's car is the Suzuki Celerio 5MT GL; the
  catalog ships the three Chilean Celerio versions (5MT GL, 5MT GLX,
  5AMT GLX) from the owner's pasted sheet. The sheet reaches the agent
  context and the IDUCar Vehículo detail. Branch feat/iducar-r10e-spec-sheet.
  - Implemented (d86b2ca, c00b45a; merged 7410eaf; 2.40/141 d11c278),
    device verification pending: `VehicleSpecModels` (sections, keys, sparse
    sheet), `VehicleSpecCatalog` (Celerio 5MT GL/GLX, 5AMT GLX),
    `VehicleSpecSheetCard` with catalog/edit/remove dialogs, repository
    `setSpecSheet`, spec line in `VehicleAgentContextPolicy` (cap 900 chars,
    alerts trimmed first), read-only rows in the IDUCar Vehículo detail.
    Saving keeps source CATALOG only when nothing changed.
  - Checks: 3,009 tests (0 failures, 0 errors), assembleRelease green.
- [ ] R10f online vehicle data (owner, 2026-12-05): the app or the agent
  fetches model spec sheet, maintenance plan, permiso de circulación value
  and car valuation automatically. Research sources first (official SII
  tasación fiscal vs unofficial plate lookups).
  - Owner decision (2026-12-05): combine agent web research with the SII
    tasación; paid plate reports are bought by each user directly.
  - Findings: the SII consult (www4.sii.cl/vehiculospubui) has a 4-digit
    captcha, so the owner consults it in a browser and types the values; the
    app computes the permiso with the official progressive UTM scale (UTM
    January 2026 $69.751, minimum half UTM). Alerta Vehículo has no API,
    sells only a yearly subscription by bank transfer and forbids scraping;
    Autofact sells reports on its web. IDUPI opens the provider and the owner
    pastes the report for agent extraction. The PC agent (phone-agent) has
    WebSearch/WebFetch for market value and maintenance plan research.
  - Branch feat/iducar-r10f-online-data, worker run
    IDU-20261205125333-work-1-cbvx.
- Backlog (owner, 2026-12-04): run agent providers on the phone itself
  (opencode, Claude and others). The owner chooses, through instructions,
  whether a request goes to the phone's agents or to the PC.

## Acceptance criteria

- Each task is verified on the DHU (800x400) and on the phone with
  screenshots I inspect myself.
- `:app:testDebugUnitTest` stays green.

## Checks

- `:app:testDebugUnitTest`
- `:app:assembleRelease`
- DHU and phone screenshots.

## TDD

- Mode: off.
- Source: no project TDD configuration.
- Runner: `:app:testDebugUnitTest` (JUnit4).

## Delivery

- Strategy: ask-on-risk.
- Forecast: about 2,500 authored changed lines, above the 400-line budget. The
  chain strategy is still to be confirmed with the owner.
- Branch: feat/iducar-projection.

## Progress

- 2026-12-03: document created.
- 2026-12-03: R1 done.
  - IduCarPaint enum with six factory colours; IduCarConfig.carPaint defaults
    to SILVER.
  - The picker sits in Vehículo → Modelo 3D.
  - The renderer sets baseColor, metallic and roughness on materials named
    "*paint*".
  - Silver was tuned on the DHU (0.80 base, 0.72 metallic, 0.30 roughness).
  - Checks: 2,520 tests green, release build, DHU screenshot.

- 2026-12-04: R6 merged (39e6f1e).
  - Leaflet + OSM in a WebView; it follows by setLatLng without reloads.
  - CARTO dark tiles at night.
  - "Abrir mapa" opens Waze (the owner's preference).
  - DHU check: real location, heading arrow.
- 2026-12-04: R2/R3 merged (31a1f20).
  - New Ajustes rail tab with the theme and the steering-wheel button.
  - The top bar is one pill: web now playing with prev/play/next, Open-Meteo
    temperature and wind, battery and signal.
  - The merge dropped drivingState, which the mini map needs; re-threaded it.
  - Checks: 2,560 tests green, release build, DHU screenshots of the home and
    Ajustes.
- 2026-12-04: owner bug report on the merged top bar and map.
  - Media buttons blinked and stretched. They were taller than the pill, and
    the play fill vanished whenever the page briefly reported no media. Fix:
    fixed pill height, round buttons, a 4 s no-media hold.
  - "14° · 8 km/h" read as a speed. The values were correct (Open-Meteo gave
    13.8 °C and 7.6 km/h). Fix: thermostat and wind icons plus "°C".
  - The map opened on the Santiago default until GPS answered. Fix: start on
    the freshest last-known fix, and cover the map until there is one. DHU
    check: it matches Google Maps' position.
- 2026-12-04: night mode fixes.
  - Night mini map was blank: CARTO dark tiles now require an API key. Fix:
    OSM tiles with an inverting CSS filter (d24b1a7).
  - Tail lamps glowed white: the export keeps front and rear lamps in
    light_head_. Fix: lamp glow per material (IduCarLampPolicy, 2ea202a).
- 2026-12-04: R5 merged (e0ebc3c), plus the work it needed (2ea202a, ed4ac94).
  - The nose detection used a light_head_ piece, which can be a rear lamp,
    so the chase camera sat in front. It now uses the fog lamps or the
    mirrored brake light.
  - Nothing ever published a speed (updateGps/CarSpeedKmh had no callers).
    New IduCarGpsSpeedFeed: phone GPS speed while the cockpit is shown.
  - The signal bus snapshot let a stale OBD sample hide live GPS; it now
    prefers fresh readings.
  - DHU check with a test GPS provider at about 50 km/h: rear chase view,
    scrolling lane dashes, red tail lamps, back to the turntable when
    stopped. 2,604 tests green.
  - DHU speed simulation: the `speed` sensor needs
    `-c config/default_sensors.ini`, but IDUCar does not read car sensors.
    Use `cmd location providers add-test-provider gps` instead, and remove
    it afterwards.
- 2026-12-04: R4 delegated to design-2 (kimi-k3.1-pro) on
  feat/iducar-r4-visual (worktree IDUPI-worktrees/r4-visual), with strict
  palette, glass and both-theme rules.
- 2026-12-04: R4 done.
  - design-2 (kimi-k3.1-pro) did two passes but stopped mid-work twice without
    committing. I finished it in the main checkout: a missing Offset import,
    an opaque voice dock (the 3D view edge showed through the glass as a
    white band in day), and shorter read-only rows so "Ver detalle" fits.
  - Result: glass top pill, no stage box with a floor glow, a typographic
    speed readout without a ring, a hairline-divided status list, tone colours
    in both themes.
  - DHU checks, day and night at 800x480: all rows visible, "Ver detalle"
    opens the detail view. 2,604 tests green.
  - Not checked on the DHU: the compact 533x320 layout.
- 2026-12-04: R7c implemented on feat/iducar-r7-route (worktree r7-route,
  work-3), pending merge and device check.
  - Nominatim geocoder with the app-only User-Agent, and an OSRM route client;
    both parsers are pure and unit-tested.
  - OSRM maneuver mapping and a pure route follower: 25 m advance, the
    passed-step rule, and 80 m / 3 fixes off route with a 30 s reroute cap.
    The session publishes IDUCAR_ROUTE turns and stops 20 s after arriving.
  - GTA-style route layer on the Leaflet mini map: 13 px outline under a 9 px
    line, day/night colours, destination pin, 400-point cap keeping the ends.
  - Voice hook: "llévame a X" geocodes, routes, draws and opens Waze;
    "cancela la ruta" stops. Location fixes feed the route progress.
  - Checks: 2,647 tests green, assembleDebug green.
- 2026-12-04: R7a/R7b merged (cb660d0) and R7c merged, from work-1 and
  work-3.
  - Merged build: 2,712 tests green, release build installed on the phone.
  - DHU check still pending. The DHU window could not take the foreground
    while the owner was using the PC, so two test taps landed on the owner's
    browser. I stopped and removed the test GPS provider.
  - Risk to confirm with the recordings from a real drive: if Waze only
    re-posts when the maneuver changes, a 20 s freshness window hides the
    arrow mid-leg.
- Open from R6 (deferred):
  - a preferred nav-app setting in Ajustes;
  - no offline tiles yet.

## Parallel plan (owner asked for several workers that do not collide)

- Each worker has its own git worktree and branch, cut from dc8b3fc, under
  `IDUPI-worktrees/`:
  - work-1: R2 and R3, on feat/iducar-r23-topbar;
  - work-2: R5, on feat/iducar-r5-drive (renderer package only);
  - work-3: R6, on feat/iducar-r6-minimap (new files plus the mapContent
    wiring only).
- Workers never install on the phone or use the DHU. There is one phone with
  one package, so I merge each branch into feat/iducar-projection one at a time
  and verify each on the device.
- R4 (the visual pass touches everything) and R7 (needs a route-source
  decision) run after the merges.

## Next step

Review the R4 design worker result on the DHU (day and night, wide and compact), merge, then R7 navigation.

- 2026-12-04: R7d implemented on feat/iducar-r7d-voice (worktree r7d-voice),
  pending DHU/phone check.
  - Routing log: one Log.i line per prompt under tag `IduCarVoice` with the
    decision kind and elapsed ms only (never the prompt or destination).
  - Cancel: orb tap while THINKING or while a job runs, plus a 48 dp
    horizontal/downward swipe on either orb, cancels the job, returns to IDLE
    and shows "Solicitud cancelada." without a long spoken reply.
  - LiteRT-LM close gate: after cancelProcess() the closer waits up to 3 s
    for onDone/onError, late callbacks no-op after close, and the handle is
    never closed concurrently with sendMessageAsync/generateContentStream.
  - Ajustes switch "IA local sin conexión" (default ON); askOnDeviceAi and the
    car briefing honour it. With it OFF and the PC unreachable the reply is
    "Sin conexión con tu PC. La IA local está apagada en Ajustes."
  - Wider nav phrasing (llévame/lleva me, quiero ir a, vamos a, ir a, cómo
    llego a, como llegar a, navega/navegar a, ruta a/hacia, dirígeme a,
    guíame a, take me to, navigate to) with fillers and accents.
  - The car on-device prompt gets the "RUTA: <lugar>" system line; the host
    parses it and starts the own route instead of speaking it.
  - PC side still needs a cancel endpoint (see the R7d note above).
  - Checks: 2,728 tests green, assembleDebug green.
- 2026-12-04: R7e implemented on feat/iducar-r7e-routing (worktree
  r7e-routing), pending device check.
  - PC turn: typed outcome, 90 s poll after the turn starts, 5 s
    "Tu PC está pensando…" banner, local model only on Unreachable/Failed,
    timeout line on TimedOut.
  - No phone-agent cancel endpoint exists on the PC (only GET on a turn), so
    a cockpit cancel aborts the poll but not the remote run; TODO and doc
    note left.
  - City-first geocoding with 2 parallel requests in the common path and an
    outcome-only log; projection "Abrir mapa" now goes through
    startCarActivity; the local AI system line has destination examples and
    the parser accepts the extra forms.
  - Checks: 2,742 tests green (313 suites, 0 failures, 0 errors, 0 skipped),
    assembleDebug green.
- 2026-12-04: R7f implemented on feat/iducar-r7f-cancel (worktree r7f-cancel),
  pending merge and device check. Parent restarts the PC server when it decides.
  - Server: `POST /api/v1/phone/agent/turns/{id}/cancel`; store cancel plus the
    turn's `AbortController` abort, which makes the runner SIGTERM the agent
    child. Queued turns never spawn; grants are revoked. 200/404/409
    (`TURN_NOT_ACTIVE` for a terminal or already-cancelled turn). Unverified on
    the live server: the running one on this PC was not restarted.
  - Android: `IduPiClient.cancelPhoneAgentTurn` (default false), RealIduPiClient
    implementation, coordinator cancel on cancellation and on the 90 s expiry
    (NonCancellable, 3 s cap), TODO(R7e) removed.
  - Checks: server 1251 tests (1250 pass, 1 skipped, 0 failures) plus the
    route file 26/26; Android 2,750 tests (314 suites, 0 failures, 0 errors,
    0 skipped), assembleDebug green.
- 2026-12-04: R8 implemented on feat/iducar-r8-render (worktree r8-render),
  pending device check.
  - Frame pacer with a parked 1 fps heartbeat and a 30 fps active cap,
    parked driver-side pose, drag + short inertia, static alert halo,
    conditional orb pulse, mini map push throttle and Leaflet animations
    off.
  - Checks: 2,767 tests green (315 suites, 0 failures, 0 errors, 0 skipped),
    assembleDebug green.
- 2026-12-04: R8c implemented on feat/iducar-r8c-places (worktree r8c-places),
  pending merge and device check.
  - Matcher: "llame al/a la/a" (usted) and the other speech variants now
    reach the own route; "llama a mamá/Juan" (tú) and "qué hora es" stay out.
  - Geocoder: one Photon call without `osm_tag` on a miss, token-overlap
    acceptance with a 60 % floor, fuzzy-name priority, and matching house
    number over the bare street. Tests cover the mall, the Angelmó street
    address, Punta Arenas and a no-overlap fixture.
  - Fallback: a still-missing destination goes to the car navigation app's
    own search through IduCarPlatform.searchDestination; the reply is
    "Buscando <X> en Waze." and the mini-map route line is skipped.
  - Checks: 2,790 tests green (316 suites, 0 failures, 0 errors, 0 skipped),
    assembleDebug green.
- 2026-12-04: R9c layout and turn guidance implemented on
  feat/iducar-r9c-layout (worktree r9c-layout), pending DHU/phone check.
  - Two piles: map 212 dp over speed 64 dp at 800x400 (home 308 dp); map
    166 dp over speed 64 dp at 533x320 (home 246 dp). The speed pile matches
    the voice dock height, so both edges align; the alerts pile left the
    home and the rail bell keeps the count.
  - Guidance moved into the top media pill, with the transport compacted
    while a turn exists; the pill is unchanged with no guidance. The
    maneuver arrows were redrawn from a pure, unit-tested geometry helper,
    with a preview gallery for all 14 maneuvers and no new assets.
  - Voice dock, typed prompt and IduCarCockpitHost.kt untouched.
  - Checks: 2,831 tests (321 suites, 0 failures, 0 errors, 0 skipped),
    assembleRelease green.
- 2026-12-04: R9d reply dialog and post-update service restart implemented on
  feat/iducar-r9d-reply, pending phone/car check.
  - `IduCarReplyDialog` is a pure state machine (offer, dictate, clean,
    confirm, done). The host only speaks, listens, cleans and sends through
    the existing `requestVoiceCapture`/`PendingVoiceReply`.
  - The suggestion is the Alertas card's draft; when absent, the assistant
    drafts one short sentence with the existing PC-first/local fallback.
    Dictation is cleaned the same way and confirmed before sending.
  - Read-aloud paths offer the dialog; group chats and conversations without
    a live reply action skip it. The Responder button keeps dictation.
  - `StartupServiceRestarter` restarts the PHONE_HOST car bridge and requests
    the accessibility bubble/agent rebind on boot and MY_PACKAGE_REPLACED.
    The missing alerts summary was the car bridge service being off.
  - Checks: 2,873 tests (325 suites, 0 failures, 0 errors, 0 skipped),
    assembleRelease green.
- 2026-12-04: R9e AI-first voice commands implemented on
  feat/iducar-r9e-ai-intent (worktree r9e-ai-intent), pending DHU/phone check.
  **Superseded by R10h (2026-12-05):** the extra short PC router turn is gone;
  the same intents now travel as the `ACCION:` directive of the single agent
  turn, and `IduCarIntentRouter` plus its tests were removed.
  - `IduCarIntentRouter`: strict Spanish router prompt with route,
    cancel_route, command, media, briefing and assistant. Command names come
    from the existing `CarVoiceCommandIntent` wire names, so both paths share
    one vocabulary; media is play/pause/next/previous.
  - Parser: first balanced JSON object (string-aware), code fences, prose and
    an enclosing array tolerated, field case ignored; unknown intents, unknown
    command names, invalid media actions, blank destinations and malformed
    JSON return null.
  - AI call: PC agent first through the coordinator with a dedicated 4 s
    budget, on-device only when local AI is enabled and the PC is
    unreachable/failed, releaseNow after the turn, no memory context or
    conversation id. Timeout, unavailable or invalid output returns null.
  - Dispatch: deterministic cancel phrases stay instant before the router;
    then the router; valid intents reuse the existing handlers; null runs the
    unchanged deterministic dispatch. Typed prompts share the path; the R9d
    reply dialog stays deterministic and is never routed.
  - Logs: `intent router: <intent|fallback> source=<pc|local|none>
    elapsedMs=<n>`, and the decision line now carries `via=<ai|fallback>`.
    No words, destinations or model replies are logged or cached.
  - Checks: 2,907 tests (327 suites, 0 failures, 0 errors, 0 skipped),
    assembleRelease green.
- 2026-12-05: R10a and R10b implemented on feat/iducar-r10ab-car-data
  (worktree r10ab-car-data), pending DHU/phone check.
  - R10a: readable car-data pile (11/12 sp wide, 10/11 sp compact with the
    service row dropped, 9/10 sp focus chip), the pile and the chip open the
    detail tab, and the detail tab gained the read-only "Vehículo" section.
  - R10b: pure odometer policy with whole-km checkpoints, per-session
    idempotency and a carried remainder; settle on projection onDestroy
    through the garage repository; last trip persisted and shown in the
    cockpit and the Vehículo summary. Vehículo is regrouped into the summary
    card, maintenance, and six collapsed settings groups (five in the config
    card plus the bridge card).
  - Checks: 2,979 tests (333 suites, 0 failures, 0 errors, 0 skipped),
    assembleRelease green.

- 2026-12-05: R10h one agent turn with a liveness-based wait (owner, 2026-12-05).
  Branch feat/iducar-r10f-online-data, on top of R10f/R10g.
  - Problem: the car voice path asked the PC agent to classify every phrase
    with a short budget (R9e 4 s, R10g 6.5 s) and then, for questions, started
    a SECOND PC turn capped at 90 s. Big reasoning models need far longer, so
    the router timed out, the keyword fallback guessed, and long answers were
    cut. The owner asked for the idu-pi worker model: start the job, tell the
    driver at once, keep waiting while the agent shows signs of life, and
    deliver when it is ready, without a short fixed deadline.
  - Decision: ONE agent turn per assistant question, no router. Deterministic
    cancel phrases, CarVoiceCommandIntentParser, nav and media parsers stay
    instant and model-free; anything else is one PC turn with a car action
    contract. The reply's first line may be `ACCION: {json}` (route,
    cancel_route, command by wire name, media, briefing); the phone executes a
    valid directive through the existing handlers and speaks the rest. The raw
    line is never spoken, valid or not. The on-device fallback keeps its old
    behavior, including the `RUTA:` handoff.
  - Premise checked: Claude Code 2.1.337 supports `--include-partial-messages`
    with `--print --output-format stream-json`; the frame parser ignores
    unknown frame types (tests cover `stream_event`).
  - Server: `lastActivityAt` (ISO, bumped at most once per second) and
    `activity` (event count) on every turn, fed by any stdout/stderr bytes,
    thinking/partial frames included; `updatedAt` keeps its meaning. GET
    `/api/v1/phone/agent/turns/{id}` exposes both. Optional
    `systemInstruction` (<= 1200 chars, memory-only) carries the car contract
    inside `<turn_instructions>`. The Claude profile now passes
    `--include-partial-messages`.
  - App: `PhoneAgentTurn.lastActivityAt/activity`;
    `IduPiClient.startPhoneAgentTurn(systemInstruction)`; pure
    `PcTurnLivenessPolicy` (60 s stall, 10 min cap mirroring
    `DEFAULT_PHONE_TURN_TIMEOUT_MS`, injected clocks) drives the wait;
    `askPcAgentIfReachable` keeps an explicit budget only for callers that
    need one (vehicle research). A stall or the cap cancels the remote turn.
  - Cockpit: the agent turn runs on the host scope as its own job, so media,
    navigation, command prompts and tab taps never cancel it; a new assistant
    question, an explicit cancel phrase (`cancela`, `olvidalo`, `detente` —
    exact phrases, new `cancel-phrase` reason), an orb/swipe cancel, the host
    release and opening the mic do. Orb THINKING and "Pensando…" at once; the
    banner shows "Pensando · 40 s · 2 pasos"; after 6 s the phone says
    "Lo estoy pensando; te aviso cuando tenga la respuesta." once. A stall
    says "Tu PC dejó de responder. Inténtalo de nuevo."; a caller budget keeps
    the old timeout line.
  - Logs: content-free `agent turn: started` and
    `agent turn: done outcome=<answer|action:<intent>|stalled|capped|failed|unreachable>`
    `elapsedMs=<n> steps=<n>` under `IduCarVoice`, already captured by
    `IduCarDriveLogRecorder`.
  - IduCarIntentRouter and its test file removed; `VehicleResearchPolicy` and
    the command wire-name docs updated. No version bump, no push/merge, the
    running server was not restarted.
  - Checks: server 1,261 tests (1,260 pass, 1 skipped, 0 failures, 0 errors);
    Android 3,071 tests (345 suites, 0 failures, 0 errors, 0 skipped);
    `:app:assembleRelease` green.
- 2026-12-05: R10f (877dd39, df7118b, a7798a4), R10g (e9f6564, efa96a5,
  5c06faf) and R10h (6054c39, 39e2e31, 18b70af, d8b47bd) merged as 843c0b3;
  release 2.41/142 (4be89bd).
  - R10g evidence: the 2.40 drive log showed "resumen del estado de mi auto"
    routed to the alerts summary (`decision=COMMAND via=fallback`) because the
    deterministic parser mapped any "resumen" to alerts, and the PC router hit
    its 4 s budget in 5 of 9 prompts.
  - Checks: 3,071 app tests (0 failures, 0 errors), assembleRelease green;
    idupi-server 1,261 tests (1,260 pass, 1 skipped, 0 fail). Gradle and
    Kotlin daemons stopped after the build. APK pushed to
    /sdcard/Download/IDUPI-2.41.apk. Pending: owner restarts idupi-server
    with start-server.ps1 (liveness fields and partial streaming need the new
    server), KingInstaller install, car/DHU verification.
