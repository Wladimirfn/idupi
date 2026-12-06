# idupi-desk — the floating IDUPI Desk bubble

Native Windows shell for IDUPI Desk (task G4b). A frameless, always-on-top,
round bubble with the IDUPI water drop sits on the desktop; clicking it (or
`Ctrl+Alt+Space`, or the tray icon) opens a WebView2 panel with the server's
`/desk` page. The shell owns no product logic: the server (G4a) does the work,
the bubble only hosts the page, uploads dropped files and counts notifications.

The bubble is the phone bubble's desktop twin: half its former size, the IDUPI
mark embedded inside the glass, snap-to-edge on release, an idle dock that
leaves half the circle peeking, a panel that opens beside the bubble and
follows it, and a liquid cell-division transition that splits the bubble's
water into the panel and merges it back.

## Build and launch

```powershell
cd idupi-server/desk-shell
go build -ldflags "-H=windowsgui" -o idupi-desk.exe .
.\idupi-desk.exe
```

Or opt in from the server launcher (it never registers Windows autostart):

```powershell
cd idupi-server
.\scripts\start-server.ps1 -Desk          # start server + shell
.\scripts\start-server.ps1 -Desk -Restart
```

The executable is **not** committed, following `screen-helper`'s precedent
(`.gitignore` lists the built `.exe`).

Requirements:

