# IDUPI bubble & multi-display research

Date: 2026-12-17  
Scope: read-only inspection of PC desk-shell, Android phone bubble/overlay, remote-screen multi-monitor code, and Android SDK notes. No project files were modified except this research note.

## 1. Executive summary

- **PC runtime geometry is already partly multi-monitor aware.** Snapping, docking, panel anchoring and maximize operate on the work area of the monitor under the bubble/window, handle negative origins, and react to display changes.
- **The PC bubble still behaves as "fixed to the primary monitor" because startup restores its saved absolute rect into `primaryWorkArea()`.** `app.go:139-158` loads state, then clamps both `Bubble` and `Panel` to `primaryWorkArea()`. The state schema has no monitor identity or monitor-relative anchor, `config.go` has no monitor option, `tray_windows.go` has no move-to-monitor action, and the Win32 monitor helper returns only a work rect (no device name or monitor list). Dragging to another monitor works at runtime, but the next launch pulls the bubble back to the primary work area and shutdown persists that primary-clamped position.
- **The phone bubble is single-display by construction.** `PhoneBubbleOverlay` gets one `WindowManager` from the accessibility service, captures one `density` at construction, reads `service.resources.displayMetrics` for all screen sizes, and adds the root pill/panel, suggestion chip, notice card and liquid transition windows to that same default-display `WindowManager`. There is no `DisplayManager`, `displayId`, display-scoped context, or per-display metrics. Accessibility screen readers also assume `service.windows` / `rootInActiveWindow` on the default display.
- **Remote-screen already contains useful multi-monitor patterns to reuse**: OS monitor enumeration with primary/device names/work geometry, monitor-relative normalized coordinates, largest-overlap monitor selection for a window, per-monitor isolated capture state/backoff, topology-change re-enumeration and helper recycling, and explicit display IDs for Android virtual-display operations. It also shows the traps: monitor indices are enumeration-order snapshots, not stable identities; display IDs are ephemeral; virtual displays must not automatically receive a bubble.
- **Recommended shape**:
  1. **PC:** fix startup monitor resolution first (v3 state with monitor device name + side/normalized-Y anchor, monitor enumeration in desk-shell), then add explicit "Move to monitor" tray/hotkey actions and an optional "Follow active window" mode. Panel already follows the bubble; maximized panel can follow by using the target monitor work area.
  2. **Phone:** introduce a display-scoped window host (`displayId`, display `Context`, `WindowManager`, density, metrics) and make the single active overlay rebindable across displays first. Use the same side/normalized-Y move semantics as PC. Add optional follow-active-display only after the active-display source is display-aware. Mirroring the bubble on every display is a larger second phase requiring split session/state from per-display surfaces.

---

## 2. PC desk-shell: current behavior

### 2.1 Relevant files and roles

| File | Role |
| --- | --- |
| `idupi-server/desk-shell/main.go` | Enables DPI awareness, parses config, creates app, panel and bubble, runs message loop. |
| `idupi-server/desk-shell/app.go` | App state, startup state load, persistence, display-change reflow, panel geometry/anchoring. |
| `idupi-server/desk-shell/bubble_windows.go` | Layered topmost popup bubble; drag/click handling; display-change messages. |
| `idupi-server/desk-shell/dock_windows.go` | Dock runtime: monitor work area lookup, idle slide, undock, persist rect, snap on release. |
| `idupi-server/desk-shell/dock.go` | Pure snap/dock/anchored-panel geometry; explicitly supports negative-origin work areas. |
| `idupi-server/desk-shell/panel_geometry.go` | Pure maximize/restore and maximized-panel re-anchor geometry across monitors. |
| `idupi-server/desk-shell/panel.go` | WebView2 panel show/hide/reflow/place/anchor/maximize. |
| `idupi-server/desk-shell/state.go` | Persisted `deskState` (`Bubble`, `Panel` rects), state version 2, clamping. |
| `idupi-server/desk-shell/config.go` | Port/URL/token/hotkeys/backdrop/data dir; no monitor selection. |
| `idupi-server/desk-shell/win32.go` | Win32 bindings; `MonitorFromPoint` / `GetMonitorInfoW`; no monitor enumeration or device name. |
| `idupi-server/desk-shell/tray_windows.go` | Tray menu (Open/Hide/Stop/Quit) and global hotkeys; no move/follow monitor items. |

### 2.2 Startup placement and the root cause of "fixed to one monitor"

`main.go:56-80` creates `newApp(cfg, log)`, then creates the bubble from `loadOrInitState()` state (`createBubble` reads `a.stateSnapshot()` at `bubble_windows.go:44-56`).

`app.go:139-158` is the key path:

```go
func (a *app) loadOrInitState() deskState {
    a.dpi = systemDPI()
    a.bubbleSize.Store(scaleFor(a.dpi, bubbleLogicalSize))
    work := primaryWorkArea()
    panelW := scaleFor(a.dpi, panelLogicalW)
    panelH := scaleFor(a.dpi, panelLogicalH)

    s, migrated, err := loadNormalizedState(a.statePath, work, a.bubbleSize.Load(), panelW, panelH, scaleFor(a.dpi, panelMaxLogicalW))
    ...
    s.Bubble = clampRect(s.Bubble, work)
    s.Panel = clampRect(s.Panel, work)
    return s
}
```

Consequences:

1. `work` is always `primaryWorkArea()` (`win32.go:441-443`, implemented as `workAreaFor(point32{0,0})`).
2. `loadNormalizedState` (`state.go:102-110`) loads the persisted physical-pixel `Bubble`/`Panel` rects and normalizes them (`state.go:60-78`). It does not know which monitor they belong to.
3. `clampRect(s.Bubble, work)` (`state.go:149-172`) clamps the saved rect into the primary monitor's work area. A bubble saved at `x=-1920` on a left secondary monitor is moved to `x>=0`; a bubble saved on a right monitor is clamped to the primary's right edge.
4. Shutdown calls `persistBubbleRect()` (`main.go:148-153`), which saves the now-primary-clamped rect back to `%AppData%\IDUPI\desk-shell.json`. The original secondary-monitor position is overwritten.
5. `deskState` has only `Version`, `Bubble`, `Panel` (`state.go:22-28`). There is no monitor name/ID, no normalized position, and no follow mode.
6. `Config` (`config.go:17-39`) has no monitor flag; `parseConfig` (`config.go:62-162`) has none either.
7. `tray_windows.go:193-239` builds only Open, Hide, Stop computer control, and Quit. There is no way to move the bubble to a specific monitor except dragging it.
8. `win32.go:350-355` `monitorInfo` has only `RcMonitor`, `RcWork`, `DwFlags`; it does not read `MONITORINFOEXW.SzDevice`, and the file has no `EnumDisplayMonitors` binding. `workAreaFor(pt)` (`win32.go:426-439`) returns only a `rect`, so callers cannot say "this is monitor 2" or restore by device identity.

### 2.3 What already works for multiple monitors at runtime

The panic-inducing conclusion would be "multi-monitor is unsupported." That is not true; most geometry is already parameterized by a monitor work rect.

