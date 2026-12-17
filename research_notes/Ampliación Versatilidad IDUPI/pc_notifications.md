# PC notification parity for IDUPI turns — research notes

Date: 2026-12-17
Scope: read-only research (no code edits). Sources inspected: `idupi-server/web/desk/`, `idupi-server/desk-shell/`, `idupi-server/lib/desk-*.mjs`, `idupi-server/lib/phone-agent*.mjs`, `idupi-server/bin/idupi-phone.mjs`, Android `app/src/main/java/com/idupi/app/data/phone/` (bubble, approval, inbox) plus `service/IduPiForegroundService.kt`.

## 1. Executive summary

1. **There is no PC popup for turn completion or agent output.** In the desk shell the only call to the tray-balloon helper (`balloon`) is the dropped-file upload result (`desk-shell/app.go:1118-1137`). A finished desk turn (`turn_finished`) only clears the bubble's `working` flag (`desk-shell/app.go:351-409`). It does not increment `unread`, does not splash, does not show a balloon, and does not change the tray tooltip. `turn_delta` (the agent writing text) is not even parsed by the shell.
2. **Why the PC panel "closes/hides" during a turn:** the shell's R10 auto-retract merges the panel into the bubble only when the server emits `computer {active:true}` — i.e. when the desk agent performs its first computer-control action in that turn (`lib/desk-computer.mjs:1021-1027`, `ensureSession` at `:1179-1205`). It exists so the panel is not in the agent's screenshots (`desk-computer.mjs:1301-1315` waits 600 ms for the merge) and so the screen is free. A normal (non-computer) turn never hides the panel. The bubble itself never hides; when the panel is closed the shell edge-docks the orb half off-screen after 2.5 s idle (`desk-shell/dock.go:94-95`, `dock_windows.go:210-257`) — the phone has the same idle dock rule, so docking is parity, not the divergence.
3. **When the auto-retracted panel finishes, the shell does reopen it** (1.5 s debounce, only if the shell itself hid it and the owner did not toggle it; `desk-shell/retract.go`). Observed local shell log counts agree: 5 `panel: se guarda…` and 5 `panel: vuelve al terminar…` for 19 `turno en curso` / 18 `turno terminado`. The silent case is when the panel was **already closed / not auto-retracted** (the owner closed it, or the turn never used the computer): finish produces only the bubble's return from working to ready — no badge, no balloon, no unread count, no tray text change.
4. **The phone's turn notification surface is the bubble itself.** The phone bubble long-polls its turn (`BubbleChatController.follow`, `GET /api/v1/phone/agent/turns/{id}?wait=25`), streams step summaries and the answer into state, and `BubbleTurnPanel` implements: **expanded panel collapses on entering a busy phase** (keeping the poll alive), and **auto-expands when the phase leaves busy for DONE or FAILED** so the owner reads the answer/error without tapping. The collapsed pill shows the working liquid + primary-tinted mark + content description “IDUPI está trabajando en tu pedido”. Alerts separately wiggle + haptic + chip with a badge (`InboxAlertHost` / `PhoneBubbleOverlay.presentCue`), and approvals can post a high-importance Android notification (`ApprovalNotifier`, with Aprobar/Rechazar actions) in addition to the bubble banner/badge.
5. **`web/desk` is only a panel client.** It has no browser Notification API, no `document.title` updates, no sound, no new-window/toast path. Its ambient "working" state is wave colors + a visually hidden `sr-only` title (`index.html:47`), and the panel window is a frameless tool window (`WS_EX_TOOLWINDOW`, no taskbar button). The hidden WebView page also cannot ask the shell to notify: the page→shell message vocabulary is only `ready` / `hide` / `drag` / `maximize` (`panel_glass.go:197-215`, `panel.go:166-181`). All OS-level signaling must therefore come from the Go shell, which already receives the same SSE stream independently.

## 2. Current server contract (what actually reaches the PC)

Source: `idupi-server/lib/desk-routes.mjs` (SSE contract also documented at `idupi-server/docs/desk.md:34`).

| Event | When published | Payload relevant to UI |
|---|---|---|
| `turn` | Only when a turn transitions to `running` inside `runTurnJob` (`:757-758`). `beginTurn` creation (`:897-913`) publishes nothing. | `{ turn: store.get(id) }`; turn has `id`, `text`, `status`, `answer`, `steps`, `error`, `lastActivityAt`, `activity`, `agent`, `origin` … (`phone-agent-turns.mjs:315-330`). |
| `turn_delta` | Every streamed model text delta (`onDelta` → `publish("turn_delta", { turnId, text })`, `:774-776`). | `{ turnId, text }` — no steps/activity. |
| `turn_finished` | When done (`:796-799`), failed (`:800-810`), cancelled by user (`:917-952`), or when a new request supersedes the active turn (`:881-895`). | `{ turn: store.get(id) }`; `turn.status` is `done` / `failed` / `cancelled`. |
| `approval` / `approval_resolved` | Command approval registry / computer grant & risk cards (`desk-computer.mjs:1153,1221`, `desk-routes.mjs:1266,462-467`). | `{ id, title, detail, … }` / `{ id, decision, source }`. |
| `computer` | `activate()` on first computer action of a turn (after grant or with trust) → `{active:true,turnId}`; `deactivate()`, turn end, stop → `{active:false,turnId}` (`desk-computer.mjs:1021-1034,1124,1649`). | `{ active, turnId }`. |
| `notification` / `notification_removed` | A background poll (default 3000 ms, `DEFAULT_NOTIFICATION_POLL_MS` at `desk-routes.mjs:63`) compares the **inbox** list; only items with `state === "open" && importance === "high"` count (`isDeskNotificationItem`, `:188-194`), shaped to `{id, app, appLabel, sender, conversation, text, receivedAt}` (`:203-214`). New IDs publish `notification`; disappeared IDs publish `notification_removed` (`:599-608`). Polling runs only while ≥1 SSE client is connected (`:1025-1030,1048-1051`). | No unread counter field is sent. No turn-derived notification is ever emitted. |
| `snapshot` | On every SSE connect (`:1021`), and after add-project (`:1163`). | `bootId`, `trust`, `projects`, `activeTurn`, `recentTurns` (last 20), `approvals`, `notifications`, `terminals`, `computer`, `updates`, `settings` (`:996-1010`). |
| `trust`, `settings`, `terminals`, `updates` | Various. | Not relevant to turn notification. |

Important gaps in the current contract:

- **Steps and liveness are not published on the desk stream.** In `runTurnJob`, `onActivity` only calls `store.touchActivity(id)` (`:777-783`), and `onStep` only calls `store.addStep(id, step)` (`:784-790`). Both notify in-process store subscribers (used by `GET /api/v1/desk/turns/{id}?wait=` long-poll), but **no SSE frame is emitted**. `turn` is published only at `running` start, so the panel sees step/activity changes only through `turn_delta` text or terminal `turn_finished`.
- **The phone runner does publish step progress indirectly**: its long-poll `pollMarker(turn)` includes `updatedAt|status|steps.length` (`phone-agent-routes.mjs:119-122`), and `store.addStep` / `store.update` / `store.touchActivity` call `notify()` (`phone-agent-turns.mjs:204-212,402,419,453,472`), waking the waiting phone.
- **Turn results are not notifications.** Nothing in `desk-routes.mjs` converts `turn_finished` into `notification`/unread state; the notification feed is only the inbox mirror (`docs/desk.md:255-264`).
- Turns are serialized and a new turn supersedes the old (`beginTurn` cancels the active turn and publishes `turn_finished` with `cancelled`). The shell must not treat that as "agent finished and answered".

