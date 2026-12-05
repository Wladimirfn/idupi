# Task G4 — IDUPI Desk: a PC bubble assistant powered by the PC agent

Owner (2026-12-05, verbatim intent): "que use el agente del PC, que lleguen notificaciones del teléfono, pedirle haz esto en mi teléfono, pueda hacer manipulación de mi computador, usar la shell de mi computador. Ejemplo decirle abre mi proyecto X con la terminal, o pasarle textos, archivos, imágenes y poderlas trabajar. Un dot básicamente en PC más vitaminado."

Architecture (decided by the orchestrator): all logic in idupi-server + a web UI it serves; a tiny native Go window (WebView2) gives the floating always-on-top bubble. Two parts, possibly two workers:

## G4a — Server "desk" API + web UI (idupi-server)
Explore first: lib/phone-agent.mjs (Claude CLI spawn, `--permission-mode dontAsk`, allowedTools = idupi-phone only), phone-agent-turns.mjs (turn store with lastActivityAt/activity), phone-agent-routes.mjs, inbox-store.mjs / inbox-routes.mjs, pty-manager.mjs / pty-routes.mjs, project-files.mjs, the PendingUiRequestRegistry used by opencode-sidecar.mjs, auth (server-auth / token), web/terminal (existing served web page pattern).
1. Desk turns: `POST /api/v1/desk/turns` (text + optional attachment ids) → a PC agent turn with a DESK profile, distinct from the phone profile (never loosen the phone profile):
   - Working dir: a desk workspace folder under the server data dir (attachments land there), or a project path when the owner names a project.
   - Tools: pre-approved = read-only file tools, the idupi-phone CLI (so "haz esto en mi teléfono" works through the existing phone bridge), and a new `idupi-desk` helper CLI for: open project terminal (creates a PTY in the project with the chosen agent and opens it on the PC — reuse the G1 agent table if present, else a minimal one), open a file/folder/URL with the default app, copy to clipboard. Any other Bash/Edit/Write is allowed but requires approval: relay the CLI's permission request to the UI as a pending UI request (Aprobar / Rechazar), unless the owner enabled "Modo confianza" for this desk session (expires after 2 h or on server restart). If the Claude CLI cannot relay permission prompts in this mode, implement approval by running the turn with only the pre-approved tools plus a `idupi-desk run "<cmd>"` helper whose execution waits for UI approval; document the choice.
   - Same liveness model as phone turns (activity / lastActivityAt, 60 s stall, 10 min cap) and streaming of partial text.
2. `GET /api/v1/desk/stream` (SSE): turn deltas, turn done, approval requests, and NEW phone notifications that passed the inbox filter (from inbox-store: important/open items only; payload = app label, sender/conversation, short text, item id — this is the owner's own UI on localhost, but never write those fields to logs).
3. `POST /api/v1/desk/attachments` (multipart or raw body with filename): store texts/files/images in the desk workspace (size cap 50 MB, sanitized names), return ids; images are passed to the agent as file paths it can read.
4. Actions on a phone notification from the desk: "Responder" (suggested reply → existing inbox reply path), "Abrir en el teléfono", "Pedir al agente" (prefills a turn with the notification as context).
5. Web UI at `/desk` (served by idupi-server, auth like the existing web terminal): compact chat panel in IDUPI's dark/indigo style (match the app tokens), notification feed at top, drop zone for files/images/text, approval cards, "Modo confianza" toggle, project quick-open list. Neutral Spanish copy.
6. Security: bind to localhost or require the token like other routes; desk turns only from the authenticated UI; never log prompts, replies, file names or notification content (kinds/counts/timings only).
7. Tests (node:test): desk profile args never equal the phone profile's, approval flow, attachment sanitizing and caps, SSE notification filter, route auth. Run the FULL server suite.

## G4b — Native floating bubble (Go, WebView2)
Explore idupi-server/screen-helper (Go, Windows APIs already wrapped) for patterns. New small program `idupi-desk` (separate module/dir, e.g. idupi-server/desk-shell):
- Frameless, always-on-top round bubble (IDUPI water-drop identity) that expands into a panel hosting `http://127.0.0.1:<port>/desk` in WebView2 (use github.com/jchv/go-webview2 or webview/webview_go; pick the lighter, document it).
- Global hotkey (default Ctrl+Alt+Space) to toggle; tray icon with Abrir / Ocultar / Salir; remembers position; drag-and-drop of files onto the bubble uploads them via the attachments API; unread badge from the SSE notification stream.
- Auto-start option: start-server.ps1 gains `-Desk` (or a separate script) to launch it; do NOT add it to Windows startup without the owner's explicit toggle.
- Builds with `go build` (no CGO if the chosen lib allows); tests for pure parts (position persistence, hotkey parsing).

## Out of scope now
Voice input on PC; replacing the phone bubble.
