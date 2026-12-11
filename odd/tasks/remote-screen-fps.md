# remote-screen-fps

Objective: raise the remote desktop stream past ~12 fps and remove the stutter. Branch: `perf/remote-screen-fps` (from `main`). Delivery: `ask-on-risk`. Runners: `gradlew :app:testPersonalDebugUnitTest --tests ...` (Android), `node --test idupi-server/test/screen-*.test.mjs` (server), `go test ./...` in `idupi-server/screen-helper` (helper).

## Specs

- S1. The phone must not wait for the ack HTTP round trip before reading the next frame: the ack is sent without blocking frame processing (bounded in flight; failures still retried; a frame that fails to decode is still acked).
- S2. JPEG decode and tile compositing must not run on the main thread.
- S3. Server capture is scheduled on a fixed deadline from the previous capture START (no extra post-capture floor), so the period is `max(helperMs, preset interval)`.
- S4. The auto quality ladder must also see network congestion (the ack's age: sent to ack received), not only renderMs; `auto` must start at `alta`; the unacked window must be wider than 4. (Assumption changed from the first draft: helperMs is NOT a ladder input, because stepping down does not fix a slow helper; that is T4/T5.)
- S5. The Go helper must stop doing avoidable per-frame work, MEASURED first (see Log): double BGRA to RGBA allocation/copy, full-frame cache copy, byte-by-byte tile diff, single-threaded tile encode. (enumerateMonitors was claimed by a worker but measures 9 microseconds: dropped.)
- S6. Capture uses DXGI Desktop Duplication instead of GDI StretchBlt (target helperMs 15-25 ms). Assumption: GDI stays as fallback.
- S7. Telemetry that proves the fix: ack round trip and helperMs visible in the existing stats line.

## Tasks

- [x] T1 (S1, S2) Android: async ack + decode off Main. Route: inline. Commit: afa0bdc (RED: 2 new tests failed; GREEN: full suite 3422 passed)
- [x] T2 (S3) Server: fixed-deadline capture scheduling (setImmediate past the deadline; 15 ms floor only after a skipped/failed tick). Route: inline. Commit: 7349a1f
- [x] T3 (S4) Server: ladder fed with ack age, auto starts at alta, window 8, avgAckMs in stats. Route: inline. Commit: 7349a1f
- [x] T4 (S5) Helper: in-place convert, bytes.Equal diff, parallel tile encode, no cache copy. Route: inline. Commit: 3a484de
- [x] T5 (S6) Helper: DXGI Desktop Duplication at native size, any failure falls back to GDI (5 s backoff); downscaled captures keep GDI HALFTONE; IDUPI_CAPTURE=gdi disables it. Route: inline. Commit: efd879f
- [x] T6 (S7) Telemetry: phone status line shows the measured ack round trip next to srv/decode ms; server stats() reports avgAckMs. Route: inline. Commit: 4b4bd4c

## Log

- L1 (2026-12-11, user): "puedes revisar el modeo de escritotio remoto enviar a investigar con idu-pi el por que y como podemos mejorar la velocidad de trasmicion, ejemplo cuando lo uso aun que tenga mucho ancho de vanda se ve muy lageado o con trbanoes no llego a superar los 12 fps"
- L2 (2026-12-11, user): "percto me pare super , los demas igual debemos trabajarlos para que la apps funcione bien"
- Evidence: two idu-pi explore-2 reports (runs IDU-20261211100338-explore-2-icj1 client, IDU-20261211100338-explore-2-xoe4 server) agree: serial capture with a 15 ms floor (`screen-stream.mjs:120-125`), ack awaited inside the frame loop (`RemoteScreenViewModel.kt:180-185`, `305-325`), decode on Main, ladder blind to helperMs. Worker claims; confirm with T6 telemetry.
- Decision: the full-bitmap copy in `drawTilesOn` is deferred; it is ~1-2 ms of memcpy and double-buffering risks tearing. Revisit only if T6 shows decode/composite still dominating.
- Evidence T2/T3: RED = new tests failed (floor gap 15 ms, ladder/ack-age missing); GREEN = `node --test test/` 1671 tests, 0 failed. Windows timers tick at ~15.6 ms, so `setTimeout(0)` is not immediate: setImmediate is used when the deadline already passed. Known residual: a positive wait below ~15 ms is quantised by that tick (a 30 fps preset can land at 31-47 ms); revisit after T4/T5 lower helperMs.
- Evidence T4 (this PC, Ryzen 5 5600X, 1080p, go test -bench): enumerateMonitors 9 us; GDI capture 21-28 ms at ANY scale (the floor, hence T5); full-frame JPEG 27 ms; static-frame diff 4.05 ms -> 0.40 ms; tile encode 30 ms serial -> 6.4 ms with 6 workers; ~50% dirty frame total 3.9 ms. YCbCr input to the encoder barely helped (26 vs 28 ms): dropped. RED = compile errors on the new functions; GREEN = `go test ./...` ok.
- Deploy note: idupi-screen.exe is gitignored and built locally; the running server holds it, so deploying T4 needs a rebuild plus a server restart (check /api/v1/pty first, PTY agents die with the server).
- Evidence T5: real-desktop test (TestDXGIAndGDISeeTheSameDesktop) skips where DXGI is unavailable; here DXGI and GDI frames are pixel-identical (0 of 2,073,600 differing). Timing per native 1080p capture: DISPLAY1 dxgi 4.5 ms vs gdi 23.0 ms, DISPLAY2 dxgi 5.2 ms vs gdi 20.8 ms. Through the real ScreenHelper protocol a static native-size frame costs ~6 ms (was ~30). Scaled captures (media/baja) still use GDI at ~28 ms: the ladder now starts at alta so the common path is native. Debug findings kept for the next person: DuplicateOutput answers E_INVALIDARG with an explicit adapter on this PC (RTX 3060 listed twice) but works with the default hardware device, so both are tried; the FIRST frame of a duplication is pointer-only (LastPresentTime == 0) and copying it gives a black picture. copyPitched was written together with its tests (no separate RED observed).
- Deployment fact: `ensureHelperBuilt` (lib/screen-helper.mjs) rebuilds idupi-screen.exe by itself when any .go file is newer than the exe, and recycles the helper, so helper changes go live on the next stream without a server restart. The .mjs changes (T2/T3) need a server restart; check /api/v1/pty first (PTY agents die with the server) and use start-server.ps1.
- Verification (independent, idu-pi audit-3 = commandcode xiaomi/mimo-v2.6-pro; first run died with MALFORMED_TOOL_CALL_TEXT after 12 min, the resumed session delivered the report from source). Verdicts: S1-S7 met by code reading; its own re-runs were lost, so the parent re-ran every suite after the fixes: Android 3422 tests / 0 failed, `node --test test/` 1671 / 0 failed (1 skipped), `go test ./...` ok (DXGI real-desktop tests included, not skipped).
  - Confirmed defect fixed: `screen-stream.mjs` initialised `currentQuality` from `QUALITY_LADDER[1]` (media) while auto starts at alta; masked by `applyPreset()`, now `ladder.preset().jpegQuality` (single source of truth).
  - Suspicion refuted: concurrent read-modify-write of `_uiState` in the ViewModel. All those coroutines run on Main (single thread) and there is no suspension point between the read and the write.
  - Suspicion accepted in part: with 6 acks max in flight a 30 fps stream over ~200 ms RTT could skip acks; cap raised to 16 (the server window already bounds frames at 8).
  - Parent's own finding: DXGI kept ONE live state, so a stream on one monitor and an agent screenshot of another would rebuild the device every call, and output matching on origin alone could pair a sub-rectangle with the wrong output. Now one duplication per rectangle (origin AND size match), each with its own backoff; two new real-desktop tests.
  - Native review (RDD) is OFF for this clone (user-owned switch), so no native review was started.
- Deployment (2026-12-11, owner said "si hazlo porfavor"): the branch was first cut from `main` (versionCode 148) but the phone already runs 2.50 (151) built from `feat/play-edition`, so a main-based APK would have been a downgrade. Rebased the 7 commits onto `feat/play-edition` (local branch, never pushed). `testPersonalDebugUnitTest` 3463 tests / 0 failed. Version bumped to 152 / 2.51 (same signing cert SHA-256 d8ba0fc9...f00 as the 2.50 delivery). `assemblePersonalRelease` -> `idupi-push` as `IDUPI-2.51.apk` (delivery dlv-d32cd0a7ae65). Server restarted twice with `start-server.ps1 -Restart` after checking `/api/v1/pty` (HTTP 200, `{"terminals":[]}` both times); the second restart loaded the rebased tree.
- Open: nobody has measured fps on the phone yet. First thing to read there is the status line (`N fps - KB - srv ms - decode ms - ack ms`). Scaled presets (media/baja) still capture through GDI (~28 ms); if the ladder keeps dropping to media on this link, that is the next target.