## 3. `desk-shell` current behavior (file by file)

### `app.go`

- State fields: `unread int` (`:61`), `working bool` (`:69`), `approvals map[string]struct{}` (`:70`), `trust bool` (`:71`), plus `retract *panelRetract` (`:76-78`) and the bubble animator (`:83`).
- `bubbleOptionsLocked` (`:543-582`) computes what the bubble looks like:
  - state priority: `serverUnavailable` → `bubbleControlling` (`controlling`) → `bubbleNeedsYou` (`len(approvals) > 0`) → `bubbleWorking` (`working`) → `bubbleReady` (`:549-563`);
  - `badge := a.unread`; if approvals exist and badge < 1, badge = 1 (`:566-569`);
  - there is **no “finished result” state or flag**; `working` simply turns off.
- `showPanel` (`:687-731`): waits for WebView readiness if needed, undocks the bubble, starts the cell-open animation (or `panel.show()`), calls `sprite.panelOpened()`, **clears `unread` (`setUnread(0)` at `:718,729`)**, updates tray tip. Note `noteOwnerPanel(true)` is only called by explicit owner paths (bubble click/hotkey/tray/instance), not by the retract auto-reopen (`:315-319`).
- `hidePanel` (`:736-763`): cell-close animation or `panel.hide()`; clears nothing; returns whether a visible panel was hidden.
- `applyDeskSignal` (`:349-409`):
  - On a turn signal with `Working == false`, calls `retract.turnFinished()` first (`:354-356`) — the safety net that ends a computer session if its `computer` inactive frame was lost.
  - Sets/clears `working` on `deskSignalTurn` (`:361-365`).
  - Tracks pending approvals by id; a new approval triggers `sprite.splash(0.7)` (`:403-407`); logs only kinds/counts; `requestRedraw()`.
  - **No unread increment, no balloon, no popup, no reopen hook for finished turns.**
- `setPendingApprovals` (`:419-443`) splashes on newly discovered pending approvals (used by the reconnect sync). It does not open the panel or balloon.
- `bumpUnread` / `setUnread` (`:270-329`) only change the bubble badge and tray tip; called only from the notification classifier path.
- `startFlash` / `clearFlash` (`:507-540`): transient ring used for uploads (`flashUploading` / `flashSuccess` / `flashError`); no notification/turn use.
- `runSSE` (`:995-1075`): for each frame it handles (in order):
  1. `classifyBootID` on `snapshot` → panel reload check (`:1006-1008`);
  2. `classifyThemeSettings` → accent (`:1011-1013`);
  3. `classifyComputer` (`event computer` or `snapshot.computer.active`) → `setControlling(active)` + `retract.computer(active)` (`:1017-1022`);
  4. `classifyDeskSignal` (`turn`, `turn_finished`, `approval`, `approval_resolved`, `trust`) → `applyDeskSignal` (`:1025-1027`);
  5. `classifyNotification` → if panel is **not** visible: `setUnread(hint.Unread)` or `bumpUnread()` (`:1028-1041`). While the panel is visible the notification is ignored for badge purposes (“the desk feed is on screen”).
  - `turn_delta` is not inspected at all.
  - On `sseConnected`: resets backoff, sets `serverOnline`, fires `syncDeskSignals()` (approvals + trust endpoints) and `syncTheme()` (`:1044-1051`).
  - **Snapshot hydration gaps**: `snapshot.activeTurn` is never turned into `working`; `snapshot.notifications` is never turned into an unread count; only `snapshot.computer.active` (via `classifyComputer`) and `snapshot.bootId`/settings are used. A shell restart or stream reconnect mid-turn can therefore show a non-working bubble until a new turn event arrives.
- `notifyUpload` (`:1118-1137`): the **only** caller of `a.balloon(...)`, with counts-only text and `niifInfo` / `niifWarning` flags.
- Bubble options expose `Unread`, `Status`, `Flash`, `State`, `Trust`, `Logo`, `DockRight`, `Accent`, `Hover` (`:570-581`); the renderer has no text slot, so the bubble's turn cue is purely the liquid/ring state.

### `sse.go`

- `classifyNotification` (`:89-113`): an event is a notification when the SSE event name contains `notification` (except `removed`/`resolved`) or equals `inbox`/`inbox-item`/`inbox_item`, **or** the JSON payload's `type`/`kind`/`event` matches that rule, **or** the payload has numeric `unread` / `unreadCount` / `unread_count` (authoritative count wins over increment).
- `isNotificationName` (`:115-129`) explicitly excludes names containing `removed` or `resolved`.
- `turn`, `turn_finished`, `turn_delta`, `approval`, `computer` are **not** notification names. (There is no unread field on turn events either.)
- `classifyComputer` (`:134-153`): reads `computer` `{active}` and `snapshot.computer.active`.
- `sseClient.stream` (`:199-249`): long-lived `GET /api/v1/desk/stream` with bearer token; no client timeout; reconnects are driven by `runSSE` with bounded backoff (`streamRetryDelay`, `:251-260`). The shell's stream is independent of the WebView page's stream.

### `signals.go`

- `deskSignalKind`: `none`, `turn`, `approvalPending`, `approvalResolved`, `trust` (`:29-37`).
- `deskSignal`: only carries `Working bool`, `ApprovalID`, `TrustEnabled` (`:39-45`). **No turn id, no terminal status (`done`/`failed`/`cancelled`), no outcome, no activity/step signal.**
- `classifyDeskSignal` (`:49-90`):
  - `turn` and `turn_finished` both require `payload.turn.status`; `Working = strings.EqualFold(status, "running")`. So `queued`, `done`, `failed`, `cancelled` are indistinguishable inside the shell.
  - `approval` / `approval_resolved` need `payload.id`; `trust` needs `payload.trust.enabled`.
- Privacy note at the top of the file: payload text never leaves this file; only kinds/ids/booleans are used; nothing is logged.

### `retract.go` (why the panel closes and when it reopens)

- Purpose comment (`:8-17`): while the desk agent drives the PC, an open panel merges back into the bubble so the screen is free; when the computer session ends, a panel the shell hid itself returns with the cell-open animation. Rules live in the pure `retractModel`, driven by `computer` frames, the turn-end safety net and owner panel actions.
- `computerActive` (`:66-78`): on a fresh session (not owner-recent within 1.5 s) clears override; cancels any pending reopen; if panel is open (visible or animating) and not already retracted and not overridden → `retractHide`.
- `hideApplied` / `hideMissed` (`:80-92`): a hide only books a reopen if it actually sent a visible panel away.
- `computerInactive` (`:97-110`): if something was retracted and not overridden, schedules a deferred reopen `retractDebounce = 1500 ms` later (`:21`); a new active cancels it.
- `turnFinished` (`:114-119`): safety net; calls `computerInactive` only when a session was active.
- `ownerOpened` / `ownerClosed` (`:121-140`): any manual toggle sets `override` and `ownerAt`; owner-closed panel is **never** reopened automatically, owner-opened panel is not hidden again for that session.
- `tick` (`:143-156`): fires `retractShow` only if still retracted, not overridden and not in a session.
- `run` (`:289-314`): `retractHide` logs `panel: se guarda mientras el agente usa la pantalla` and calls `hidePanel()`; `retractShow` logs `panel: vuelve al terminar el control de la PC` and calls `showPanel()`.
- So the current reopen-after-turn behavior exists **only for computer-control sessions where the panel was open and not manually toggled by the owner**. There is no reopen for ordinary turns (the panel was never hidden by the shell), and no notification substitute when the panel is closed at finish.