- **Dragging across monitors**: `bubbleWndProc` handles `WM_MOUSEMOVE` with relative cursor delta and calls `SetWindowPos` without any monitor clamp (`bubble_windows.go:193-236`, specifically 221-235). A drag is not restricted to the starting monitor.
- **Snap on release**: `snapBubbleToEdge` (`dock_windows.go:282-314`) gets `work := a.bubbleMonitorWorkArea()` and calls `snappedBubbleRect(r, work)`. `bubbleMonitorWorkArea` (`dock_windows.go:73-85`) uses `MonitorFromPoint` on the bubble's center with `MONITOR_DEFAULTTONEAREST`, so a released bubble snaps on whichever monitor currently holds its center.
- **Docking**: `dockedBubbleX`, `undockedBubbleX`, `snapsLeft` (`dock.go:35-88`) are pure functions taking the full work rect; tests cover negative origins (`dock_test.go:118-136`). `beginDockSlide` recomputes the work area when docking and stores `a.dock.work` (`dock_windows.go:99-124`).
- **Panel follows the bubble**: `panelWorkArea` (`app.go:854-861`) and `panelAnchorRect` (`app.go:863-897`) use the monitor under the bubble's center. `anchorPanelIfVisible` is called during bubble drag (`bubble_windows.go:233-235`), on snap (`dock_windows.go:303-305`), during dock animation (`dock_windows.go:240`), and on undock (`dock_windows.go:169-171`). `placePanel` (`app.go:932-943`) moves the panel under `placeMu` to avoid interleaving with drag/slide placement.
- **Panel maximize on the bubble's monitor**: `toggleMaximize` (`panel.go:531-554`) uses `panelMonitorWorkArea(current)`. `panelDockGeometry.anchorRect` (`panel_geometry.go:30-36`) returns the new `work` rect when the panel is maximized, so when the bubble moves to another monitor and the panel re-anchors, a maximized panel fills the new monitor's work area. Tests cover negative origins and re-anchor (`panel_geometry_test.go:5-22`).
- **Display-change reflow**: `bubbleWndProc` handles `WM_DISPLAYCHANGE` and `WM_DPICHANGED` (`bubble_windows.go:269-271`) by calling `reflowAfterDisplayChange` (`app.go:211-237`): it resets dock state, recalculates bubble DPI/size, gets `workAreaFor` at the bubble center, clamps, repositions, rebuilds the animator and redraws, and calls `panel.reflow()`. If a monitor disappears, `MonitorFromPoint(..., MONITOR_DEFAULTTONEAREST)` picks the nearest remaining monitor (often the primary), which is a reasonable fallback.
- **Panel initial placement**: `panelInitialRect` (`app.go:899-930`) uses the bubble's monitor when the bubble is valid; it falls back to `primaryWorkArea()` only before/without a valid bubble. The panel is created hidden; `show()` calls `placePanel` every time (`panel.go:420-424`), so the persisted panel position never overrides the bubble anchor. The hidden panel may start on the primary monitor but is re-anchored before the user sees it.

### 2.4 Remaining runtime/gap details

- **No persistent monitor identity**: raw `rect` alone cannot distinguish "same absolute pixel happens to be on monitor 1 now" from "user placed it on monitor 2 before the layout changed." A v2 state file moved to a different monitor layout has no way to recover intent.
- **No explicit move/follow action**: dragging is the only cross-monitor move. There is no tray submenu, hotkey, or desk-page command. The tray menu is built at `tray_windows.go:193-239`; adding a submenu requires `CreatePopupMenu`/`MF_POPUP` or separate tracked command IDs.
- **Panel size persistence can be affected on startup**: because `s.Panel` is clamped to primary work (`app.go:157`), a panel saved while maximized on a larger secondary monitor can have its persisted size reduced on load. Panel position is not restored anyway, but size is (`panelInitialRect` uses size only), so this is secondary but worth fixing while changing state.
- **Cross-DPI drag**: `reflowAfterDisplayChange` resets dock state and reads `getDpiForWindow`, but `WM_DPICHANGED`'s suggested rect (`lParam`) is ignored (`bubble_windows.go:269-271`). During a drag across mixed-DPI monitors, the bubble can temporarily fight the drag start reference and dock state. Explicit move should compute target DPI/size directly and update `dragStartWindow` or cancel drag cleanly.
- **Cross-monitor dock state**: `dock.work` is cached on dock (`dock_windows.go:110-118`) and only refreshed when needed. If a bubble is moved programmatically while docked, `dock.work` must be reset/recomputed or the next undock/animation can use the old monitor's width. Existing drag starts by undocking (`bubble_windows.go:178-182`), so plain drag mostly avoids this.

---

## 3. Phone bubble/overlay: current behavior

### 3.1 Single default-display binding

`PhoneBubbleOverlay` is constructed once as a lazy singleton in `IdupiAccessibilityService` (`IdupiAccessibilityService.kt:72-80`).

At construction (`PhoneBubbleOverlay.kt:180-198`):

```kotlin
private val windowManager =
    service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
private val liquidMotion = BubbleLiquidMotion(service, windowManager)
...
private val density = service.resources.displayMetrics.density
```

All of these are default-display-bound:

- `windowManager` comes from the accessibility service context, which is the default display's window manager.
- `density` is a `val` captured once from `service.resources.displayMetrics`; it is used by `dp()` (`PhoneBubbleOverlay.kt:4795-4796`) for all sizes/padding/radius calculations.
- `screenSize()` (`PhoneBubbleOverlay.kt:4675-4678`) reads `service.resources.displayMetrics.widthPixels/heightPixels`.
- `BubbleWindowSpecs.forMode/forPage` (`BubbleOverlayModel.kt:99-136`) computes pixel sizes from that screen size and density.
- Root collapsed/expanded window: created with `TYPE_ACCESSIBILITY_OVERLAY`, `Gravity.TOP or Gravity.START`, x/y from `position`, and added via `windowManager.addView` (`PhoneBubbleOverlay.kt:1874-1923`, layout params at 1897-1911).
- Suggestion chip: separate `TYPE_ACCESSIBILITY_OVERLAY` window added on the same `windowManager` (`PhoneBubbleOverlay.kt:1032-1077`).
- Notices card: separate full-card `TYPE_ACCESSIBILITY_OVERLAY` window on the same `windowManager` (`PhoneBubbleOverlay.kt:1087-1130`).
- Liquid transition layer: `BubbleLiquidMotion` is given the same service context and `WindowManager`, creates a full-screen `TYPE_ACCESSIBILITY_OVERLAY` layer and adds it with `windows.addView` (`BubbleLiquidMotion.kt:34-37`, `172-193`).
- All `windowManager.updateViewLayout(...)` calls (drag, dock animation, focus flag, blur, chip/card updates) target that one window manager (`PhoneBubbleOverlay.kt` calls at lines 1070, 1123, 1153, 1775, 1784, 1916, 2016, 4039, 4393, 4501, 4523, 4757).
- There is no `LayoutParams.displayId`, no display-scoped `Context`, and no `DisplayManager` listener anywhere in the bubble stack.

### 3.2 Configuration-change handling is default-display only

`IdupiAccessibilityService.onConfigurationChanged` forwards to `bubbleOverlay.onConfigurationChanged()` (`IdupiAccessibilityService.kt:243-246`).

`PhoneBubbleOverlay.onConfigurationChanged` (`PhoneBubbleOverlay.kt:1802-1850`):

