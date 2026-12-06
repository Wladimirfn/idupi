# Desk + phone round 2 (owner feedback 2026-12-06)

## Objective
Fix PC control, simplify agent settings, add a terminal dock with live states,
mirrored notice deletion, project creation, and remove the approvals tab.

## Problem / why
- Desk agent could not open Brave: open-app reads only Get-StartApps; Brave is
  only in App Paths. `key win` is rejected pre-flight and the CLI hides the
  error ("No pude completar la acción en la PC"). Screenshots cover both
  monitors at 1280x360, too small to read.
- Phone bubble is phone-only by construction (phone-agent.mjs allows one
  CLI with no PC route), so "abre Brave en mi computador" is refused.
- "Agente" and "Terminal y «Continuar»" look like the same choice.
- Owner wants: open terminals visible from the desk (side tab outside the
  panel, state lights) and phone, follow a terminal in chat, delete notices
  one/all mirrored phone<->desk, add/create projects, no approvals tab, a
  maximize button, slightly more translucency, fewer filler headings.

## Constraints
- Neutral Spanish UI copy (tú); English code/commits; no AI attribution.
- Privacy: logs carry kinds/counts only (no app names, text, paths).
- Forwarded phone text is untrusted unless it is the owner's direct request.
- Max 3 parallel writers. Full server suite fail=0 before merging server code.
- TDD: off (source: project/session config). Runners: node --test (server),
  go test (desk-shell), :app:testDebugUnitTest via build lock (phone).

## Contract
See scratchpad contract copied to each worktree as .brief/round2-contract.md.

## Tasks
- [ ] R1 PC control (work-1, server): App Paths catalog, modifier-only key
      taps, typed CLI errors, per-monitor screenshot default, phone `desk ask`
      forwarder with provenance wrapping.
- [ ] R2 Server APIs (work-3): PTY state/lastActivityAt + text stream +
      desk `terminals` event; inbox delete one/all; derive turn agent from
      terminalAgentId; POST /api/v1/projects/create.
- [ ] R3 Desk web (design-2): one "Agente de terminal" selector; maximize
      button message; terminal drawer + follow-in-chat; notice delete one/all;
      add/create project; remove Approvals tab (inline approval card in
      chat); remove filler headings; more translucency; "sin uso" copy.
- [ ] R4 Desk shell Go: native tab glued outside the panel's left edge at
      chat height with aggregate light; click expands panel into the drawer;
      maximize/restore.
- [x] R5 Phone: one selector; terminals lights + follow-in-chat view;
      notices delete one/all via server; create project; release APK.
  - [x] R5.1 Agent settings: single "Agente de terminal" selector.
  - [x] R5.2 Terminals: state light + title + relative lastActivityAt.
  - [x] R5.3 Terminals: follow-in-chat view (`/text` SSE + composer).
  - [x] R5.4 Avisos: delete one/all via server; clearAll clears server.
  - [x] R5.5 Projects: "Crear proyecto" via POST /projects/create.
  - [x] R5.6 Unit tests (parsing, SSE text, delete, create, ViewModels).
  - [x] R5.7 Build lock: testDebugUnitTest then assembleRelease.

## Specs (R5 phone, verbatim owner strings)

- S1 Ajustes > Agente: ONE selector labelled "Agente de terminal" bound to
  `agent.terminalAgentId`; the "Agente de los turnos" chips are removed;
  provider/model/effort are grouped under "Modelo del chat"; bubble indicator
  unchanged.