### `panel.go`

- `panel` struct (`:24-53`): WebView2 window, `visible`, `desired` document, `running`, `failure`, geometry, load watchdog, `pageBoot`.
- `run` (`:93-202`): creates WebView2 hidden, binds `idupiRetry` and `idupiPanelMessage`. **`idupiPanelMessage` (`:168-181`) handles only `ready`, `hide`, `drag`, `maximize`** via `parsePanelMessageDetails` (`panel_glass.go:197-215`). Unknown message kinds are ignored by design.
- `show()` (`:407-425`): syncs content, marks `visible = true`, places the panel beside the bubble, `ShowWindow(swShowNormal)`, **`SetForegroundWindow(hwnd)`**. `showAnchored` (`:430-447`) is the cell-animation reveal (also foregrounds).
- `hide()` (`:456-466`): persists rect, marks `visible = false`, `ShowWindow(swHide)`. The document stays loaded; hide does not navigate or destroy the WebView.
- `syncContent` (`:698-734`): navigates `/desk` (or the local offline/unauthorized HTML) when status changes; `onServerStatus` preloads `/desk` on online transitions. `onServerBoot` reloads the page when the server boot id changes (`:674-693`).
- `panelInitScript` (`:767-861`): injects the bearer token, patches same-origin `fetch` to add Authorization, marks `in-shell`, forwards frameless drag / hide / maximize messages. No notification bridge.
- Because the hidden page has no OS notification path and the page→shell vocabulary is closed, the shell itself must own any native popup; it already has the SSE stream, so no new page→shell channel is needed.

### `state.go`

- `deskState` persists only `Version`, `Bubble rect`, `Panel rect` (`:24-28`); version 2 migrates old drawer-dock panel geometry (`:30-34,60-78`); save is atomic temp+rename (`:126-145`).
- Nothing notification-related is persisted today, and nothing in the proposed design should add prompt/answer/result data here.

### `tray_windows.go`

- `trayTip` (`:116-135`): tooltip is `"IDUPI Desk"` + `" · controlando la PC"` when controlling + `" · N sin leer"` when `unread > 0` + server state. It does **not** say working or result-ready.
- `balloon(title, text, flags)` (`:151-165`): wraps `Shell_NotifyIconW(NIM_MODIFY)` with `NIF_INFO`, `szInfo`, `szInfoTitle`, `dwInfoFlags`; implementation exists and works; today only uploads call it. It uses the tray icon (requires `tray.present`).
- `trayWndProc` (`:241-279`): left-click toggles panel (`:249-255`); right-click opens menu (`Abrir` / `Ocultar` / `Detener el control del PC` / `Salir`, `:193-239`); **`ninBalloonUserClick` already calls `noteOwnerPanel(true)` + `showPanel()` (`:260-263`)** — a balloon click already opens the panel.
- `updateTrayTip` (`:137-149`) is called on status/controlling/unread changes and panel show/hide.

### Bubble rendering / dock / animation (supporting facts)

- `bubbleOptions`/`bubbleState` (`sprite.go:56-83`): ready, working, needs-you (approvals), controlling, unavailable; `Flash` only for uploads; badge drawn only when `Unread > 0` (`sprite.go:411-451`).
- `liquid.go`: `setActivity(pendingAlerts, working)` picks fill (`:81-88`); working uses a slightly fuller fill; `drain`/`absorb` for panel open/close (`:175-185`).
- `animation.go`: `calmFactorFor` speeds waves while working/controlling or panel open (`:289-300`); `frameInterval` drops to 10 fps when idle (`:304-315`). The working bubble is therefore animated but has no text.
- `dock.go:90-95`: `shouldDock(now, lastTouch, dragging, panelOpen, hover)` docks after 2.5 s idle when not dragging, panel closed and not hovered; it does **not** consider `working` or pending approvals. `dock_windows.go:210-257` runs the idle timer on a 250 ms poll. `hidePanel` restarts the idle clock (`app.go:747,754`), so after an auto-retract the half-tucked orb can become even less noticeable during a long computer session.
- `README.md` (desk-shell) documents the same: contracts `:97-121`; state table `:157-164`; privacy “Balloons report counts only” `:314-319`; files `:321-349`.

## 4. `idupi-server/web/desk` current behavior

### `app.js` (thin client, 3268 lines)

- Header comment (`:8-16`): “Thin client: the server owns the turns, approvals, attachments and phone notifications. This page renders them and sends the owner's actions.” `WEBVIEW` detection `:15-19`.
- Constants: `STALL_MS = 60 * 1000`, `STALL_TICK_MS = 5000`, reconnect backoff 800–8000 ms (`:32-35`).
- `showNotice` (`:246-256`): an **in-panel** transient text line (4.5 s); it is not an OS notification.
- `updatePresence` (`:429-447`): calls `visualState(...)` from `ui-state.mjs` and sets `appView.dataset.state` plus `presenceTitle.textContent` and tabs’ badge counts. In `index.html`, `presence-title` is `class="sr-only"` (`index.html:47`), so the visible ambient cue is only the water header colors/wave profile (`app.css:173-205`, `water.mjs:5-9`) and the `connection` chip text. `visualState` priority: unavailable → controlling (`computer === true`) → needs-you (approvals or notifications) → working (active turn) → ready (`ui-state.mjs:114-128`).
- `hidePanel` (`:481-495`): the panel's minimize/close buttons post `{type:"hide"}` to the shell in WebView; in a plain browser they only show an in-panel notice. There is no notification action here.
- Notifications rendering (`renderNotifications`, `:1443-1497`): renders the notices feed (“Avisos” tab) from the `notifications` Map; delete/clear actions; no browser notification is created. `replyNotification` / `openNotification` (`:2025-2062`) are panel actions.
- Turns rendering:
  - `bubbleText` (`:2094-2103`): running/queued → live `streamText` or “Pensando…”/“En cola…”; failed → `turn.error` or fallback; cancelled → answer or “Cancelado.”; done → `turn.answer || "(sin respuesta)"`.
  - `stateLabel` / `stateCode` (`:2105-2117`): “En cola”, “Trabajando”, “Error”, “Cancelado”, “Listo”; codes working/error/ok.
  - `renderTurns` (`:2119-2156`), `updateTurnDom` (`:2158-2178`), `applyTurn` (`:2184-2194`): rebuild/update chat bubbles and meta; `touchTurn` resets stall base; `updateStall` (`:2198-2209`) shows “Sin señales del agente (60 s)” after `STALL_MS` without `turn_delta`. **Steps (`turn.steps`) are never rendered** in the web panel; only the deltas streamed in `streamText` and the final answer.
  - `cancelTurn` (`:2211-2217`): POSTs cancel.