- cancels liquid motion and suggestion windows;
- undocks;
- calls `screenSize()` (again default display resources);
- creates a new `BubbleWindowSpec` from that screen size;
- re-clamps/snaps collapsed position or re-clamps panel position;
- rebuilds content and calls `applyWindow(spec)`.

It does **not** refresh `density` (it is still the constructor-time `val`), and it only sees the service/default-display configuration, not per-display configuration changes. If the activity/service moves to or is mirrored on a second display with different density or dimensions, all dp sizes and positions are wrong for that display.

### 3.3 Accessibility reads and filters also assume default display

- `ApprovalScreenReader.roots()` uses `service.windows` (`ApprovalScreenReader.kt:132-149`) and `activeWindowTitle()` uses `service.windows` (`187-195`). `service.windows` is the default display's windows.
- `IdupiAccessibilityService.refreshActiveWindowPackage()` uses `rootInActiveWindow` and `windows` (`IdupiAccessibilityService.kt:399-418`).
- `PhoneBubbleOverlay.targetInForeground()` uses `rootInActiveWindow` / `service.windows` (`PhoneBubbleOverlay.kt:892-901`).
- `ApprovalScreenReader.genericRecipient()` uses `service.resources.displayMetrics.heightPixels` (`ApprovalScreenReader.kt:175-185`) for its top-band heuristic.
- `PhoneWindowFilter` (`PhoneWindowFilter.kt:24-57`) filters IDUPI's own overlay by window type + package + active flag, but has no display ID dimension. On multiple displays, the own-overlay filter must identify the overlay on the relevant display; otherwise the wrong display's windows may be read or ignored.

### 3.4 Structure/refactor size observation

`PhoneBubbleOverlay.kt` is 5,302 lines, with 142 `service` references and 13 `windowManager` operations. Views are constructed throughout with `service` as the context (e.g. `BubbleRootLayout(service)`, `TextView(service)`, `LinearLayout(service)`, `ScrollView(service)`, `FrameLayout.LayoutParams(...)`, `ViewConfiguration.get(service)`). That coupling is the main reason multi-display support is not a simple `LayoutParams` change: a secondary display needs its own display context (for view resources/density), its own `WindowManager`, and its own metrics, while `service` remains the source for accessibility/system services.

---

## 4. Remote-screen multi-monitor code: reusable patterns

### 4.1 Patterns worth reusing

| Pattern | Where | Why it matters for bubbles |
| --- | --- | --- |
| Enumerate OS monitors with primary flag, device name, bounds, work area, scale factor | `idupi-server/screen-helper/win32.go:95-188` (`Monitor` struct lines 95-105; `EnumDisplayMonitors` callback lines 112-147) | PC bubble needs the same: `MONITORINFOEXW` gives `szDevice` and `MONITORINFOF_PRIMARY`; `GetDpiForMonitor(MDT_EFFECTIVE_DPI)` gives per-monitor DPI. The callback uses package-level scratch + mutex + retry because `EnumDisplayMonitors` callbacks are global and can temporarily report nothing. |
| Negative-origin monitor coordinates and virtual desktop union | `idupi-server/screen-helper/coords.go:14-88`; `desk-computer.mjs:408-423` (`virtualBounds`) | PC bubble geometry already handles negative origins; monitor resolution should operate on each monitor's work rect, not assume `(0,0)` or a single desktop rect. |
| Monitor-relative normalized coordinates | `idupi-server/lib/desk-computer.mjs:360-406` (`mapShotPoint`) and `screen-helper/coords.go:63-88` (`AbsolutePointer`) | Store bubble anchor as edge/side + normalized Y within the monitor work area. Moving between different resolutions/monitors preserves relative position without carrying absolute pixels. |
| "Which monitor owns this window?" via maximum overlap, primary fallback | `idupi-server/lib/desk-computer.mjs:425-468` (`rectOverlapArea`, `monitorForWindow`) | Better than a center point for a window straddling two monitors; directly reusable for PC follow-active-window and for choosing target monitor during a move. |
| Per-monitor independent state, not global state | `idupi-server/screen-helper/dxgi_windows.go:306-363` (map keyed by `monitorRect`, per-monitor error backoff) | A failure/move/scale change on one monitor must not reset or break another. For phones, analogous per-display surfaces should have isolated velocity/animation/dock state; for PC, per-monitor DPI/size assumptions must be refreshed on move. |
| Cache/capture identity includes monitor | `screen-helper/main.go:211-248` (cache key `idx:tw:th:quality`; `idx` is clamped enumeration index) | Shows a trap too: index is enumeration order, not stable. Bubble should key persistent monitor identity by device name, and treat indices as menu-order only. |
| Topology changes re-enumerate and recycle | `virtual-display.mjs:130-251`; `screen-routes.mjs:214-217`; `screen-helper/display_windows.go:63-119` | Virtual display enable first extends all physical monitors, compares monitor names before/after, applies resolution to the newly added device by name, re-enumerates; disable keeps physical monitors extended and explicitly does not call `display_internal` (which would turn off a second physical monitor). `screen-routes.mjs` recycles capture/input helpers after topology changes. Bubble shell should re-enumerate monitors on `WM_DISPLAYCHANGE`, resolve the old device name, and rebuild per-monitor geometry; phone should listen to `DisplayManager.DisplayListener`. |
| Separate session per monitor; switching restarts session with fresh state | `screen-routes.mjs:292-356`; `screen-stream.mjs:40-131`; `RemoteScreenViewModel.kt:135-190`; `ScreenViewport.kt:14-23` | Monitor selection is explicit; switching monitor stops the old stream and starts a new one sized for the new monitor's aspect/viewport. Analog for bubbles: moving to another display should rebuild display-scoped window resources and recompute size/metrics, not just change x/y. |
| Android explicit display IDs for per-display operations | `idupi-server/lib/hidden-display-reader.mjs:7-16`, `49-70`, `262-285` | `--new-display=...` creates a virtual display; its ID is parsed from scrcpy output and passed to `input -d <id>` and `uiautomator dump --display <id>`. Display IDs are ephemeral, and virtual displays exist independently of the main screen. Phone bubble must use per-display window contexts and must not auto-spawn on every virtual display. |

### 4.2 What is not directly reusable

- Remote-screen's monitor index (`monitor`/`monitorIndex`) is enumeration order and is clamped to the current list in `screen-helper/main.go:143-147` for list and `main.go:211-217` for capture. It is not a durable monitor identity. Do not persist bubble placement by index.
- The remote-screen virtual display feature is PC-only (`screen-routes.mjs:181-225`) and changes Windows display topology. Phone bubble should not call it; it is only a pattern for explicit topology handling and name-based tracking.
- Remote-screen's normalized input coordinates are always relative to **one remote PC monitor**. For the phone's own multi-display issue, the local Android display coordinate spaces are separate and each has its own `WindowManager`; do not reuse a single virtual-desktop coordinate model.

---

## 5. Proposed PC cross-monitor move/follow approach

### 5.1 Add a real monitor model to desk-shell

Add a new Windows-only file (or extend `win32.go`) modeled on `screen-helper/win32.go` but with Win32 details needed by the shell:

```go
type monitor struct {
    ID      int      // menu/enumeration order only (not persisted identity)
    Device  string   // MONITORINFOEXW.SzDevice, e.g. `\\.\DISPLAY2`
    Primary bool
    Bounds  rect     // physical pixels
    Work    rect     // work area (screen minus taskbar)
    DPI     uint32   // effective DPI via GetDpiForMonitor
}

func enumerateMonitors() []monitor
func monitorByDevice(device string) (monitor, bool)
func monitorForRect(r rect) (monitor, bool) // max overlap area; tie-break primary then first
func monitorForPoint(pt point32) (monitor, bool) // MonitorFromPoint + GetMonitorInfoW, or derived from enumerate
```

Implementation notes:

- Bind `EnumDisplayMonitors` and use `MONITORINFOEXW` (add `SzDevice [32]uint16`; set `CbSize` to the EX struct size). The existing `monitorInfo` in `win32.go:350-355` is too small for device names and must not be reused with `GetMonitorInfoW` as if it were `MONITORINFOEXW`.
- Use the same safe callback pattern as `screen-helper/win32.go:112-147`: package-level scratch slice, mutex, retry loop, and single-monitor fallback via `GetSystemMetrics`. `EnumDisplayMonitors` cannot safely call a Go closure that captures arbitrary state.
- Bind `GetDpiForMonitor` (shcore) for per-monitor effective DPI, or compute target size using `GetDpiForWindow` after moving; using monitor DPI before the move avoids transient wrong sizes on mixed-DPI setups.
- `workAreaFor(pt)` can remain for point lookups, but `primaryWorkArea()` must not be the implicit fallback for restoring state. `primaryWorkArea()` should mean "primary monitor work area", not "the only safe work area".

### 5.2 Persisted state v3: monitor identity + anchor

Extend `deskState` (`state.go:22-28`) and bump `currentStateVersion` from 2 to 3:

```go
type bubbleAnchor struct {
    Side   string  `json:"side"`    // "left" | "right"
    RatioY float64 `json:"ratioY"`  // 0..1 within target work area height
}

type deskState struct {
    Version int          `json:"version"`
    Monitor string       `json:"monitor,omitempty"` // `\\.\DISPLAYn`
    Bubble  rect         `json:"bubble"`            // absolute physical pixels, compatibility + exact restore
    Anchor  bubbleAnchor `json:"anchor,omitempty"`
    Panel   rect         `json:"panel"`             // size; position is always re-anchored
}
```

Rules:

- `Monitor` is the stable key across restarts; `Bubble` is kept so existing code and debugging keep working. `Anchor` is the layout-independent intent.
- On save (`persistBubbleRect` / new `persistBubblePlacement`): write target monitor device, bubble rect (using `undockedBubbleX` if docked, as today), and anchor derived from the resting rect:
  - side = `snapsLeft(resting.X, size, work) ? "left" : "right"`
  - ratioY = `clamp01((resting.Y - work.Y) / max(1, work.H - size))`
- On load:
  1. Enumerate monitors.
  2. Resolve saved monitor:
     - if `saved.Monitor` matches a currently present `Device`, use it;
     - else find the monitor with the largest overlap with `saved.Bubble` (or containing its center);
     - else use primary, then first.
  3. If `saved.Anchor` is present, reconstruct the bubble rect on the resolved monitor from side + ratioY and current bubble size (scale by target DPI), then clamp to that work rect. Otherwise (v2 migration), clamp `saved.Bubble` to the **resolved** monitor's work rect, not the primary.
  4. `Panel` should be normalized/clamped using the resolved monitor's work rect (for size), but its position remains derived from the bubble when shown.
  5. If a migration/resolution changed state, persist it.
- Existing `state.go` tests should be extended: v2 state on a secondary monitor must stay on that monitor; missing monitor falls back by overlap/point; negative-origin monitor restore; different resolution/DPI preserves side and relative Y; primary default only when no usable saved location.
- Keep `normalizeState` pure by passing the resolved `work` rect and keeping monitor resolution in `app.go`/`monitors_windows.go`; this preserves testability.

Critical bug fix: remove the unconditional `work := primaryWorkArea()` clamp in `loadOrInitState`. `primaryWorkArea()` should only seed a brand-new state or resolve a missing monitor fallback.

### 5.3 Explicit move: tray menu, hotkey, and drag

#### Drag (already mostly works)

- Keep relative-cursor drag (`bubble_windows.go:193-236`), but on release:
  - resolve monitor using `monitorForPoint`/`monitorForRect` (largest overlap is fine; tiny bubble center is usually equivalent);
  - snap/dock using that monitor's work rect;
  - persist monitor device + anchor.
- During `WM_MOUSEMOVE`, panel already follows (`anchorPanelIfVisible`). If moving panel across a mixed-DPI boundary, consider deferring panel re-anchor until the pointer crosses the monitor midpoint (or let it follow; `panelWorkArea` recomputes). Ensure `placeMu`/dock lock ordering avoids deadlock.
- On `WM_DPICHANGED`, adopt the target monitor DPI/size explicitly and keep the drag origin coherent. Do not rely on ignoring `lParam` while continuing an in-flight drag.

#### Explicit "Move to monitor" menu

- Add a tray submenu generated from `enumerateMonitors()`: e.g. `Mover a pantalla` → `Principal (1920×1080)` / `Pantalla 2 (2560×1440)`, using device name/primary for selection and command IDs per row. If only one monitor, hide/disable the submenu.
- Optionally add a global hotkey or `idupiPanelMessage` type (`{"type":"move-monitor","direction":"next"|"previous"|"index"}`) if the desk page should expose a button; not required for first slice.
- Menu creation uses `CreatePopupMenu` plus `AppendMenu(MF_POPUP, ...)` (new bindings not currently in `win32.go`), or simpler flat "Mover a la siguiente pantalla" first if submenu work is deferred. A submenu is clearer for 3+ monitors.

#### Cross-monitor move algorithm

Create one shared helper used by tray, follow mode, and display-change recovery:

```go
func (a *app) moveBubbleToMonitor(target monitor, preserveSide bool) {
    // 1. Compute bubble size for target.DPI.
    size := scaleFor(target.DPI, bubbleLogicalSize)

    // 2. Preserve side + normalized Y from the current resting rect/work area.
    src := a.bubbleRestingRect() // undock offset if currently docked
    srcWork := a.bubbleMonitorWorkArea()
    left := snapsLeft(src.X, size, srcWork)
    ratio := clamp01(float64(src.Y-srcWork.Y) / float64(maxInt32(1, srcWork.H-size)))

    y := target.Work.Y + int32(math.Round(ratio*float64(maxInt32(0, target.Work.H-size))))
    var x int32
    if left { x = target.Work.X } else { x = target.Work.X + target.Work.W - size }

    // 3. Serialize with dock/panel placement.
    //    Move bubble under dock.mu (update dock.work = target.Work, clear docked/anim),
    //    setWindowPos(hwnd, hWndTopMost, rect{x,y,size,size}, swpNoActivate).
    // 4. Update a.dpi, a.bubbleSize, rebuild animator (a.startBubbleAnimator()), request redraw.
    // 5. If panel visible: a.placePanel(panelHWND). Maximized panel uses target.Work via
    //    panelDockGeometry.anchorRect. If hidden: optionally reseat with panelInitialRect.
    // 6. persist Bubble + Monitor + Anchor; mark bubble activity so idle docking starts fresh.
}
```