- S2 Terminales list: light per terminal from `state` (working #F59E0B,
  crashed #EF4444, finished #22C55E, idle #9CA3AF) + title + relative
  lastActivityAt; terminals opened from the desk/PC show too (same registry).
- S3 Tap a terminal -> chat-style "follow" view streaming
  `GET /api/v1/pty/{id}/text` (tail/lines/exit, monospace, auto-scroll, exit
  banner) with a composer that sends `text + "\r"` to `/input`; keep an action
  to open the full xterm view as today.
- S4 Avisos: per-notice delete and "Borrar todos" (confirm) via
  `DELETE /api/v1/inbox/{id}` and `DELETE /api/v1/inbox`; the existing
  `clearAllNotices` must also clear the server list; refresh so deletions on
  the desk disappear on the phone (reuse the current refresh/poll).
- S5 Projects: besides "Agregar Ruta", a "Crear proyecto" (name) via
  `POST /api/v1/projects/create`; show 409/400 inline.
- S6 Unit tests for client parsing (state/lastActivityAt/title, text SSE
  events, delete calls, create) and ViewModels; build/test only through the
  build lock, one at a time; no java.exe left after; do not bump versionCode.
- S7 Commit in work units (conventional, explicit paths, no AI attribution);
  never stage local.properties, keystore.properties, *.keystore,
  local-libs/**, .brief/**.

## Acceptance
- "abre Brave" from desk and from phone bubble opens Brave on the PC.
- Terminal opened on phone appears in the desk tab with the right light and
  can be followed in chat; deleting notices on one side clears the other.

## Progress
- 2026-12-06: mapping done (work-1 rpa6, work-3 todk). Doc created.
- 2026-12-06 R5: implemented all sub-tasks. `:app:testDebugUnitTest` ->
  3398 tests, 0 failures; `:app:assembleRelease` -> app-release.apk; no
  java.exe left. versionCode stays 145.

## Log

### L1 (owner request, 2026-12-06, verbatim)
"Your server round 2 is merged (25e9341, suite 1544/0). Task R5 PHONE in the NEW
worktree C:/Users/elmas/AndroidStudioProjects/IDUPI-worktrees/phone-round2
(branch feat/idupi-phone-round2), Kotlin app/** only. Contract:
.brief/round2-contract.md + .brief/round2-server-api.md (your docs). UI copy
neutral Spanish (tú).
1. Agent settings: ONE selector "Agente de terminal" (terminalAgentId); remove
the "Agente de los turnos" chips; provider/model/effort grouped as "Modelo del
chat". Bubble indicator unchanged.
2. Terminals screen: state light per terminal from `state` (working #F59E0B,
crashed #EF4444, finished #22C55E, idle #9CA3AF) + title + relative
lastActivityAt; terminals opened from the desk/PC show too (same registry). Tap
-> a chat-style "follow" view streaming GET /api/v1/pty/{id}/text (tail/lines/
exit, monospace, auto-scroll, exit banner) with a composer that sends text+"\r"
to /input; keep an action to open the full xterm view as today.
3. Avisos: per-notice delete and "Borrar todos" (confirm) via DELETE
/api/v1/inbox/{id} and DELETE /api/v1/inbox; the existing local clearAllNotices
must also clear the server list; refresh so deletions on the desk disappear on
the phone (reuse the current refresh/poll).
4. Projects: besides "Agregar Ruta", a "Crear proyecto" (name) via POST
/api/v1/projects/create; show 409/400 inline.
Tests (unit) for client parsing (state/lastActivityAt/title, text SSE events,
delete calls, create), ViewModels. Build/test only through the build lock, one
at a time: `powershell ... gradle-serial.ps1 -Dir ... -Tasks
":app:testDebugUnitTest"` (report counts), then once with -Tasks
":app:assembleRelease". No java.exe left after. Do not bump versionCode. Never
stage local.properties, keystore.properties, *.keystore, local-libs/**,
.brief/**. Commit in work units (conventional, explicit paths, no AI
attribution). Do NOT delegate, do NOT open Android Studio or any desktop app.
Report commits, files, test counts."

### 2026-12-06 R5 mapping
- Terminals today: `TerminalsViewModel` polls `listPtys()`; `TerminalsScreen`
  card shows alive dot + context; tap -> `Screen.PTY_TERMINAL` (xterm).
- PTY wire model `PtyInfo` lacks state/lastActivityAt/title (server adds them).
- App settings: `AgentSettingsSection` drives `AppSettingsSync` via
  `MainViewModel::setAgent/setTerminalAgent`.
- Avisos: `AlertsViewModel.clearAllNotices` only clears local; no per-item
  server delete.
- Projects: `AddProjectDialog` registers an existing path; no create-folder.
- Plan: 4 work units (follow+lights, agent selector, notices delete, create).
  Build lock per S6. No versionCode change.

### 2026-12-06 R5 result (evidence)
- New client routes: `ptyTextStream` (SSE tail/lines/exit), `deleteInboxItem`,
  `deleteAllInboxItems`, `createProject`.
- Terminals: `PtyInfo.state/lastActivityAt/title`; `PtyLiveState` mapping;
  `relativeLastActivity`; state light colours; tap -> `FOLLOW_TERMINAL` chat
  view with composer (`text + "\r"`) and "Abrir terminal completa" action.
- Avisos: per-notice "Borrar" -> DELETE; top-bar "Borrar todos" with confirm ->
  DELETE all + local clear (server best-effort, offline clear preserved).
- Projects: "Crear proyecto" dialog -> POST /projects/create; 409/400 inline.
- Ajustes: single "Agente de terminal"; "Modelo del chat" groups
  provider/model/effort; turn-agent chips removed.
- `:app:testDebugUnitTest` 3398 / 0 failed; `:app:assembleRelease` OK;
  no java.exe left; versionCode 145.
- Follow composer serializes sends through one channel so a quick second
  line never cancels the first; ordering pinned by a unit test.