- Snapshot / events:
  - `applySnapshot` (`:2617-2666`): clears/loads `notifications`, `turns` (from `recentTurns` + `activeTurn`), `approvals`, `computer`, etc.; calls all renderers; `sendPanelReady()` sends the `ready` handshake to the shell.
  - `handleEvent` (`:2668-2741`): `snapshot` → apply; `turn` → `applyTurn`; `turn_delta` → appends `streamText`, touches the turn, updates DOM + presence; `turn_finished` → deletes live text, `applyTurn(resetLive)`, `updateStall`; `approval`/`approval_resolved`; `notification`/`notification_removed` → update `notifications` Map + `renderNotifications`; `updates`; `terminals`; `trust`; `computer` → updates `computer`, `renderComputer()`. No `turn_activity` / step event handling exists.
  - `runStream` (`:2790-2846`): `fetch("/api/v1/desk/stream")` with bearer token and AbortController; parses SSE blocks; `scheduleReconnect` (`:2848-2858`). `startStream` (`:2783-2788`).
  - `sendMessage` (`:2949-2991`): POST `/api/v1/desk/turns` `{text, attachmentIds, projectId}`; applies the returned queued/turn body.
  - `visibilitychange` (`:3215-3217`): when the page becomes visible and has a token, calls `startStream()`. There is no `stopStream` on hidden; if the hidden WebView keeps running, it may keep receiving events, but it has no way to surface them outside the hidden window. On stream reconnect a fresh `snapshot` is applied.
  - `setInterval(tickPanel, STALL_TICK_MS)` (`:3229`): re-evaluates stall labels and trust expiry.
- **No** occurrences of `new Notification`, `Notification(`, `document.title =`, `Audio`, or sound playback in `web/desk` (grep verified).
- Web page CSP is `default-src 'none'` with `connect-src 'self'` (`desk-web-routes.mjs:21-31`), and the page is served loopback-only (`:76-84`).

### `ui-state.mjs`, `index.html`, `app.css`, `water.mjs`

- `visualState` (`ui-state.mjs:114-128`) is the single ambient state decision: `unavailable` → `controlling` → `needs-you` (approvals OR notifications length > 0) → `working` → `ready`. Note “needs-you” here means notifications exist, not only approvals; approvals/notices badge counts appear on tabs (`updatePresence` `:439-440`).
- `index.html`: frameless layout; `presence-title` is `sr-only` (`:47`); `connection` chip (`:48`); tabs include “Avisos” with `notices-badge` (`:76-81`); `computer` banner (`:84-87`); notices panel (`:116-122`).
- `app.css` `[data-state=...]` rules (`:173-205`) only recolor wave/accent variables; `.bubble.pending`/`.failed` only change text color/border (`:576-579`). No toast/OS surface.
- `water.mjs`: state profiles differ only in wave amplitude/speed/level (`:5-9`).

## 5. Phone bubble / notification current behavior

### Turn flow in the bubble

- `PhoneBubbleOverlay.startCollecting` (`PhoneBubbleOverlay.kt:2022-2046`): combines `controller.state` and `approvals.pending`; stores previous phase, updates `chatState`/`approvalUi`, calls `applyTurnPanel(previousPhase, state)`, renders, handles voice output.
- `BubbleChatController` (`BubbleChatController.kt`):
  - `BubbleChatPhase { IDLE, SENDING, RUNNING, DONE, FAILED }` (`:46`); `BubbleChatState` has `messages`, `phase`, `canRetry`, `lastRequest`, `projectPrompt` (`:66-80`); `statusLine()` returns `"Pensando."` while busy (`:77-79,1049`).
  - `send()` (`:145-167`) starts a turn; `start()` (`:232-279`) appends the OWNER message, sets phase `SENDING`; `follow()` (`:519-555`) applies the first turn snapshot then loops `getPhoneAgentTurn(current.id, pollWaitSeconds)` while active (`DEFAULT_POLL_WAIT_SECONDS = 25`, max 30 on the route; `:1075`, `phone-agent-routes.mjs:32-33`).
  - `apply()` (`:563-646`): appends new STEP messages (skipping server step kind `answer`), adds terminal ERROR for failed/cancelled, appends final ANSWER when done; maps status to `RUNNING` / `DONE` / `FAILED`; keeps `canRetry` on failure.
  - `close()` (`:180-188`) cancels the long poll (server turn keeps running) and sets phase IDLE if busy; `resume()` (`:218-230`) reattaches to `lastTurn` if still active. `expand()` of the panel calls `controller.resume()` (`PhoneBubbleOverlay.kt:4188`).
- `BubbleTurnPanel` (`BubbleTurnPanel.kt:19-42`):
  - `onPhaseChange(previous, current, mode)`: `started = isBusy(current) && !isBusy(previous)` → if expanded, `COLLAPSE`. `finished = isBusy(previous) && (current == DONE || current == FAILED)` → if collapsed, `EXPAND`.
  - `WORKING_DESCRIPTION = "IDUPI está trabajando en tu pedido"` (`:22`).
  - Comment: the expanded panel would cover the screen the agent reads, so it collapses as soon as the turn starts and reopens when the turn ends with an answer or failure so the owner reads it without tapping. Tapping the circle during the turn still opens it; the collapse only fires on the busy transition. A manual Minimizar leaves the phase at IDLE and never reopens anything.
- `PhoneBubbleOverlay.applyTurnPanel` (`:4298-4304`) maps COLLAPSE → `collapseForTurn()`, EXPAND → `expand()`.
  - `collapseForTurn` (`:4313-4316`) calls `collapse(keepFollowing = true, endSession = false)`: the circle remains and the long poll continues, so the answer can reopen it.
  - `collapse(...)` (`:4196-4259`): manual minimizar (`keepFollowing=false`, default `endSession=true`) calls `controller.close()` for typed turns unless still busy dictated (`:4229-4231`), so a manually minimized typed turn stops following and will not auto-expand. `collapse` schedules the idle dock (`:4253`).
- `renderPill` (`:4553-4589`): `working = chatState.isBusy`; badge visibility from approval state; suggestion dot count; on count increase `pillLiquid?.splash(0.56f)`; `pillLiquid?.setActivity(count > 0, working)`; mark tinted `style.primary` while working; `pill.contentDescription = WORKING_DESCRIPTION` while working, else `OPEN_DESCRIPTION`.
- `renderPanel` (`:4591-4671`): renders messages by role (OWNER bold, STEP secondary, ANSWER selectable with speaker button, ERROR error color), scrolls to bottom; shows `statusLine` (“Pensando.”) while busy; retry button; send disabled/alpha while busy; approval banner when waiting (`approvalUi.waitingForApproval`); voice/confirm/project prompt.
- `buildApprovalBanner` (`:2398-2426`): “Esperando tu aprobación” + “Ver en Alertas” button, warning fill.
- `buildStatusLine` (`:2591-2601`); `buildAgentIndicator` (`:2607-2620`) shows shared `"<model> · <effort> · <terminal>"`.
- Bubble dock: `BubbleDock.shouldDock` (`BubbleOverlayModel.kt:303-316`) is the same idle rule as the PC (`!dragging && !expanded && idle >= 2500 ms`); it also does not exempt a busy turn. `PhoneBubbleOverlay.scheduleDock` (`:4414-4436`) mirrors the PC timer.
- `PhoneBubbleOverlay.offerAlertAnswer` (`:553-580`): if the bubble is visible, expands to show an alert interaction's finished turn/result; comment says returning false runs the notification fallback when the bubble is unavailable.