Behavior details:

- **Landing state**: land fully visible on the same vertical edge and relative height. If the bubble was docked, either land undocked visible and let the normal 2.5 s idle timer re-dock, or re-dock immediately at the same side. Landing visible is easier to verify and avoids a half-hidden window on the new monitor. If preserving dock state, compute `dockedBubbleX` with target work rect instead.
- **Panel state**: `panelDockGeometry` already tracks `maximized`; `anchorWithDock` will fill the new monitor if maximized. For normal panel, `placePanel` recomputes `anchoredPanelRect` on target work. If cell-division animation is active, cancel/complete it before moving; do not move the frozen overlay rect across monitors mid-animation.
- **DPI/size**: update `a.dpi`, `a.bubbleSize`, rebuild the animator (`startBubbleAnimator`) and redraw. `getDpiForWindow` is cached elsewhere; avoid stale DPI assumptions when computing target rect.
- **Persistence**: `persistBubbleRect` today saves `state.Bubble`; add monitor/anchor persistence there or in a new helper called after move and snap. `shutdown` already calls `persistBubbleRect`.

### 5.4 Optional follow mode: follow active window's monitor

Add a persisted/session mode: `manual` (default, current behavior) vs `active-window` (bubble follows the monitor of the foreground app window). Do not make cursor-follow the default: cursor-follow causes constant motion and jumps while the user works on a monitor.

Concrete algorithm:

1. `GetForegroundWindow` is already bound at `win32.go:71` (`procGetForegroundWindow`), though currently unused. Add `GetWindowThreadProcessId` and use existing `kernel32` for `GetCurrentProcessId` (or expose helper).
2. Skip/move-nothing when:
   - foreground HWND is 0, belongs to IDUPI's own process, or is the shell/desktop (`Progman`, `WorkerW`, `Shell_TrayWnd`, or `GetShellWindow`);
   - bubble is being dragged (`mouseDown`/`mouseDragged`);
   - panel is open (`panelOpenNow()`) — do not yank an open panel away from the user;
   - a cell transition is running.
3. Get the foreground window rect and resolve target monitor with `monitorForRect` (largest overlap area, fallback primary). This matches `desk-computer.mjs:434-468`.
4. Require stability: only switch after the target monitor differs from the current monitor for 2 consecutive polls at ~400 ms (≈800 ms debounce). This avoids following transient tooltips/dialogs/alt-tab flicker.
5. When switching, call the same `moveBubbleToMonitor(target, preserveSide=true)`. Clear dock/anim state, update panel, persist placement, and do not steal focus (bubble is `WS_EX_NOACTIVATE`; `SetWindowPos` uses `SWP_NOACTIVATE`).
6. Manual override: dragging the bubble or choosing "Move to monitor" should turn follow mode off (or pin to that monitor) so the bubble does not immediately snap back. The tray menu should show a checkable `Seguir ventana activa` item. If follow is left on, dragging should disable it immediately.
7. Display topology change: re-enumerate; if follow is on, reassess foreground window after the display change; if current monitor removed, `monitorForRect`/fallback handles primary/nearest. If manual, resolve saved device or fallback monitor containing saved point.
8. Foreground process changes are infrequent relative to frame rendering; a 400 ms poll is cheap. If polling is undesirable, a WinEvent hook (`SetWinEventHook(EVENT_SYSTEM_FOREGROUND)`) is the event-driven alternative, but polling is simpler, testable, and avoids callback lifetime complexity.

### 5.5 Display topology and display-change behavior

- `WM_DISPLAYCHANGE` (`win32.go:124`, handled at `bubble_windows.go:269-271`) should:
  1. Re-enumerate monitors.
  2. Resolve current monitor by saved `Monitor` device, then by bubble rect overlap/point, then primary.
  3. Recompute bubble size for the resolved monitor DPI, re-clamp using anchor/side/ratio if the monitor geometry changed, and reposition.
  4. Reset stale dock state (`dock.work = newWork`, `docked=false`, `animActive=false`).
  5. Refresh panel: visible → `placePanel`; hidden → `panelInitialRect`; maximized → new work area via `panelDockGeometry.anchorRect`.
  6. Persist updated placement only after the layout settles.
- `WM_DPICHANGED`: use target monitor DPI to compute new bubble size; update animator; re-place panel and re-anchor. Avoid the current "ignore suggested rect and use old drag origin" behavior during active drags.
- Monitor removed while bubble is on it: fallback to primary or nearest monitor (existing `MONITOR_DEFAULTTONEAREST` is acceptable), but preserve side/ratio. Monitor added/changed: no destructive reset; simply allow move menu to list it.

### 5.6 PC tests to add

- State v2→v3 migration: saved rect on negative-origin left monitor and right monitor stays there; no `primaryWorkArea` clamp when saved monitor exists.
- Monitor resolution: device name match; missing device falls back to max-overlap/point; no monitors falls back to single virtual monitor; primary only when no saved location.
- Anchor mapping: same edge + ratio across different resolutions/DPI; clamped at edges; docked bubble persists resting anchor not half-hidden x.
- Move helper: preserves side/ratio, updates DPI/size, moves visible panel, keeps maximized panel filling target work area, resets dock work.
- Follow policy: pure function for target monitor/debounce; ignores own process/shell windows; pauses while dragging/panel open; manual move disables follow.
- Geometry tests continue covering negative-origin monitors and straddling windows.

---

## 6. Proposed phone multi-display support

### 6.1 Discover and choose displays

Use Android's display services from the accessibility service:

- `DisplayManager` (`service.getSystemService(DisplayManager::class.java)`).
- `displays = displayManager.getDisplays()` (or `getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)` filtered/merged for external/presentation displays). Always include `Display.DEFAULT_DISPLAY` if valid.
- Register `DisplayManager.DisplayListener` (`onDisplayAdded`, `onDisplayRemoved`, `onDisplayChanged`) on the main executor/handler. Bubble window mutation must stay on main thread (`IdupiAccessibilityService.kt:205-207` comment).
- Eligibility rules (fail closed):
  - `display.isValid` and `display.state == Display.STATE_ON` (or at least not OFF/UNKNOWN);
  - default display always eligible;
  - secondary displays only when they are presentation/external displays and (recommended) the owner has explicitly enabled multi-display bubble or selected a display;
  - **never auto-spawn** on arbitrary virtual displays: IDUPI already creates scrcpy virtual displays for phone-health (`hidden-display-reader.mjs:7-16`, `49-70`) and Android emulators/cast displays exist too. Explicit display selection/opt-in prevents overlays on those.
- Live identity is `displayId` (unstable across disconnect/reconnect). Public `Display.getName()` is available for display label; do not persist by `displayId` alone. Persist a role/preference (default vs external, optional display name), then re-resolve on `DisplayListener` events. If the selected display disappears, fall back to default display (or hide until the user chooses).
- `Display.getRealMetrics()` (API 17, deprecated in 31) / `WindowMetrics` from a window context (API 30+) for pixel size; per-display density from display context resources or `densityDpi`; account for cutouts/insets on secondary displays as needed. `Display.getFlags()` includes `FLAG_PRESENTATION`, `FLAG_PRIVATE`, etc.; `DISPLAY_CATEGORY_PRESENTATION` is the documented candidate source.