- Windows 10/11 x64.
- Go 1.25 to build. **No CGO**, no C toolchain, no Wails.
- The Microsoft Edge **WebView2 Evergreen Runtime** (preinstalled on Windows 11
  and most Windows 10 machines; otherwise install it from
  <https://developer.microsoft.com/microsoft-edge/webview2/>).

## Why `github.com/jchv/go-webview2`

| | jchv/go-webview2 | webview/webview_go |
|---|---|---|
| Windows build | pure Go, `CGO_ENABLED=0` works | requires CGO + a C++ toolchain |
| WebView2Loader.dll | embedded through `go-winloader`, loaded from memory | must ship the DLL or use CGO linking |
| API | small `WebView` interface + `Dispatch` for cross-thread work | similar |
| Native window control | we own the Win32 window entirely (`Window()` returns the HWND) | also possible |

`go-webview2` wins on the "builds without CGO" requirement, and because this
shell needs full control of a *second* native window anyway (the bubble is
drawn by us), a thin wrapper is the right level.

### How WebView2 runtime presence is checked

`webviewloader.GetInstalledVersion()` calls
`GetAvailableCoreWebView2BrowserVersionString` through the embedded loader and
returns an empty string when the runtime is absent (it is a documented,
no-fatal check). `panel.run` calls it before creating the WebView2 window:

- empty version → the panel is not created; clicking the bubble shows a
  message box with the Microsoft download link;
- loader failure → the same friendly message with a redacted reason.

The bubble itself is pure Go/Win32 and keeps working even without WebView2.

## Configuration

Flags win over environment, environment over discovery.

| Flag | Environment | Default | Meaning |
| --- | --- | --- | --- |
| `-port` | `IDUPI_PORT` | `8788` | server port (builds `http://127.0.0.1:<port>`) |
| `-url` | `IDUPI_DESK_URL` | derived | base URL; a path ending in `/desk` is used as the page |
| `-token` | `IDUPI_TOKEN` | — | explicit bearer token |
| `-token-file` | `IDUPI_TOKEN_FILE` | discovered | file holding the token |
| `-hotkey` | `IDUPI_DESK_HOTKEY` | `ctrl+alt+space` | global toggle hotkey |
| `-stop-hotkey` | `IDUPI_DESK_STOP_HOTKEY` | `ctrl+alt+esc` | global panic stop for computer control |
| `-backdrop` | `IDUPI_DESK_BACKDROP` | `mica` | panel material on Windows 11 22H2+: `mica` or `acrylic` |

Token discovery order: `-token` → `IDUPI_TOKEN` → `-token-file` →
`IDUPI_TOKEN_FILE` → `.idupi-token` found by walking up from the executable
directory (two levels up from `idupi-server/desk-shell` is the repository root,
where `server-auth.mjs` writes it), then from the working directory. The file is
re-read on every use, so a server restart that rotates the token does not leave
the shell stuck.

The token is never logged, never put in a command line, and never kept in the
window title. It reaches the page in the URL fragment
(`/desk#token=…`, the same convention as the existing `/terminal` page) and is
also exposed as `window.__IDUPI_DESK_TOKEN__` by an init script that adds the
`Authorization: Bearer …` header to same-origin `fetch()` calls. That safety net
covers a desk page that calls the API without attaching the header itself; a
page that reads the fragment keeps working unchanged.

## Server contracts assumed

- `GET /desk` — the web UI (served authenticated like `/terminal`; the fragment
  carries the token).
- `POST /api/v1/desk/attachments` — one multipart request per dropped file,
  part name `file`, filename = the base name; any 2xx counts as uploaded.
- `GET /api/v1/desk/stream` — SSE, `Authorization: Bearer <token>`. An event is
  counted as a notification when its event name, or the payload's
  `type`/`kind`/`event`, contains `notification` (or the name is
  `inbox`/`inbox_item`). A numeric `unread`/`unreadCount` field, when present,
  sets the badge count instead of incrementing it. The liquid also reads
  `turn`/`turn_finished` (`turn.status`), `approval` (`id`) and
  `approval_resolved` (`id`), and `trust` (`trust.enabled`). The `computer`
  event (`{active, turnId}`) and the `snapshot` event's `computer.active`
  drive the sky-blue controlling ring, the tray tooltip and the panel
  auto-retract below. When a computer session starts the server waits a
  bounded 600 ms before the first screenshot so the capture never contains the
  panel the shell is still merging into the bubble.
- `GET /api/v1/desk/approvals` — `{approvals:[{id,…}]}`; read once per stream
  (re)connect so a shell restart starts with the real pending set.
- `GET /api/v1/desk/trust` — `{trust:{enabled,…}}`; read on the same occasion.
- `GET /api/v1/pty` — `{terminals:[…]}`; read with the bearer token each time
  the panel opens. The desk stream's `snapshot.terminals` and `terminals`
  payloads replace that aggregate afterwards. Only state kinds and counts are
  logged; terminal titles, commands and output are never logged.

## Behaviour

- **Bubble** — a 60 logical px sprite (DPI-scaled; half the original 120) in a
  layered popup (`UpdateLayeredWindow`), per-pixel alpha, soft shadow, and a
  living glass orb: a translucent indigo-glass vessel holding water with a back
  wave, a gradient front body, a bottom caustic, three rising micro-bubbles, a
  luminous meniscus, a dome specular and a rim gradient. The IDUPI mark
  (`assets/idupi_mark.png`, the phone's `R.drawable.idupi_mark`, embedded with
  `go:embed`, decoded once and box-filtered to the sprite) is composited over
  the liquid at the phone's 0.85 mark alpha. The rim width, waves,
  micro-bubbles, badge and hover rim are retuned for 60 px. It is a Go port of
  the phone's `BubbleLiquidFill` / `BubbleLiquidPhysics`, so the desk orb and
  the phone bubble share the same liquid. Always on top, no taskbar entry,
  never steals focus. While the desk agent controls the PC (server SSE event
  `computer` with `{active}`) the ring turns sky blue `#38BDF8` and the tray
  tooltip says “controlando la PC”.
  - left click → toggle the panel; drag → move (with liquid inertia); release
    snaps to the nearest vertical edge of the monitor's work area and saves the
    resting position;
  - right click → the tray menu;
  - **edge dock** — after 2.5 s with no hover, no drag and the panel closed, the
    circle slides in 250 ms until only half of it stays visible
    (`peekFraction` 0.5): left edge → negative x, right edge → past the work
    area. Hovering or clicking it slides it back fully visible on the same
    edge. A pending approval never blocks the dock; while docked on the right
    the badge, status dot and trust bolt mirror to the visible left half. The
    work area is the one of the monitor under the bubble, so a secondary
    monitor at `X=-1920` docks at its own edge;
  - files dropped on it → a splash, then uploaded to the attachments endpoint,
    with an amber ring while uploading, green/red flash after, and a balloon
    with counts only;
  - red badge with the unread count (`1..99`); the status dot turns amber when
    the server is unreachable and red when the token is rejected.

  | State | Look |
  | --- | --- |
  | ready | calm fill (0.47), 4.2 s breathing, indigo `#6366F1` ring |
  | working (a desk turn runs) | fuller fill (0.59), faster waves, `#818CF8` ring |
  | needs you (pending approval) | amber `#F59E0B` ring, badge, arrival splash |
  | controlling the PC (agent drives the mouse) | sky blue `#38BDF8` ring and wider rim, working-like waves (outranks needs-you, only unavailable outranks it) |
  | unavailable (offline/unauthorized) | drained (0.18), dim ring, no dome glow, no breathing |
  | trust mode on | small amber bolt so the owner sees approvals are off |

  Opening the panel drains the water (`drain`), closing it absorbs it back with
  a soft ripple; an incoming approval, a file drop and a drag each splash or
  slosh the surface.

- **Animation budget** — one goroutine steps the physics with the real elapsed
  time and rasterises away from the window thread, posting one redraw at a time
  (atomic pending flag) and double-buffering the frame. It runs at ~30 fps while
  the water moves, drops to ~10 fps when idle and calm, and stops rendering
  while the window is hidden. `go test -bench BenchmarkRenderFrame` reports the
  per-frame cost; on a Ryzen 5 5600X it is ~68 µs at the 75 px (125% DPI)
  bubble, which is ~0.2 % of a core at 30 fps and ~0.07 % at the idle cadence.
  The cell-division runner is separate: it rasterises only the shape bounding
  box on its own goroutine, downscales panel-sized frames to half resolution
  and bilinearly upscales them, and the window thread only copies the newest
  frame into a cached DIB and calls `UpdateLayeredWindow`.
  `go test -bench BenchmarkRenderCellTexture` reports ~6.3 ms per 125 % frame
  (615×940, half-res render) and ~3.3 ms at 100 % (492×752, full-res) on the
  same CPU; with a 16 ms cadence that is above 50 fps with headroom.
- **Panel** — a frameless WebView2 window drawn like a glass panel:
  `WS_POPUP | WS_THICKFRAME` (plus any visibility bit already set) drops the
  caption, system menu and dialog frame while keeping resize, and the style is
  re-applied with `SetWindowPos(SWP_FRAMECHANGED)`. The window text is cleared
  and `SetWindowThemeAttribute(WTA_NONCLIENT)` asks uxtheme not to paint a
  caption, icon or system menu, so DWM never overlaps the page's own header.
  `DWMWA_WINDOW_CORNER_PREFERENCE` rounds the corners and, on Windows 11 22H2+,
  `DWMWA_SYSTEMBACKDROP_TYPE` plus an extended frame show the desktop through
  the page's transparent body. The default material is Mica
  (`DWMSBT_MAINWINDOW`), which follows dark mode reliably; `-backdrop acrylic`
  selects `DWMSBT_TRANSIENTWINDOW` instead. `DWMWA_USE_IMMERSIVE_DARK_MODE` is
  set as soon as the window exists and again before the backdrop, so the
  material and any residual frame are composed dark; `DWMWA_CAPTION_COLOR` is
  `DWMWA_COLOR_NONE` and `DWMWA_BORDER_COLOR` is a subtle dark indigo. Windows
  11 21H2 gets rounded corners and a transparent frame without a system
  backdrop; Windows 10 keeps an opaque dark background and degrades to a plain
  dark frameless window. Every DWM/uxtheme call is best-effort and only its
  outcome kind is logged. The WebView background is made transparent through the
  documented `WEBVIEW2_DEFAULT_BACKGROUND_COLOR=00000000` variable (the bundled
  `go-webview2` binding does not expose
  `ICoreWebView2Controller2.put_DefaultBackgroundColor` or Settings9). Tool
  window (no taskbar/Alt-Tab). It opens at the compact 420×640 logical px,
  matches the gentle-dot reference, and can be resized down to 360×520. Only its
  normal size is remembered (width capped at 2× the default, height at the work
  area); the position is always anchored to the bubble. A state file from v1 is
  migrated on load: the bubble is kept and the panel geometry, inflated by the
  removed drawer dock, falls back to the compact default. The close path still
  hides it (WebView2 stays warm) instead of destroying it.
  - **Opens beside the bubble** — unlike the phone (where the bubble becomes
    the window), the desktop circle stays visible, so the panel never covers it.
    Horizontally it opens on the side away from the nearest edge: a right-half
    bubble puts the panel's right edge at `bubble.left - gap`, a left-half
    bubble its left edge at `bubble.right + gap`, with an 8 dp gap scaled by the
    monitor DPI. Vertically it interpolates from top-aligned to bottom-aligned
    (the phone's rule) and clamps into the work area with a 12 dp margin. When
    the panel does not fit beside the circle it stacks below/above it, still
    leaving the gap. It is placed every time the panel is shown and re-anchored
    while the bubble is dragged; the persisted panel position never overrides
    this (opening the panel also undocks a docked circle first).
  - **Auto-retract while the agent uses the screen** — when the server's
    `computer` event turns active and the panel is open, the panel merges back
    into the bubble with the same cell-close animation, leaving the desktop
    free for the agent. When the session ends (`active:false`, a finished turn,
    an error or an abort) a panel the shell hid by itself reopens with the
    cell-open animation. A short inactive→active flap within 1.5 s cancels the
    reopen instead of bouncing the panel. Turns that never use the screen never
    touch it. If the owner opens the panel by hand during a session, the shell
    stops fighting them: the panel stays, no reopen is booked and it is not
    hidden again until the next session starts. A manual toggle made within the
    1.5 s flap window also survives the session start that follows it, because a
    `computer` frame already in flight must not collapse the open (or reopen the
    close) the owner just performed. Only a hide that really sent a visible
    panel away books the session-end reopen; a hide that found it already
    closing or hidden is not replayed as an automatic open later. A hide or
    reopen that lands during a cell-division transition retries briefly instead
    of being dropped. Every toggle (bubble click, tray, hotkey) writes one line
    with its source and outcome, e.g. `panel: alternar origen=clic
    resultado=mostrar`; a double-click on the bubble or the tray is delivered as
    one toggle, not two.
  - **Cell-division transition** — the panel is split out of the bubble's water
    instead of appearing instantly. On open the water bulges toward the
    anchored rect; a metaball neck (the smooth union of the bubble's water disc
    and a growing rounded-rect SDF) forms and thins, pinches off with a small
    elastic wobble, and the detached droplet flies to the panel centre, blooms
    into the panel's exact rounded rect (8 dp corners) and fades while the
    panel window appears underneath it. The bubble drains at the pinch
    (`drainForOpen`) and wobbles from the recoil. Close reverses it: the panel
    hides instantly behind a blob in its exact rect, the blob shrinks and
    rounds back, a neck reconnects and the water merges while the bubble level
    rises with a ripple (`absorb`). The water uses the shared theme accent
    (indigo `#6366F1` by default; the preset accents or `custom.accentArgb`
    otherwise) and keeps the fixed amber/sky/muted state inks for the ring and
    the needs-you/controlling/unavailable signals, with a bright glass rim and
    a soft inner gradient. It runs for
    ~380 ms open and ~320 ms close at 16 ms per frame in a transient topmost,
    layered, click-through window
    (`WS_EX_TRANSPARENT | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW`) sized to the
    union of both rects plus a margin, uploaded with `UpdateLayeredWindow`
    (non-NULL `pptSrc`) as premultiplied BGRA. The overlay never takes focus or
    input; the panel is placed on the frozen rect its blob landed on and
    accepts input the moment it is revealed. Windows' "show animations in
    windows" preference off — or any overlay failure — skips the animation and
    keeps the instant show/hide.
  - **Custom title bar** — the page's close/minimise buttons post
    `{"type":"hide"}` and its `-webkit-app-region: drag` header posts
    `{"type":"drag"}`; the injected init script forwards them to Go. `hide`
    runs the same path as the close button, `drag` does
    `ReleaseCapture` + `WM_NCLBUTTONDOWN/HTCAPTION`. The same channel accepts
    `{"type":"maximize"}` and `{"type":"drawer","open":bool}` for the native
    terminal dock. Because the binding cannot enable WebView2's native
    non-client-region support, the init script also turns an actual mousedown
    over a `-webkit-app-region: drag` element into the same drag message.
    Unknown or malformed messages are ignored and never logged.
  - **Terminal bookmark and drawer** — a 22×64 logical px layered,
    non-activating tool window sticks out of the panel edge away from the
    bubble (left edge normally, mirrored on the bubble's right). Its centre is
    near the upper third below the header/tabs, and its rounded outer glass
    uses the shared theme accent. The aggregate light is red `#EF4444` for a
    crash, softly pulsing amber `#F59E0B` for work, green `#22C55E` for a clean
    finish and grey `#9CA3AF` for idle/no terminals. It is an **owned window of
    the panel** (`GWLP_HWNDPARENT`), not a topmost one, so it moves in z-order
    with the panel and hides with it instead of floating over other
    applications. The tab follows every panel move, resize, re-anchor and DPI
    change and stays hidden throughout cell division until the runner seals.
    Clicking it
    grows the panel 260 logical px outwards while preserving the inner edge
    and clamping to the monitor work area, then posts
    `{"type":"drawer","open":true}` to the page; another click or the page's
    close message restores the saved width and posts `open:false`. The web
    maximize message toggles between the monitor work area and the previous
    rect. When an outer tab would leave that work area, it is drawn inside the
    same panel edge instead.
- **Hotkeys** — `RegisterHotKey` with `MOD_NOREPEAT` on a hidden message
  window: `Ctrl+Alt+Space` toggles the panel, `Ctrl+Alt+Esc` is the panic stop
  (`POST /api/v1/desk/computer/stop`, no turn header, so it works even if the
  server lost the turn). If a combination is taken the shell logs it and keeps
  the other one working.
- **Tray** — Abrir / Ocultar / Detener el control del PC / Salir, with a
  tooltip showing the control state, unread count and server state.
- **Offline state** — a TCP probe of the server port plus the SSE connection
  drive the state. When the server is down (or the token is rejected) the panel
  shows a self-contained local page: “IDUPI no está corriendo”, how to start it,
  and a Reintentar button. When the port comes back the panel returns to
  `/desk` on its own.
- **Single instance** — named mutex `Local\idupi-desk-shell-single` plus an
  activation event: launching the exe again asks the running instance to open
  the panel and exits.
- **DPI** — per-monitor v2 awareness; the bubble sprite is rendered at the
  monitor's scale.

## Privacy

The log (`%AppData%\IDUPI\desk-shell.log`, rotated at 1 MB) contains only kinds,
counts and timings: ports, hotkey, server state, attachment counts, redacted
URLs (fragment and userinfo stripped). It never contains the token, prompts,
replies, file names, or notification content. Balloons report counts only.

## Files

| File | Role |
| --- | --- |
| `main.go` | wiring, single instance, message loop, console hiding |
| `config.go` | flags/env/token resolution, panel backdrop switch, navigation URL, URL redaction |
| `app.go` | shared state, badge/status/liquid state, probe and SSE watchers, uploads |
| `bubble_windows.go` | layered bubble window, drag/click, drop target |
| `dock.go` | pure snap / dock / undock / idle / anchored-panel model ported from `BubbleOverlayModel.kt` |
| `dock_windows.go` | idle timer, 250 ms dock slide, badge-side flag, snap on release |
| `retract.go` | pure panel retract/reopen state machine (session events, owner override, 1.5 s flap debounce) and its timer/animation driver |
| `animation.go` | frame driver: physics step, off-thread raster, one redraw at a time |
| `celldivision.go` | pure split/merge timeline, metaball SDF, eased blob path, raster and glass material (no Win32) |
| `celldivision_windows.go` | transient click-through layered overlay, off-thread frame runner, ULW surface, reduced-motion gate |
| `liquid.go` | pure liquid physics ported from the phone (`step`, `splash`, `drain`, `absorb`) |
| `logo.go` | embedded IDUPI mark: decode once, box-filtered coverage mask |
| `signals.go` | turn/approval/trust signal parsing and the two read endpoints |
| `theme.go` | shared app-settings theme: preset/custom accent parsing, desk-stream `settings`/`snapshot` classification, GET client |
| `terminal.go` | PTY list client, stream parsing, state fallback, aggregate precedence and privacy-safe counts |
| `terminal_geometry.go` | pure tab placement, outer-edge drawer resize/clamping and maximize/restore model |
| `terminal_render.go` | pure-Go themed bookmark glass, outer-corner raster, state light and soft working pulse |
| `terminal_tab_windows.go` | layered non-activating bookmark window, panel/cell synchronization, timer and ULW upload |
| `sprite.go` | pure-Go glass orb raster (static layer cache + per-frame water) |
| `assets/idupi_mark.png` | the phone's mark, embedded into the exe with `go:embed` |
| `tray_windows.go` | tray icon, menu, global hotkey |
| `panel.go` | WebView2 panel, runtime check, offline page, init script |
| `panel_glass.go` | frameless style plan, uxtheme non-client suppression, DWM attribute plan, web-message parsing |
| `win32.go` | Win32 bindings and helpers |
| `sse.go` | SSE parser, tolerant notification classifier, stream client |
| `upload.go` | multipart attachment client |
| `probe.go` | TCP reachability probe |
| `state.go` | persisted window state (defaults, atomic save, clamp) |
| `hotkey.go` | hotkey spec parser |
| `computer_stop.go` | panic-stop request (hotkey, tray) |

## Tests

```powershell
go vet ./...
go test ./...
go test -bench . -run '^$' ./...
go build -ldflags "-H=windowsgui" -o idupi-desk.exe .
```

Tests cover the pure parts: liquid physics (phases, splash, spring settle, fill
glide, drain/absorb), the live sprite (alpha, ring per state including the
controlling ring, water level, badge, status dot, trust bolt, unpremultiply),
the 60 px renderer (alpha coverage, the embedded logo pixels, state rings, the
docked badge on the visible half), the dock model (snap, dock/undock with a 0.5
peek, the 2.5 s idle rule with hover/panel/drag, the decelerating and spring
slide, the no-overlap beside/stacked anchor on every corner, both monitors and
the undock-first case), the shared theme mapping (preset/custom accents, the
`settings` and `snapshot` stream frames, the indigo fallback), the
logo mask (decoded once, aspect kept, cached per size), the animation cadence,
the signal classifier and its HTTP client, hotkey parsing, state persistence
(including legacy/partial JSON), rectangle clamping, SSE parsing plus
notification and computer classification, the panic-stop HTTP request, the
attachment multipart upload, token/config precedence and reachability, plus the
glass panel decisions: the `hide`/`drag` message parser, the per-build DWM
attribute plan (dark mode first, corners, Mica/acrylic backdrop,
caption/border colors), the uxtheme non-client suppression flags, the WebView
background colors and the frameless window style (with and without visibility
bits). Terminal dock tests cover the PTY GET/token and stream shapes, state
fallback and crashed > working > finished > idle precedence, the soft pulse,
premultiplied outer-corner glass, left/right/DPI tab placement, inside-edge
maximized fallback, drawer grow/shrink with clamping on primary and
negative-origin monitors, and maximize/restore including drawer changes while
maximized. Panel auto-retract has its own pure coverage: hide only an open
panel, the owner's manual open cancelling the re-hide and the reopen, the 1.5 s
debounce swallowing a flap, the deferred reopen after a session or turn end,
and stale decisions being dropped. The bookmark's window plan is pinned too:
layered/tool/no-activate without `WS_EX_TOPMOST`, and placements that keep
`SWP_NOZORDER`. The cell division has its own coverage: the open/close
timelines, the
easing and damped wobble, the metaball neck (a real waist before the pinch, a
real gap after it), the expansion landing exactly on the panel rect, the union
bounds on negative-origin monitors, the texture budget, the state-colour
mapping, and the rasteriser (opaque accent water, rim, premultiplied output,
an empty final overlay frame). Set `IDUPI_SPRITE_PREVIEW=<dir>` when running
`go test` to dump three PNG frames per state at 60 and 90 px, the icon and a
dock sheet that shows the peeking circle at each edge; set
`IDUPI_CELL_PREVIEW=<dir>` to dump a 12-frame opening + 12-frame closing strip
(`cell-division-sheet.png`) with the panel rect outlined.
`idupi-server/desk-shell/.previews/` is the local, git-ignored folder used for
the visual review.

The benchmark `BenchmarkRenderFrame` is the CPU budget check: it rasterises one
150 px frame with the water in motion. At 30 fps, `ns/op / 33333333` is the
fraction of one core the animation uses. `BenchmarkRenderCellTexture` covers
the transition at 100 % and 125 % DPI, including the downscale-then-upscale
path; at 125 % it must stay under 8 ms per frame to keep 50 fps.

## Not done here

- No Windows autostart registration. `-Desk` only starts the shell now; wiring
  it to logon is a deliberate owner decision (see
  `scripts/install-autostart.ps1` for the server and extend it yourself if you
  want the shell there too).
- No voice input, notices panel or swipe rows; the desk orb mirrors the phone
  bubble's glass, liquid, embedded mark, edge dock and anchored panel (G4c).