### Phone notification code (alerts, approvals, service)

- `InboxAlertHost` / `InboxAlertPolicy`: alert items ready for the bubble; `InboxAlertHost` tracks `bubbleRoutingActive` / `windowVisible` (`InboxAlertHost.kt:26-53`) and pending rows. `PhoneBubbleOverlay.onAlertsAvailableNow` (`:701-736`): when a new alert row arrives while the bubble is visible and collapsed, `presentCue(chipText)`; cue count drives dot/badge. `presentCue` (`:785-824`): un-docks, `playWiggle()` (haptic + 400 ms 2.5° wiggle, `:1006-1030`), shows a 3 s chip, updates badge; `renderPill` splashes when cue count grows.
- Approvals on phone: `ApprovalNotifier` (`ApprovalNotifier.kt:23-131`) posts a high-priority notification on channel `idupi_approvals` (`IMPORTANCE_HIGH`, water-drop sound channel), title/description from `ApprovalNotificationText`, actions Aprobar/Rechazar (with `setAuthenticationRequired` on API 31+), tap opens Ajustes pending approvals. When the bubble routing is active, `PhoneBubbleOverlay` also shows the approval banner/badge and expands for a routed approval (`:3439`, `BubbleApprovalState.kt:26`). The voice approval loop falls back to this notification when the bubble cannot handle the approval (`postApprovalNotification`, `PhoneBubbleOverlay.kt:3596-3600`).
- `IduPiForegroundService` (`IduPiForegroundService.kt:135-168`): only a low-importance ongoing notification (“IDUPI: Procesando en Segundo Plano”) for background execution; it is not used for turn status/progress.
- **No Android system notification exists for ordinary turn completion**: verifier search found no notifier tied to `BubbleChatPhase.DONE`/`PhoneAgentTurn` outside the bubble/overlay controller. The phone's “turn notification” is the in-bubble auto-expand + live steps + working pill cue.
- Phone route/long-poll wiring: `phone-agent-routes.mjs` (`DEFAULT_TURN_WAIT_SECONDS=25`, max 30, `pollMarker` = `updatedAt|status|steps.length`, `waitForTurn` responds when marker changes or wait expires, `:119-122,565-623`); `phone-agent-turns.mjs` store notifies on create/update/addStep/touchActivity/cancel (`:204-212,334,402,419,453,472`).
- `idupi-phone.mjs` `runDeskAsk` (`:2520-2553`) is the CLI path where the phone agent forwards a request to the desk (`POST /api/v1/desk/turns` with `relayedFrom: "phone"`) and long-polls `GET /api/v1/desk/turns/{id}?wait=...`; it blocks the phone agent until the desk turn finishes. That flow does not add a PC notification either.

## 6. Side-by-side parity matrix

| Moment | Phone (current) | PC (current) | Gap / reason |
|---|---|---|---|
| Turn starts / runs | Expanded panel collapses automatically (`BubbleTurnPanel` COLLAPSE, keeps poll). Collapsed pill: working liquid, primary mark, contentDescription. Panel if opened: “Pensando.” status line, live STEP rows, “Trabajando” phase. | Panel is **not** collapsed by a normal turn. Bubble turns `bubbleWorking` (fuller fill, faster waves, light ring) from `turn` SSE. Tray tip unchanged (does not say working). Panel chat shows “Trabajando” meta + streamed deltas; `turn_delta` not parsed by shell. | PC has only a subtle liquid state; shell doesn't know about deltas; panel doesn't get step events; PC panel not auto-collapsed for normal turns (by design R10 only computer-use). |
| Agent writes / step output | Long-poll returns step records; `apply()` appends STEP messages live; final answer appended. | Server publishes `turn_delta` (model text) only; **`onStep`/`onActivity` are not published on SSE**. Panel (if visible) appends deltas; `updateStall` shows “Sin señales del agente (60 s)” after 60 s with no delta even if tools are active. Shell ignores deltas. | No PC live cue when hidden; false-stall bug on tool-heavy turns; steps not rendered in web panel. |
| Turn finishes while panel/circle collapsed | `BubbleTurnPanel` EXPAND on busy→DONE/FAILED; panel opens with answer/error; steps visible. | If shell auto-retracted for a computer session: reopens 1.5 s later (only if shell hid it and no owner override). Otherwise: **silent** — working ring returns to ready; no badge, no balloon, no tray text, no unread count. `turn_finished` status not parsed beyond `Working=false`. | No completion popup/indicator; no outcome distinction; no unread/badge; auto-reopen limited to retract case. |
| Owner manually minimizes during turn | Typed request: `controller.close()` stops poll; no auto-expand (by design); answer is not surfaced until reopened. Dictated request in flight: keeps following and can reopen (`collapse` `:4225-4231`). | Manual hide sets `override`; retract will not reopen. No follow-up notification at finish either. | Both respect manual hide; PC lacks even the passive “result ready” cue. |
| Computer-use turn | Phone: panel collapses for all turns anyway; long-poll continues. | `computer {active:true}` → R10 hides panel with cell-close; first screenshot waits 600 ms so panel is gone. On `turn_finished`/`computer false` → panel reopens after 1.5 s (if retracted, no override). | Works as designed; panel is hidden during these turns. Orphan risk if `computer` frame lost is covered by `turnFinished` safety net (`retract.go:112-119`, `app.go:354-356`). |
| Inbox/phone notification arrives | `InboxAlertHost` offers row → bubble cue (wiggle + haptic + chip + splash + badge); system notifications managed separately; `ApprovalNotifier` high-priority for approvals. | `notification` SSE only when panel hidden → `bumpUnread`/`setUnread` → bubble badge + tray tip “N sin leer”. No splash, no balloon, no auto-show. While panel visible → ignored (feed on screen). Approval → splash + forced badge ≥1, no balloon/popup. | PC lacks popup/splash for notices; content only visible after opening panel. |
| Native OS surface | Android notification shade/heads-up (approvals/alerts), plus bubble overlay. | Tray icon tooltip/menu; tray `balloon()` exists but is used only for uploaded-file counts. Panel is frameless tool window (no taskbar/title). | `balloon` and its click→open handler already exist and are unused for turns. |
| Shell restart / SSE reconnect mid-turn | Phone long-poll resumes; `resume()` reattaches to `lastTurn`. | `snapshot.activeTurn` is not hydrated into `working`; `snapshot.notifications` not hydrated into badge. `syncDeskSignals` only approvals/trust; `syncTheme`. Working can read false until next `turn`/`turn_finished`. | Live-status can be wrong after reconnect; should hydrate from snapshot. |

## 7. Root-cause list (exact)