### 6.2 Display-scoped window host

The core primitive is a display-scoped context + window manager pair. Per Android docs (and AOSP AccessibilityService):

- **API 31+ (Android 12+)**: `AccessibilityService.createWindowContext(display, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)`; AOSP wraps this in an `AccessibilityContext` with the overlay window token for that display.
- **API 30 (Android 11)**: `service.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)` (the display context is not itself a UI context; obtain the window context from it). AOSP Android 11's `createDisplayContext` also sets the display overlay token on its WindowManager; either route should be validated on target OEMs because external-display overlay policy varies.
- **API 29 (minSdk 29)**: no public display-targeted `createWindowContext(Display, ...)`; keep secondary-display support off/fallback to default display only rather than risking a wrong-display token or crash. Guard all display-target code with `Build.VERSION.SDK_INT >= Build.VERSION_CODES.R`/`S`.

Define a host object:

```kotlin
class BubbleDisplayHost(
    val displayId: Int,
    val context: Context,        // display window context for view creation
    val windowManager: WindowManager,
    val density: Float,
    val widthPx: Int,
    val heightPx: Int,
    val insets: Insets,          // optional; at least avoid status/nav bars for expanded panel
)
```

Use the host's `context` for view constructors/inflaters and the host's `windowManager` for every `addView` / `updateViewLayout` / `removeView`:
- root collapsed/expanded window (`PhoneBubbleOverlay.kt:1874-1923`, 4740-4761)
- suggestion chip (`1032-1077`)
- notice card (`1087-1130`)
- `BubbleLiquidMotion` overlay (`BubbleLiquidMotion.kt:34-37`, `172-193`)
- any future overlay windows.

Coordinates are **display-local**: each display's window has `x=0,y=0` at its own top-left. Do not use PC virtual-desktop coordinates. `FLAG_LAYOUT_NO_LIMITS` for docked negative x still works per display; `BubbleWindowSpecs` must use the host's screen width/height and `host.density` rather than `service.resources.displayMetrics` and the constructor-time `density`.

Replace/fix:
- `screenSize()` → `currentHost.widthPx to currentHost.heightPx`
- `dp()` → host-density conversion; rebuild views when host density changes
- `onConfigurationChanged` → per-display `DisplayListener.onDisplayChanged(displayId)` + maybe keep service callback as fallback; update host metrics/density and re-clamp only that display's state
- `BubbleRootLayout(service)`, `TextView(service)`, `LinearLayout(service)`, etc. → `currentHost.context`
- `BubbleLiquidMotion(service, windowManager)` → constructed/recreated with host context + WM per display
- `Toast.makeText(service, ...)`, `startActivity`, clipboard/TTS/recognizer can stay service-based initially; they are not display window creation, though Toast location on secondary displays may be vendor-dependent.

### 6.3 Window movement is not continuous across displays

Android treats each display as a separate window hierarchy. You cannot drag a window from display A to display B and continue updating `LayoutParams.x` across the seam; the window is removed from A's `WindowManager` and added to B's. Therefore implement **display move** as:

1. Capture normalized anchor (side + `ratioY`, same formula as PC but display-local).
2. Cancel dock/liquid/animations; remove old display's windows (`root`, chip, card, liquid layer) from old host WM.
3. Resolve/recreate the new `BubbleDisplayHost` for target display.
4. Rebuild the overlay view tree (and all density-dependent cached views) using the new host context; add to new host WM at the target anchor; re-render shared state.
5. If expanded or a card/chip is open, decide policy: close non-primary popups; for an open panel either close it and reopen collapsed on new display, or rebuild expanded on new display. Closing and re-opening collapsed is less error-prone for first version.

UX for move: long-press bubble / panel header action `Mover a pantalla` listing eligible displays; optionally a small display badge. There is no cross-display drag gesture because touch input is confined to each display.

### 6.4 Single active display vs mirror on all displays

#### Option A (recommended first): one active display, move/follow

- Keep one `PhoneBubbleOverlay`/global chat/session state; add a rebindable display host and `moveToDisplay(displayId)`.
- Preserve chat/controller/voice state across move. Be careful: current `detach()` (`PhoneBubbleOverlay.kt:1935-2020`) calls `controller.close()`, removes hosts, cancels jobs, cancels notifications. Do **not** reuse `detach()` for a display move; factor a `detachWindowsForDisplayMove()` that only tears down views/window state and reattaches on the new display, or keep a single overlay object whose `host` can be swapped and whose `rebuildContent()` uses the new host context.
- Global host singletons (`BubbleRequestHost`, `ApprovalVoiceHost`, `SuggestionBubbleHost`, `InboxAlertHost`) remain attached once to the single active overlay; do not create a second overlay instance or hosts will conflict.
- `openForAssistantDictation`, `openForOwnerRequest`, alert-answer expansion target the active display; if the selected display is secondary, IME behavior must be tested (see risks).
- Persist selected display role (`default`/`external`/specific name) in settings if desired; when display removed, fall back to default and optionally notify.

#### Option B (later, if product wants persistent presence on every screen): mirror surfaces

- Split `PhoneBubbleOverlay` into:
  - `BubbleSession` (one per service): `BubbleChatController`, pending approvals, suggestions/alerts, voice/TTS state, settings, request hosts; owns state and network/pollers.
  - `BubbleSurface` (one per eligible display): display host, root/pill/panel/chip/card/liquid views, position/dock/panelPosition, gesture handling, rendering from shared session state.
- Invariants:
  - Only one surface may be expanded/focusable at a time; tapping a collapsed surface promotes it or opens its panel and collapses the previous.
  - Only the owning surface gets IME focus; other surfaces render collapsed bubble/badges.
  - Shared state flows to all surfaces; per-surface UI state (`position`, `docked`, `mode`, `panelPosition`, `density`) stays local.
  - `DisplayListener` adds/removes surfaces; key by `displayId`, with fallback positions.
- This is a much larger refactor of a 5,300-line class. Do it only after Option A proves display host/window creation and OEM behavior.

### 6.5 Follow active display (phone analogue)

There is no global cursor across Android displays. A useful "follow" is **follow the display hosting the active app/window**:

- API 30+: use `service.getWindowsOnAllDisplays()` (returns `SparseArray<List<AccessibilityWindowInfo>>` keyed by display ID) and `AccessibilityWindowInfo.getDisplayId()` to find the active/focused application window's display. Do not assume `AccessibilityEvent.getDisplayId()` is public on all targets; `getWindowsOnAllDisplays` + `getDisplayId` are the verified API 30 surface.
- Track target display on accessibility events; debounce ~700 ms; ignore IDUPI's own overlays (filter by package/type and display); ignore displays not eligible/on.
- Default `follow = off` (pinned to default or chosen display). If `follow = on`, moving to a new display uses the same `moveToDisplay` path; do not follow while the panel is expanded or user is interacting with the bubble; manual move pins/disables follow.
- If the current display disappears, fall back to default display and cancel pending follow transitions.
- Accessibility reads for secondary display:
  - `ApprovalScreenReader.roots()` / `activeWindowTitle()` and `PhoneBubbleOverlay.targetInForeground()` / `IdupiAccessibilityService.refreshActiveWindowPackage()` should use `windowsOnAllDisplays` when targeting a non-default display and filter by that `displayId`.
  - `PhoneWindowFilter.PhoneWindowRef` should gain `displayId` or a display-aware selection helper so IDUPI's own overlay on the active display is excluded while the app behind it on the same display is read. Do not read default-display windows while the bubble is acting on an external display.
  - `ApprovalScreenReader` top-band heuristic should use the target display's metrics, not `service.resources.displayMetrics`.

