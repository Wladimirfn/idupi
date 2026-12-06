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
- [x] R1 PC control (work-1, server; merged 4189c6d, suite 1575/0, forwarder reviewed): App Paths catalog, modifier-only key
      taps, typed CLI errors, per-monitor screenshot default, phone `desk ask`
      forwarder with provenance wrapping.
- [x] R2 Server APIs (work-3; merged 25e9341, suite 1544/0): PTY state/lastActivityAt + text stream +
      desk `terminals` event; inbox delete one/all; derive turn agent from
      terminalAgentId; POST /api/v1/projects/create.
- [x] R3 Desk web (design-2; merged 8d2a610, suite 1553/0, live verified): one "Agente de terminal" selector; maximize
      button message; terminal drawer + follow-in-chat; notice delete one/all;
      add/create project; remove Approvals tab (inline approval card in
      chat); remove filler headings; more translucency; "sin uso" copy.
- [x] R4 Desk shell Go (merged 56d9130; tab + drawer verified on real screen): native tab glued outside the panel's left edge at
      chat height with aggregate light; click expands panel into the drawer;
      maximize/restore.
- [x] R6 (merged 78f2117: ready handshake + load watchdog + boot-id reload + draft kept; live: server-only restart reloaded the panel in 2 s. Real cause of the black panel after the 2026-12-06 reboot: start-server.ps1 launched the shell with -WindowStyle Hidden; reproduced and fixed by dropping it) Desk shell reloads the WebView when the server restarts (today a
      server restart leaves the old page until the shell restarts).
- [x] R7 Desk web (merged; suite 1580/0): jump-to-latest button in chat; notice delete as a chip in the
      action row (same style as Responder / Abrir / Pedir).
- [x] R8 Chat model per terminal agent: providers with active keys and live
      model/effort catalogs per agent CLI (opencode/codex/pi/claude), auto
      refresh; chat turns run on the chosen agent. Mapped (work-1 k2ww): T1 catalog API
      (GET /api/v1/agent-catalog[/{agent}], keyActive providers, per-model
      efforts, TTL + mtime watchers + SSE), T0 OpenCode allowlist spike (gate),
      T2 runners, T3 desk UI, T4 phone UI. Codex/Pi stay terminal-only (no
      enforceable command allowlist).
      T0 spike PASS 15/15 (merged a4e203f, docs/r8-runner-security.md): OpenCode
      chat allowed with --standalone, pinned --agent, deny-all + exact allow,
      never --auto, env scrub, NDJSON tool budget.
      Owner rule (2026-12-06): the agent is free inside owner turns. T2 profile:
      allow idupi-desk (run = any command, trust mode no prompts) + idupi-phone
      + read in ANY folder for the desk; only direct raw shell is routed via
      idupi-desk run. Money stays notification-gated.
      T1 merged bc50479 (feat 2ceb0fb; 1603 pass 0 fail). Live smoke on the PC:
      claude 1 provider/4 models, opencode 14 providers/634 models (151 with
      efforts), pi 13 providers/560 models, codex 1 model. Fixed before merge:
      pi auth ran before its model list (authNeedsModels), codex login state is
      on stderr, prewarm deferred past module-scope constants.
      Dispatched T2 work-1 lr0v (opencode-runner), T3 design-2 tf1k
      (desk-model-picker). T4 phone UI after T3.
      T3 merged f0398bd (+ c13e685 menu above cards; e0f58c0 fallback to the
      turn agent catalog when the terminal agent has none, e.g. Command Code;
      verified live on the desk). T4 merged with phone-model-picker (3414 unit
      tests 0 fail), shipped in 2.46 (147) with R11. T2 runner pending (work-1 lr0v).
      T2 merged 3e47b73 (suite 1629/0; real smoke PASS 14 s). Live desk turn on
      opencode-go/deepseek-v4.1-flash ran `node --version` via idupi-desk run
      and answered v24.22.1, after fixing cc12c36: idupi-desk run had printed
      usage since 2026-12-05 (duplicate `command` key in parseDeskArgs) for
      EVERY agent. Owner setting restored to cmdc. Follow-up: the panel showed
      "Sin señales del agente (60 s)" during a long OpenCode turn while tools
      were running (activity not forwarded for tool steps?).
- [x] R10 Auto-retract (merged 78fe1c0; commits 13e69e7 tab z-order, bff8ebe retract; go test ok, suite 1611/0 + flaky rerun 14/14; live: panel hid 14:49:54 on screenshot, returned 14:50:02, capture had no panel; tab exStyle without WS_EX_TOPMOST) (owner 2026-12-06): when the agent starts using the
      screen (computer session active) the panel merges back into the bubble
      (cell close) and reopens when the session/turn ends, only if it was open;
      never for turns that do not use the screen. First capture must not
      include the panel. The terminal tab must follow the panel z-order (not
      topmost on its own; owned by the panel).
- [x] R11 Theme loss (merged 326d4e9; 3404 tests 0 fail; ships next APK) (owner 2026-12-06): server app-settings started at
      defaults and the phone's first sync pulled them over the owner's local
      CUSTOM colours (stored custom = default #6366F1/#0B0F19/#161E2E/#F8FAFC).
      Fix: server marks `seeded:false` until a client writes; on first sync a
      client with a non-default local theme pushes it instead of pulling; never
      overwrite local custom colours with the default block. Owner re-sets
      colours once. Dispatched work-3 hhdc (phone-theme-seed).
- [ ] R9 Comet window was blocked by classifyBlockedWindow on first try (bug pass).
- [x] R5 Phone (work-3 cf04; 3398 tests 0 fail; merged for 2.45): one selector; terminals lights + follow-in-chat view;
      notices delete one/all via server; create project; release APK.

## Acceptance
- "abre Brave" from desk and from phone bubble opens Brave on the PC.
- Terminal opened on phone appears in the desk tab with the right light and
  can be followed in chat; deleting notices on one side clears the other.

## Progress
- 2026-12-06: 2.45 (146) built 3398/0, pushed to /sdcard/Download/IDUPI-2.45.apk (adb re-paired, serial 100.102.144.122:39655).
- 2026-12-06: R1 merged; server + desk shell restarted (0 PTYs). Owner to test "abre Brave" from desk and phone.
- 2026-12-06: R3 merged + server restarted (0 PTYs) + desk shell restarted; live panel shows maximize, no approvals tab, notice delete. R4 dispatched (design-2 xu08, worktree desk-shell-dock).
- 2026-12-06: R2 merged 25e9341. R5 phone dispatched (work-3 cf04, worktree phone-round2). Engram mirror pending (multi-session save conflict).
- 2026-12-06: mapping done (work-1 rpa6, work-3 todk). Doc created.