1. **No notification classification for turn outcomes.** `desk-shell/sse.go:83-129` only recognizes “notification/inbox”-named frames or unread counters; `turn_finished` carries none, so `runSSE` never bumps `unread` and never calls any popup. (`app.go:1028-1041`.)
2. **Turn signal loses the outcome.** `desk-shell/signals.go:49-90` collapses `queued|running|done|failed|cancelled` into `Working bool`. `app.go:351-409` only flips `working`; done vs failed vs cancelled cannot be shown or announced.
3. **No popup is invoked for turns / notices / approvals.** `tray_windows.go:151-165` exposes `balloon`; only `app.go:1118-1137` (`notifyUpload`) calls it. Nothing calls it for `turn_finished`, `notification`, `approval`, or connection changes.
4. **No unread/badge or tray text for finished turns.** `unread` is touched only in the notification path (`app.go:270-329,1037-1040`); `trayTip` (`tray_windows.go:116-135`) lists controlling, unread and server state only. `bubbleOptionsLocked` (`app.go:543-582`) has no finished/pending-result concept.
5. **Agent output (`turn_delta`) is invisible to the shell.** `runSSE` doesn't inspect the event; only `classifyDeskSignal` kinds are handled. The hidden WebView gets deltas if running, but `web/desk/app.js` has no OS notification API/title/sound path and the page→shell message vocabulary is closed (`panel_glass.go:197-215`).
6. **Desktop SSE omits live step/liveness frames.** `desk-routes.mjs:777-790` only calls store methods in `onActivity`/`onStep`; `turn` is published only at `running` (`:757-758`). The phone's long-poll sees steps because `store.addStep` notifies and `pollMarker` includes `steps.length` (`phone-agent-routes.mjs:119-122`). This causes the web panel's 60 s false stall on tool-only stretches and prevents PC live step status.
7. **Snapshot hydration for live status is missing.** `runSSE` handles `snapshot` only for boot id, theme and `computer.active` (`app.go:1006-1022`); `snapshot.activeTurn` (present in `snapshotPayload`, `desk-routes.mjs:1001`) is ignored, so shell restart/reconnect loses `working`; `snapshot.notifications` is likewise ignored for badge.
8. **Auto-retract is tied to computer sessions, not turns.** `desk-computer.mjs:1021-1027` activates on the first computer action (after grant or with trust; `:1179-1205`); `retract.go` hides only then. Reopen requires that the shell hid it and the owner didn't toggle (`retract.go:97-156,289-314`). If the panel was closed by the owner or the turn never used the computer, finish is silent.
9. **Ambient PC cues are intentionally subtle.** The panel is a frameless tool window with no taskbar entry (`panel.go:207-258`, `WS_EX_TOOLWINDOW`); the working state is only water waves/colors (`app.css:173-205`, `water.mjs:5-9`) and the panel's `presence-title` is `sr-only` (`index.html:47`). The bubble itself has no text; working is just a fuller/faster liquid. After the panel closes, the bubble docks half off-screen after 2.5 s (`dock.go:94-95`, `dock_windows.go:210-257`). The phone has the same dock rule (`BubbleOverlayModel.kt:303-316`), but its auto-expand on finish re-surfaces the result; the PC doesn't.

## 8. Proposed low-risk dynamic PC notification / live-status design

### Principles

- **Match the phone's mental model, not its pixels**: phone = “working is visible in the orb; finished result re-surfaces without a tap; alerts/approvals wiggle and badge”. PC = bubble liquid + tray tooltip already exist; add explicit state + one native cue when the panel is not visible; never steal focus on finish for a manually closed panel.
- **Shell owns OS signaling.** It already consumes the same SSE stream independently of the WebView. Do not add a page→shell notification message category; keep `panel_glass.go` vocabulary closed. Do not use browser Notification APIs (hidden WebView, CSP, unreliable permissions). Do not add a new toast window in phase 1 (higher Win32/style/position risk); reuse the existing tray `balloon()` (click already opens the panel) + bubble badge + tray tooltip.
- **Reuse existing signal parsing** with pure, testable functions. Keep privacy rules: logs/balloons carry kinds/counts only; never prompt/answer/step text or filenames in OS toasts. Full content stays inside the panel.
- **No persistence of result content.** `state.go` stays geometry-only.

### State machine additions (shell)

In `desk-shell/signals.go` / `app.go`:

- Extend `deskSignal` with turn metadata for `turn` / `turn_finished`: `Status string` (`queued|running|done|failed|cancelled`) and optionally `TurnID string`. `Working` remains `status == "running"`. Add a pure classifier/helper for snapshot hydration: `snapshot.activeTurn` (if its `status == "running"`) → same working signal; optionally `snapshot.notifications` length for initial badge when hidden.
- Add activity detection in `runSSE`: `frame.Event == "turn_delta"` (and later `turn_activity`/step `turn` frames) → `a.noteTurnActivity()`; do not keep the text. No new notification semantics per delta.
- Add fields to `app` (under `uiMu`):
  - `resultPending bool` — a terminal done/failed turn finished while the panel was not visible and the owner hasn't seen it yet;
  - `resultOutcome string` / `resultTurnID string` — `done|failed`, dedupe id;
  - `lastActivity time.Time` and `lastPulse time.Time` — for throttled splash/tray status;
  - optionally `pendingBalloonGen int` or timer generation to cancel a scheduled balloon if the panel becomes visible.
- Pure decision helper (`shouldAnnounceTurnFinish(outcome, panelVisible, autoReopenPending)`) so it's unit-testable: announce only for `done`/`failed`; never `cancelled` (supersede/cancel); never when panel is visible; defer/suppress when retract will reopen.

In `app.go`:

- `applyDeskSignal`: when a turn transitions from working/active to non-working:
  - `done` → `resultPending = true`, `resultOutcome = "done"`; `requestRedraw()`, `updateTrayTip()`;
  - `failed` → `resultPending = true`, `resultOutcome = "failed"`; `requestRedraw()`, `updateTrayTip()`;
  - `cancelled` → no pending change/announcement (new turn supersede or user cancel).
  - Keep `retract.turnFinished()` safety net exactly where it is (`app.go:354-356`).
  - Hydrate `working` from `snapshot.activeTurn` in `runSSE` (fixes restart/reconnect live status).
- `bubbleOptionsLocked`: badge calculation becomes `badge := a.unread; if badge == 0 && a.resultPending { badge = 1 }` (or max with 1); keep approvals forcing ≥1. No renderer change needed — badge is already drawn from `Unread`.
- `trayTip`: add working / result text:
  - while working: `" · trabajando en tu pedido"`;
  - when resultPending: `" · respuesta lista"` (done) or `" · pedido con error"` (failed);
  - keep controlling / unread / server states; maybe prioritise controlling as today.