### 6.6 Risks and platform constraints for phone

- **IME/soft keyboard on secondary displays**: external/DeX displays may not show the phone's soft keyboard for an accessibility overlay; text input may work only with hardware keyboard or may appear on the default display. Validate on target devices; consider read-only expanded panel or quick-action-only UI on secondary displays in first version, or keep focus/expanded chat on default display.
- **Overlay policy on secondary displays**: OEMs may restrict `TYPE_ACCESSIBILITY_OVERLAY` on external/DeX/cast displays. Catch `WindowManager.BadTokenException`/`SecurityException` on `addView` and fall back to default display with a log line; never crash the accessibility service.
- **Display IDs are ephemeral**: persist role/name preference, not `displayId`; re-resolve on `DisplayListener`.
- **Density and size change**: secondary displays commonly have different density; the current immutable `density` is wrong. Recreate views/animation when host changes or density changes.
- **Keyguard/lock state**: keep the existing keyguard gate unless explicitly designed for external displays. An external display may be on while the phone is locked; do not accidentally bypass the bubble's security gate.
- **Virtual displays**: hidden-display-reader/scrcpy and casting displays can appear in `DisplayManager`; only opt-in/presentation-selected displays should get a bubble.
- **State duplication**: mirroring risks duplicate polling, voice sessions, TTS, alert handling and foreground filters; Option A avoids this by keeping one session/overlay. Option B must centralize all state and hosts.

### 6.7 Phone tests to add

- Pure anchor mapping per display (`BubbleOverlayPosition` side/ratio; negative x dock handling per display width; different densities).
- Display eligibility/filter logic (default included; external opt-in; OFF/invalid/own virtual excluded).
- Single-display move: chat/controller state survives move; only one active window; old windows removed from old WM; new windows added to new WM; fallback on display removal.
- DisplayListener behavior: add/remove/change rebuilds host metrics/density; no stale `screenSize()` or `density`.
- Accessibility filter: `windowsOnAllDisplays` display-id selection and own-overlay filtering per display.
- Mirror (if Option B): only one expanded surface, shared state renders on all surfaces, host attachment/detachment invariants.

---

## 7. Recommended implementation order

1. **PC bug fix first (small, high-value):**
   - Add `monitors_windows.go` (device/work/DPI enumeration) modeled on `screen-helper`.
   - Add v3 state with monitor device + anchor; fix `loadOrInitState` to resolve the saved monitor/point rather than clamping to primary; update tests.
   - Persist monitor/anchor on snap/shutdown.
2. **PC explicit move:**
   - Add tray submenu / optional hotkey using shared `moveBubbleToMonitor`; preserve side/ratio, update DPI/animator, re-anchor panel, reset dock state.
   - Verify drag across monitors and mixed DPI; add pure monitor-resolution/anchor tests.
3. **PC follow active window (optional setting):**
   - Add menu toggle + debounced foreground monitor poll using `GetForegroundWindow`/`monitorForRect`; ignore own process/shell, pause while panel open/dragging; manual move disables follow.
4. **Phone display host foundation:**
   - Add `BubbleDisplayHost`/display enumeration + `DisplayListener`; refactor `PhoneBubbleOverlay` and `BubbleLiquidMotion` to use host context/WM/density/size/metrics.
   - Begin with API 30/31+ secondary-display support, default-display fallback below 30.
5. **Phone single-active display move:**
   - Preserve session/controller state; add "Move to display" action; detach/recreate windows on target display with same side/ratio; fallback when display disappears.
6. **Phone accessibility/display-aware reads and optional follow/mirror:**
   - Update `PhoneWindowFilter`, `ApprovalScreenReader`, foreground package logic to `windowsOnAllDisplays`/displayId where needed.
   - Only then consider follow-active-display and, if required, mirror surfaces.

---

## 8. Evidence index

### PC

- `idupi-server/desk-shell/app.go:139-158` — startup uses `primaryWorkArea()` and clamps both bubble and panel to it.
- `idupi-server/desk-shell/app.go:176-209` — bubble/panel persistence.
- `idupi-server/desk-shell/app.go:211-237` — display-change reflow uses `workAreaFor` at bubble center; resets dock; updates DPI/size/animator/panel.
- `idupi-server/desk-shell/app.go:854-861` — `panelWorkArea` from bubble center.
- `idupi-server/desk-shell/app.go:863-897` — `panelAnchorRect` with anchored panel geometry.
- `idupi-server/desk-shell/app.go:899-930` — panel initial rect; primary fallback only when bubble invalid.
- `idupi-server/desk-shell/app.go:932-943` — `placePanel`.
- `idupi-server/desk-shell/bubble_windows.go:24-75` — bubble creation at persisted rect.
- `idupi-server/desk-shell/bubble_windows.go:193-250` — drag/click; no monitor clamp while dragging; panel follows.
- `idupi-server/desk-shell/bubble_windows.go:269-271` — `WM_DISPLAYCHANGE`/`WM_DPICHANGED` -> reflow.
- `idupi-server/desk-shell/dock_windows.go:73-85` — `bubbleMonitorWorkArea` via `MonitorFromPoint` nearest.
- `idupi-server/desk-shell/dock_windows.go:282-314` — release snap uses current monitor work.
- `idupi-server/desk-shell/dock_windows.go:316-328` — `resetDockForDisplay`.
- `idupi-server/desk-shell/dock.go:35-88` — pure snap/dock/undock with negative origins.
- `idupi-server/desk-shell/panel_geometry.go:10-36` — maximize/restore + maximized re-anchor to work rect.
- `idupi-server/desk-shell/panel.go:407-447` — show re-places panel from bubble; `showAnchored`.
- `idupi-server/desk-shell/panel.go:486-554` — `reflow`, `anchorIfVisible`, `anchorWithDock`, `toggleMaximize`.
- `idupi-server/desk-shell/state.go:10-28` — `rect` + v2 `deskState`; no monitor identity.
- `idupi-server/desk-shell/state.go:60-110` — normalize/load; no monitor awareness.
- `idupi-server/desk-shell/state.go:149-172` — `clampRect`.
- `idupi-server/desk-shell/win32.go:58-59` — `MonitorFromPoint`, `GetMonitorInfoW` only.
- `idupi-server/desk-shell/win32.go:71` — `GetForegroundWindow` already bound (currently unused).
- `idupi-server/desk-shell/win32.go:350-355` — `monitorInfo` lacks `SzDevice`.
- `idupi-server/desk-shell/win32.go:426-443` — `workAreaFor`, `primaryWorkArea`.
- `idupi-server/desk-shell/config.go:17-39` — Config has no monitor selection.
- `idupi-server/desk-shell/tray_windows.go:193-239` — tray menu has no move/follow monitor entry.
- `idupi-server/desk-shell/state_test.go:214-240` — clamp tests confirm negative-origin work-area handling in pure function, but app startup always passes primary.

### Phone

- `app/src/main/java/com/idupi/app/data/phone/bubble/PhoneBubbleOverlay.kt:180-198` — single `windowManager`, `liquidMotion`, `density` from service.
- `PhoneBubbleOverlay.kt:473-477` — `setVisible` attaches/detaches.
- `PhoneBubbleOverlay.kt:1032-1077` — suggestion chip window on same WM.
- `PhoneBubbleOverlay.kt:1087-1130` — notices card window on same WM.
- `PhoneBubbleOverlay.kt:1802-1850` — `onConfigurationChanged` uses service resources; does not refresh density.
- `PhoneBubbleOverlay.kt:1874-1923` — root window params + `windowManager.addView`.
- `PhoneBubbleOverlay.kt:4675-4774` — `screenSize`, `pillSize`, specs, `applyWindow`, `windowX`.
- `PhoneBubbleOverlay.kt:4795-4796` — `dp()` uses constructor-time `density`.
- `app/src/main/java/com/idupi/app/data/phone/bubble/BubbleOverlayModel.kt:99-158` — window specs use passed screen px/density; `FLAG_LAYOUT_NO_LIMITS` only collapsed.
- `app/src/main/java/com/idupi/app/data/phone/bubble/BubbleOverlayModel.kt:166-293` — screen-local position/snap/dock/panel math.
- `app/src/main/java/com/idupi/app/data/phone/bubble/BubbleLiquidMotion.kt:34-37,172-193` — liquid layer uses same context/WM, `TYPE_ACCESSIBILITY_OVERLAY`.
- `app/src/main/java/com/idupi/app/data/phone/control/IdupiAccessibilityService.kt:72-80` — one lazy overlay instance.
- `IdupiAccessibilityService.kt:243-246` — config callback.
- `IdupiAccessibilityService.kt:399-418` — active window package via default-display `windows`/`rootInActiveWindow`.
- `app/src/main/java/com/idupi/app/data/phone/bubble/ApprovalScreenReader.kt:132-149,187-195` — reads `service.windows` / `rootInActiveWindow`.
- `ApprovalScreenReader.kt:175-185` — default display metrics for top band.
- `app/src/main/java/com/idupi/app/data/phone/control/PhoneWindowFilter.kt:24-57` — own overlay filtered by type/package only; no displayId.
- `app/src/main/java/com/idupi/app/data/phone/control/IdupiAccessibilityService.kt:205-207` — window add/remove must run main thread.
- `app/src/main/AndroidManifest.xml:363-374` — accessibility service declaration; no service-level `configChanges` requirement for display listener, but service gets `onConfigurationChanged`.
- `app/build.gradle.kts:50-51` — minSdk 29, targetSdk 36.
- Android SDK 36 `api-versions.xml`: `Context.createWindowContext(Display,int,Bundle)` since 31; `Context.createWindowContext(int,Bundle)` since 30; `AccessibilityService.getWindowsOnAllDisplays()` since 30; `AccessibilityWindowInfo.getDisplayId()` since 30; `WindowManager.getCurrentWindowMetrics()` since 30.

### Remote-screen reuse

- `idupi-server/screen-helper/win32.go:95-188` — Monitor struct, EnumDisplayMonitors, work/bounds/DPI/primary.
- `idupi-server/screen-helper/coords.go:14-88` — virtual bounds, SelectBounds, normalized monitor-relative pointer.
- `idupi-server/lib/desk-computer.mjs:360-468` — mapShotPoint, virtualBounds, monitorForWindow max-overlap/primary fallback.
- `idupi-server/screen-helper/dxgi_windows.go:306-363` — per-monitor DXGI state/backoff.
- `idupi-server/lib/virtual-display.mjs:130-251` — extend topology, name-based added monitor tracking, preserve physical monitors on disable.
- `idupi-server/screen-helper/display_windows.go:63-119` — SetDisplayConfig extend/internal and resize by device name.
- `idupi-server/lib/screen-routes.mjs:214-217,292-356` — helper recycle after topology change; per-monitor stream session.
- `idupi-server/lib/screen-stream.mjs:40-131` — session fixed to monitor, capture size/quality.
- `idupi-server/screen-helper/main.go:211-248` — monitor index clamp; per-monitor capture/tile cache key.
- `app/src/main/java/com/idupi/app/viewmodel/RemoteScreenViewModel.kt:135-190` — monitor picker selection restarts stream; monitor switch full keyframe.
- `app/src/main/java/com/idupi/app/domain/model/ScreenViewport.kt:14-23` — viewport fits selected monitor aspect.
- `idupi-server/lib/hidden-display-reader.mjs:7-16,49-70,262-285` — Android virtual display IDs are parsed/ephemeral; operations use `-d`/`--display`.

---

## Memory candidates

```json
{"memory_candidates":[{"title":"PC bubble returns to primary because startup clamps state to primary work area","type":"discovery","content":"What: idupi-server/desk-shell app.go loadOrInitState clamps persisted Bubble and Panel rects to primaryWorkArea(), and state.go stores only raw rects with no monitor identity. Why: explains why the desk bubble cannot stay on a secondary monitor across restarts even though runtime drag/snap/panel geometry already supports multi-monitor. Where: idupi-server/desk-shell/app.go:139-158, state.go:22-28, win32.go:350-355, config.go, tray_windows.go. Learned: state v3 needs monitor device name + side/ratio anchor and load must resolve the saved monitor instead of clamping to primary."},{"title":"Phone bubble overlay is hard-bound to the accessibility service default display","type":"discovery","content":"What: PhoneBubbleOverlay uses one default-display WindowManager, a constructor-time density, and service.resources.displayMetrics for all root/chip/card windows; BubbleLiquidMotion reuses that same WindowManager. No DisplayManager/displayId/display context exists, and onConfigurationChanged does not refresh density. Accessibility readers also use service.windows/rootInActiveWindow. Where: PhoneBubbleOverlay.kt:180-198,1874-1923,4675-4778; BubbleLiquidMotion.kt:34-37,172-193; ApprovalScreenReader.kt:132-149; IdupiAccessibilityService.kt:399-418. Learned: multi-display phones need a per-display host (createDisplayContext + createWindowContext(TYPE_ACCESSIBILITY_OVERLAY) API 30/31+) and display-aware accessibility window filtering."},{"title":"Remote-screen multi-monitor patterns reusable for bubble placement","type":"architecture","content":"What: Remote-screen code provides OS monitor enumeration with primary/name/bounds/work/DPI, monitor-relative normalized coordinates, largest-overlap monitorForWindow fallback, per-monitor isolated DXGI state/backoff, name-based topology re-enumeration/recycling, and explicit ephemeral display IDs for Android virtual displays. Where: screen-helper/win32.go, coords.go, dxgi_windows.go; lib/desk-computer.mjs; lib/virtual-display.mjs; lib/hidden-display-reader.mjs. Learned: reuse name/role identity and normalized anchors, not enumeration index IDs; do not auto-spawn bubbles on virtual displays."}]}
```