- `showPanel`: clear `resultPending` alongside `setUnread(0)` (`:718,729`), bump `pendingBalloonGen` to cancel a queued balloon, update tray tip.
- `hidePanel`: unchanged.
- `noteTurnActivity`: update `lastActivity`; if panel hidden and the turn is working, optionally call `sprite.splash(0.45)` at most once per ~4–5 s (so “the agent writes something” reads as a gentle ripple, not constant noise). Do not log content.
- `notifyTurnFinished` timing:
  - On finish while panel is hidden: start a short grace timer ≈ 1.8 s (slightly longer than `retractDebounce = 1.5 s`). If the panel is still not visible when it fires, and `resultPending` is still set and turn id still matches → call `a.balloon("IDUPI Desk", copy, flags)`.
  - If the existing retract reopen fires (panel visible), `showPanel` clears `resultPending` and the balloon is suppressed — the panel itself is the phone-style “expand” notification. No duplicate cue.
  - Copy examples (neutral Spanish, generic, no content): done: `"Tu pedido terminó. Toca para ver la respuesta."`; failed: `"El pedido no se pudo completar. Toca para ver el detalle."`; optional notices: `"Tienes un aviso nuevo."`; approval: `"IDUPI necesita tu aprobación."` Title `"IDUPI Desk"`. Flags `niifInfo` / `niifWarning`.
  - Click already handled by `ninBalloonUserClick` → `showPanel()` (`tray_windows.go:260-263`); opening clears pending badge.
- In `runSSE` notification branch (`:1028-1041`): when a new notification bumps unread while the panel is hidden, add a throttled `sprite.splash(0.6)` (matching approval splash) and optionally the generic balloon gated by the same “panel hidden + not auto-reopened” logic. For `approval` new IDs, `applyDeskSignal` already splashes; optional generic warning balloon is valuable during auto-retracted computer sessions (the panel is hidden when the agent pauses for approval). Ensure clicking the approval balloon shows the inline approval card — note the page restores its last active tab; if the last tab wasn't Chat, consider a tiny page message or accept the panel opening and user tapping Chat. (Adding a page→shell message is not needed; a shell→page message is optional and separate.)

In `tray_windows.go`:

- Keep `balloon` implementation; optionally factor copy helpers next to `trayTip`. Update `trayTip` for working/result. Nothing else required; the click path exists.

In `panel.go` / `state.go`:

- No changes required for P0. Keep hidden WebView + `show`/`hide` behavior. (Optional later: a non-activating reopen variant if foreground stealing by the existing retract reopen is undesirable; that is an existing behavior, not part of the notification gap.)

### Live-status on the desk server (optional P1, small and additive)

In `idupi-server/lib/desk-routes.mjs` `runTurnJob`:

- `onStep` (`:784-790`): after `store.addStep(id, step)`, publish a lightweight update so the PC gets the same live step progression the phone's long-poll gets. Either `publish("turn", { turn: store.get(id) })` (bounded by store step cap; the web client's `applyTurn` is idempotent and would update DOM) or a new `turn_step` `{turnId, step:{kind, summary, at}}`. Choose one; keep summary privacy identical to phone-visible steps (existing `onStep` summaries already drop args).
- `onActivity` (`:777-783`): publish a throttled (e.g. max 1/s, matching `ACTIVITY_THROTTLE_MS`) `turn_activity { turnId }` and have both web desk and shell treat it as liveness (reset the 60 s stall / update tray “last active” without content). `store.touchActivity` already throttles persistence; add a local timestamp check in the route so chunks don't flood SSE.
- `beginTurn`/`cancelTurn` need no new events; `turn_finished` already carries `turn.status` and even `error` (shell should read only status, never log/display raw error in a balloon).
- Tests in `test/desk-routes.test.mjs`: assert `turn`/step or `turn_activity` frame on step/activity and that no notification frames are emitted for turn events unless desired.

### Web panel live-status polish (P2, no OS API)

In `idupi-server/web/desk/app.js`:

- Handle new `turn_activity` → `touchTurn(turnId)` + `updateStall()`; handle step `turn` updates (or `turn_step`) so `updateStall` no longer reports “Sin señales del agente (60 s)” while tools are running. Keep the stall rule for truly silent turns.
- Optionally render the latest step summary in the pending assistant bubble/meta (matching the phone's STEP rows) so the panel's live state is explicit while open. Reuse `stateLabel`/`stateCode`.
- `updatePresence`/`visualState` already emits a `working` data-state; consider making the working/“needs you” presence text visible (remove `sr-only` usage or add a small status chip) now that its input is accurate. No change to `hidePanel` or page→shell contract.
- Do not add browser notifications/sounds; the shell handles OS cues.

### Phone ↔ PC behavior mapping after the change

| Phone | PC target |
|---|---|
| Busy: collapsed working pill + `Pensando.` + live steps | Bubble working liquid + tray tip “trabajando en tu pedido”; panel shows accurate “Trabajando” with live step/activity (P1/P2); optional throttled bubble splash on output. |
| Finish while collapsed: auto-expand panel with answer/error | If shell auto-retracted (computer session): existing 1.5 s reopen. Otherwise: generic tray balloon (done/failed) if panel hidden, click opens panel; bubble badge ≥1 and tray tip “respuesta lista”/“pedido con error”; opening clears badge. `showPanel` remains the single clear point. |
| New alert cue: wiggle + haptic + chip + badge | Existing unread badge; add splash on new notice + optional generic balloon; content stays in “Avisos”. |
| Approval: high-priority notification + bubble banner/badge | Existing splash + forced badge; optional generic warning balloon when panel hidden; click opens panel (approval inline card). |
| Manual minimize during typed turn: stops following; no auto-expand | Manual close sets `override`; never force reopen; still shows passive finish cue (badge + balloon) while hidden. |

### Edge cases / suppression rules

- Panel visible at finish → no balloon, no pending badge; panel already shows “Listo”/“Error”.
- Turn superseded by a new request or user-cancelled → `turn_finished` has `status: "cancelled"`; never balloon and do not set `resultPending`; a new `turn` running clears any prior pending result state? (Decide: a new turn's start may leave a previous unseen result pending? Simpler: clear `resultPending` when a new turn starts and log nothing; the panel will show history.) Prefer clearing to avoid stale “respuesta lista”.
- Computer-use turn: hide → finish → retract reopen at 1.5 s; the balloon grace window (≈1.8 s) sees the panel visible and suppresses the balloon. If the user had manually hidden/toggled during the session, `override` suppresses reopen and the balloon becomes the fallback cue (because panel is hidden) — verify the owner's manual close should still get passive cue; yes, only auto-reopen is suppressed.
- Shell restart/reconnect: hydrate `working` from `snapshot.activeTurn`; if no active turn and the shell restarted, do not reconstruct pending results. Optionally set initial unread from `snapshot.notifications.length` only if the panel is hidden (or leave 0 to avoid surprise; document choice).
- Windows notifications disabled/Focus Assist: balloon suppressed by OS; badge + tray tooltip still update. No retry loops; one balloon attempt per outcome.
- Multiple balloons: throttle to at most one turn balloon per turn id; don't balloon while another balloon just fired within a couple seconds (optional small cooldown).
- Privacy: never include prompt/answer/step text/file names/app names in balloons/tray tip; only fixed copy and counts (consistent with `README.md:314-319` and `docs/desk.md:277-283`).

### Test plan (when implemented)

- Go pure tests: `signals_test.go` add `turn`/`turn_finished` statuses (queued/running/done/failed/cancelled) and `snapshot.activeTurn` hydration; `sse_test.go` verify `turn_delta`/`turn`/`turn_finished` do not classify as notification; new pure announcement/outcome decision table test; `bubble_options_test.go` badge with `resultPending` + approvals; `retract_test.go` ensure auto-reopen still applies and owner override unchanged.
- Server node tests: `desk-routes.test.mjs` new assertions for `turn`/`turn_activity` frames on step/activity; existing SSE tests remain green; verify no notification frame for turns.
- Web tests (node): `desk-ui-state.test.mjs` if `visualState` changes; any new pure helper for steps/stall.
- Manual live check: panel closed → run a non-computer turn → working ring + tray tip; finish → balloon within ~2 s, badge 1, tray “respuesta lista”; click balloon → panel opens, badge clears; repeat with failed turn (warning copy) and cancelled/superseded turn (no balloon); computer-use turn with open panel → hide, reopen ~1.5 s after finish, no duplicate balloon; manual hide during turn → no forced reopen, balloon appears; restart shell mid-turn → working state restored from snapshot.

## 9. Explicit non-goals / alternatives considered

- **Browser Notification API in the page**: hidden WebView, CSP `default-src 'none'`, no permission UX in frameless window, and content would depend on the hidden page being alive. Rejected; shell SSE is authoritative and already running.
- **Custom Win32 toast window**: duplicates bubble/tray layering, DPI/dock/focus life; higher risk than existing tray balloon. Not needed; tray `balloon` already exists and click-opens-panel.
- **Putting answer text or error text in the balloon**: violates the existing privacy stance (logs and balloons carry kinds/counts only; `README.md:314-319`). Keep generic copy; full content stays in panel.
- **Changing R10 to hide the panel on every turn**: R10 was a deliberate owner decision “never for turns that do not use the screen” (`odd/tasks/desk-phone-round2.md:81-86`); collapsing the panel during normal chat turns would disrupt watching live answers and change the owner-approved UX. Keep R10; add finish cue instead.
- **Auto-reopening a panel the owner manually closed**: phone also does not reopen after manual Minimizar for typed turns (`BubbleTurnPanel` / `collapse` `:4225-4231`); PC respects `override` (`retract.go:121-140`). Use passive balloon+badge instead.
- **Persisting result/notification state in `state.go`**: unnecessary and privacy-unfriendly; keep geometry-only.

## 10. Key evidence index

- Server: `idupi-server/lib/desk-routes.mjs:63,188-214,396-410,581-622,743-825,827-915,917-952,996-1010,1012-1056`; `idupi-server/lib/desk-computer.mjs:1021-1034,1107-1128,1140-1205,1301-1315,1631-1653`; `idupi-server/lib/desk-agent.mjs:476-487,626-646,762-861`; `idupi-server/lib/opencode-turn.mjs:334-479`; `idupi-server/lib/phone-agent-routes.mjs:32-33,119-122,565-623`; `idupi-server/lib/phone-agent-turns.mjs:204-212,315-330,369-455,457-474`; `idupi-server/docs/desk.md:34,255-273,277-283`; `idupi-server/bin/idupi-phone.mjs:2520-2553`.
- Desk shell: `desk-shell/app.go:16-33,56-102,270-329,349-409,419-443,507-582,660-763,995-1075,1118-1137`; `desk-shell/sse.go:27-34,83-153,199-249`; `desk-shell/signals.go:29-90`; `desk-shell/retract.go:8-21,66-156,220-314`; `desk-shell/panel.go:24-53,93-202,166-181,407-466,674-734,767-861`; `desk-shell/state.go:10-34,60-145`; `desk-shell/tray_windows.go:116-165,193-239,241-279`; `desk-shell/panel_glass.go:197-215`; `desk-shell/dock.go:90-95`; `desk-shell/dock_windows.go:210-257`; `desk-shell/animation.go:289-315`; `desk-shell/sprite.go:56-83,290-298,411-451`; `desk-shell/liquid.go:17-88,171-185`; `desk-shell/README.md:97-121,157-164,314-319`.
- Web desk: `web/desk/app.js:8-35,246-256,429-447,481-495,1443-1497,2036-2076,2086-2217,2601-2860,2949-2991,3215-3229`; `web/desk/ui-state.mjs:105-142`; `web/desk/index.html:32-48,76-88,116-122`; `web/desk/app.css:173-205,576-579`; `web/desk/water.mjs:5-9`; `lib/desk-web-routes.mjs:21-31,76-84`.
- Phone: `PhoneBubbleOverlay.kt:553-580,688-824,925-1030,2279-2426,2591-2620,4144-4259,4288-4316,4400-4445,4544-4671`; `BubbleTurnPanel.kt:19-42`; `BubbleChatController.kt:40-80,144-279,519-646,1049-1079`; `BubbleOverlayModel.kt:303-316`; `BubbleApprovalState.kt:1-26`; `ApprovalNotifier.kt:23-153`; `InboxAlertHost.kt:16-53`; `InboxAlertPolicy.kt:41-186`; `IduPiForegroundService.kt:135-168`; `BubbleChatState`/`BubbleChatPhase` references as listed above.
- Observed local shell log (read-only, counts only): `%AppData%\IDUPI\desk-shell.log` had 19 `desk: turno en curso`, 18 `desk: turno terminado`, 5 `panel: se guarda mientras el agente usa la pantalla`, 5 `panel: vuelve al terminar el control de la PC`, 89 `notificación: sin leer N`. Confirms auto-retract/reopen happens only for computer-use turns and finishes otherwise produce no notification log/popup path.

{"memory_candidates":[{"title":"Desk turns have no PC notification path","type":"discovery","content":"PC desk shell only drives bubble liquid for turn signals (signals.go collapses turn_finished to Working bool); no unread bump, balloon, badge, or tray text for done/failed/cancelled. balloon() is only called for upload results in app.go notifyUpload. web/desk has no Notification API/title/sound; panel_glass.go page-to-shell vocabulary only ready/hide/drag/maximize. Phone contrast: BubbleTurnPanel collapses expanded panel on busy and auto-expands on DONE/FAILED; long-poll streams steps; alerts wiggle+haptic, approvals post ApprovalNotifier."},{"title":"Desk panel auto-retract is computer-session only; desk SSE lacks step/activity frames","type":"discovery","content":"desk-shell retract.go hides panel only on computer {active:true} from desk-computer.mjs (first computer action) and reopens 1.5s after inactive/turn end only if shell hid it and owner didn't override; normal turns never hide it. desk-routes.mjs runTurnJob publishes turn only at running start, turn_delta on text, turn_finished terminal; onStep/onActivity only touch the store, so SSE lacks live steps/activity (phone long-poll pollMarker includes steps.length). Web panel therefore shows false 'Sin señales del agente (60 s)' on tool-heavy turns and records no web live status. Also desk-shell runSSE ignores snapshot.activeTurn, so working state is lost on restart/reconnect until next turn event."},{"title":"Low-risk PC turn notification design: reuse tray balloon + badge + snapshot hydration","type":"decision","content":"Proposed design: extend deskSignal with turn status (queued/running/done/failed/cancelled), hydrate working from snapshot.activeTurn, treat turn_delta/turn_activity as throttled activity (optional splash), set resultPending on done/failed when panel hidden, show generic existing tray balloon after ~1.8s grace unless retract reopened the panel (suppress duplicates), show badge >=1 and tray tip working/result states, clear pending+unread in showPanel. No prompt/answer content in balloons, no state.go persistence, no browser Notification API/custom toast window; server P1 optionally publishes step/activity frames for PC live steps."}]}
