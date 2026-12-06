# IDUPI life-assistant roadmap (owner feedback 2026-12-05)

## Objective

Turn the owner's 2026-12-05 feedback (after the 2.41 car test) into tracked,
reviewable work: finish IDUCar polish, fix IDUPI notification filtering, improve
Hogar devices, and grow health, finance, agent and project features.

## Problem

- IDUCar: the water-drop sound is a synthetic tone the owner finds ugly; IDUCar
  uses fixed purple colours instead of IDUPI's palette and owner choice; the
  server restart command is not documented in the app.
- IDUPI notifications: every notification still reaches the Android shade; the
  bubble/Alertas show everything; "silence" mutes single messages instead of
  apps, people or notification types; promotions (e.g. an insurer's "48 horas
  para contratar seguro") still alert; noisy WhatsApp groups should be digests
  only; there is no manual VIP list to give "solo importante" context.
- Hogar: three devices waiting to pair are not shown; TVs cannot be turned on
  when off; unknown devices show cryptic names (e.g. 192.168.1.9 "XP1GE")
  instead of a vendor; the TV remote lacks search and phone keyboard input.
- Health, finance, agent, projects and routines need the features listed below.

## Constraints

- Code, comments, tests and commits in English; UI and spoken copy in neutral
  Spanish (tú, no voseo). Conventional commits without AI attribution.
- Content-free logs (no message text, names, amounts, destinations).
- Builds are serialized through the build lock
  (`$CLAUDE_JOB_DIR/tmp/gradle-serial.ps1`, global mutex `IDUPI-gradle-build`);
  the lock runs `gradlew --stop` after every build. 16 GB RAM: at most three
  writers in parallel, each in its own worktree.
- Real-car APKs go through KingInstaller; the server restarts only via
  `idupi-server/scripts/start-server.ps1` (WMI-detached when an agent runs it)
  after checking `/api/v1/pty`.

## Tasks

### Batch 1 (parallel)

- [ ] A1 Settings → "Servidor del PC": exact restart/start commands with copy
  buttons and when to use them. (work-3)
- [ ] A2 Real water-drop sound: find properly licensed real recordings, deliver
  candidates to the phone for the owner to choose, then replace
  `idupi_water_drop.wav`. (orchestrator research)
- [ ] A3 IDUCar colours follow IDUPI's palette and the owner's colour choice;
  current purple stays the default. (work-3)
- [ ] B1 Filtered notifications never reach the Android shade (IDUPI cancels or
  snoozes them after capture); only what passes the filter alerts. (work-1)
- [ ] B2 Bubble/Alertas show only notifications that pass the filter; the rest
  go to digests/promotions. (work-1)
- [ ] B3 Silence by app, by person/conversation (including WhatsApp groups →
  digest only) and by notification type (promotion, marketing, reminders),
  replacing per-message silence. (work-1)
- [ ] B4 Promotion detection: commercial urgency/offer messages (e.g. "quedan
  48 horas para contratar seguro") are classified as promotion and never
  alert. (work-1)
- [ ] B5 Manual VIP list of apps and people the owner always wants; "solo
  importante" uses it as context. (work-1)
- [ ] C1 Hogar shows the devices waiting to be paired. (work-2)
- [ ] C2 Turn TVs on when off (Wake-on-LAN with stored MAC, LG/Android TV
  specifics). (work-2)
- [ ] C3 Vendor identification from the MAC OUI (offline table), shown when the
  device name is cryptic (e.g. .9 "XP1GE"); latency/TTL hints optional. (work-2)
- [ ] C4 TV remote: search button, phone keyboard when the TV shows its
  on-screen keyboard, and a clear connected/disconnected indicator. (work-2)

### Batch 2 (after batch 1)

- [ ] D1 Health protagonism: ask for missing data after N days; learn patterns
  and nudge ("es momento de caminar", "ve por un café").
- [ ] D2 Food log: photo or short text of what was eaten; the AI gives an
  approximate summary of the diet.
- [ ] E1 Finance from bank/finance app notifications (deposits, purchases):
  ledger, monthly balance and insights (e.g. AI spend vs salary), linked to
  health/diet advice.
- [ ] F1 Agent task: build a presentation from WhatsApp images with a named base
  template and deliver it through Entregas.
- [x] F2 Ask the idu-pi project to integrate its delivery mode into IDUPI
  (issue Wladimirfn/IDU-PI#676).
- [ ] G1 Projects: open a terminal at the selected project's path with the
  preferred agent (detected list, re-detect).
- [ ] G2 Bubble: "quiero avanzar en un proyecto" lists projects and agents and
  opens on phone, PC or both.
- [ ] G3 Phone terminals: "Continuar en PC" next to "En vivo" opens the session
  on the PC screen.
- [ ] G4 IDUPI Desk (clarified 2026-12-05): a PC bubble assistant powered by
  the PC agent — phone notifications arrive there, "haz esto en mi teléfono",
  PC manipulation and shell (with approvals or a session "Modo confianza"),
  "abre mi proyecto X con la terminal", drop texts/files/images to work on
  them ("un dot en PC más vitaminado"). Decided architecture: server desk API
  + web UI at /desk (G4a) and a small Go WebView2 floating bubble (G4b).
  Spec: odd/tasks/idupi-desk.md.
- [x] H1 Routines: learn the owner's routines, prepare things ahead and suggest
  actions (aperitivo, jugar, retomar un trabajo, alarmas ya programadas).

## Acceptance criteria

Each task: behaviour observed on the phone or DHU by the owner, unit tests for
pure policies, release build green, content-free logs.

## Checks

`./gradlew.bat :app:testDebugUnitTest :app:assembleRelease` through the build
lock; `node --test idupi-server/test/*.test.mjs` for server changes.

## TDD

Off (ordinary functional checks); runner JUnit via Gradle, node:test for the
server.

## Delivery

Work-unit commits per task on feature branches, merged into
feat/iducar-projection; no push without the owner's request.

## Progress

- 2026-12-05: document created; batch 1 dispatched (work-1 B, work-2 C,
  work-3 A1+A3; A2 researched by the orchestrator).
- 2026-12-05: RAM cleanup at the owner's request (77 stale agent/MCP
  processes, ~3.5 GB; free RAM 6.1 → 9.1 GB); batch 1 relaunched clean
  (runs IDU-20261205144712-work-1-ptyd, IDU-20261205144716-work-2-tmm5,
  IDU-20261205144719-work-3-j2bi).
- 2026-12-05 A2: 12 real recorded water-drop candidates, all Freesound
  CC0 (sound ids 165206, 166325, 174718, 273870, 348022, 425209, 51754,
  533146, 611642, 661630, 792927, 873027; HQ previews, silence-trimmed,
  ≤1.2 s, peak -3 dBFS, mono OGG) pushed to the phone at
  Download/IDUPI-sonidos/gota-NN-<id>.ogg; waiting for the owner's pick.
  Rejected: Google Actions sound library (terms forbid use outside Actions),
  Wikimedia Waterharpsound.ogg (35 s, CC BY-SA).
- 2026-12-05 A2: owner picked gota-08 (Freesound 533146 "Drop - Water",
  CC0). `tools/build_idupi_water_drop.py` reproducibly rebuilds
  `res/raw/idupi_water_drop.wav` from it (0.385 s, mono 44.1 kHz 16-bit,
  peak -6.1 dBFS); the synthetic generator was removed.
  IduPiWaterDropSoundTest 4/4 green. Pending: hear it in the 2.42 build.
- 2026-12-05 A1+A3 (work-3, run IDU-20261205144719-work-3-j2bi): commits
  5131a82 (Ajustes → "Servidor del PC" with copyable start/restart commands,
  checked against start-server.ps1 params) and 6558d6a (IduCarPalettePolicy:
  "Igual que IDUPI" default keeps the indigo/obsidian look, presets per
  IDUCar, WCAG AA text clamp, live repaint). Orchestrator check: 3089 tests,
  0 failures in the worktree; merged as b67cfc0. Boxes stay open until the
  owner sees them on 2.42.
- 2026-12-05 B1-B5 (work-1, run IDU-20261205144712-work-1-ptyd): root cause
  of "everything reaches the shade" was InboxShadePolicy requiring an active
  bubble before cancelling. Commits 7428359, 871b521, 94a925f, cc88ef6,
  d73c9d6 (+ docs 325b253, 5be53e7; detail in
  odd/tasks/idupi-notification-filtering.md). Orchestrator check: 3111 tests,
  0 failures; server inbox tests 110 pass; no content in new logs; no voseo in
  UI copy. Merged cleanly. Server restart needed for the VIP classifier
  context (do it with the 2.42 delivery after checking /api/v1/pty).
- 2026-12-05 C (work-2): first run hit the 100-turn cap after C1 (ed7d2e0)
  and C2 (9450f50); resumed as IDU-20261205151500-work-2-j5xp for C3/C4.
- 2026-12-05 C3/C4: resumed run committed c452a99 (offline OUI table,
  locally administered MAC detection) and hit the turn cap again before
  committing C4; the orchestrator reviewed C4, added `replace: 0` to the
  webOS insertText payload (same shape as known clients) and committed
  71a9bac. Merged.
- 2026-12-05 release 2.42/143 (4cd155e): single locked build, 3163 app tests,
  0 failures, no java.exe left. Full server suite exposed a B5 regression
  (vipContext dropped on store reload; the worker only ran 2 server test
  files) → fixed in ea07d31; server 1263 tests, 1262 pass, 1 skipped.
  APK pushed to /sdcard/Download/IDUPI-2.42.apk (verified with ls);
  server restarted via WMI after /api/v1/pty showed no terminals.
- 2026-12-05 batch 2 started at the owner's request ("ve avanzando con lo
  demás; al final reordenamos y corregimos bugs"): owner bug list from 2.42
  is collected for a final fix pass. Dispatched from 7ed8a9d:
  work-1 E1 finance (IDU-20261205180126-work-1-498l, feat/idupi-e-finance),
  work-3 D1+D2 health (IDU-20261205180129-work-3-zj9p, feat/idupi-d-health),
  work-2 G1 project terminal (IDU-20261205180133-work-2-dxiq,
  feat/idupi-g1-project-terminal; small scope because of its 100-turn cap).
  Next wave: G2, G3, F1, H1; F2 targets the separate idu-pi repo; G4 waits
  for the owner's clarification.
- 2026-12-05 E1 (work-1): ef0d92f, b507c3e, e9fbe0a, 7a14c82, 1d6afd2,
  07bb9fc — parser for 10 Chilean banks/fintechs, local ledger, categories,
  insights, Finanzas screen, master switch default OFF, content-free logs.
  Bank package names are best-effort (BCI, Scotiabank, Tenpo, MACH least
  certain). Merged 32689ab.
- 2026-12-05 D1+D2 (work-3): c6f2929, 1afaca2 — nudge policy (missing data,
  learned hourly pattern with 90 min stillness, waking hours, caps), "Hoy"
  card, food log with PC estimate via askResearchText. Limitation: the
  one-shot PC path is text-only, so meal photos stay on the phone.
- 2026-12-05 G1 (work-2): 76f98cf, df34338 — server agent catalog
  (`GET /api/v1/agents`, redetect), PTY create validates cwd against the
  project registry and resolves agentId server-side; app picker with
  per-project/global preference.
- 2026-12-05 integration check after E1+D+G1 merges: 3266 app tests 0 failures;
  server 1272 tests, 1271 pass, 1 skipped.
- 2026-12-05 dispatched: G4a desk server+web (work-1,
  IDU-20261205182739-work-1-eey0), G4b Go bubble (work-3,
  IDU-20261205182839-work-3-tsp6), G3 "Continuar en PC" (work-2,
  IDU-20261205183535-work-2-modw).
- 2026-12-05 G3 (work-2): ac2f2b5, a2a724d — `POST /api/v1/pty/:id/open-on-pc`
  (wt.exe or cmd fallback, server-side argv, agent env scrubbed) + "Continuar
  en PC" button. Orchestrator hardening: window title limited to safe
  characters (cmd verbatim args); a self-inflicted test escape bug was merged
  by a chained command and fixed in 0e0e9aa (server 1284 pass, 0 fail).
- 2026-12-05 G4a (work-1): 1c09614, b57e090, def5963, be3dac1 — desk agent
  profile (`--permission-mode dontAsk --permission-prompts none`; pre-approved
  Read/Glob/Grep, idupi-phone, idupi-desk; Edit/Write/Web blocked; other
  commands via `idupi-desk run` with a panel approval or 2 h "Modo
  confianza"), SSE with important notifications, attachments, loopback-only
  /desk page. Orchestrator wired the G1 agent table and G3 PC window into
  the desk project opener (07f7052). Server 1359 tests, 1358 pass, 1 skipped.
- 2026-12-05 G2 (work-2): 191bd58, 1d3649c — bubble project intent + pick list
  (project → agent → target). Orchestrator fix 907038a: generic phrasings
  ("sigamos con X", "trabajar en X") open the project flow only when X
  matches a known project (fetched once), otherwise they go to the agent.
- 2026-12-05 dispatched F1 presentations (work-1,
  IDU-20261205190148-work-1-wuf2) and H1 routines (work-2,
  IDU-20261205191044-work-2-t0t0); G4b Go bubble still running (work-3).
- 2026-12-05 F2: integration request filed in the idu-pi repo as
  https://github.com/Wladimirfn/IDU-PI/issues/676 (deliver approved
  artifacts to IDUPI Entregas via `POST /api/v1/deliveries`; no private data
  in the public issue). Done on the IDUPI side; implementation belongs to
  idu-pi.
- 2026-12-05 G4b (work-3): 5fb9e33, 0ff45f9, 760c956 — Go module
  idupi-server/desk-shell (no CGO, jchv/go-webview2, native layered bubble,
  hotkey Ctrl+Alt+Space, tray, single instance, offline page, drag-and-drop
  upload, unread badge) + opt-in `start-server.ps1 -Desk`. Orchestrator fix
  3c824cb: uploads now use the G4a contract (raw body + `?name=`) and
  `notification_removed` no longer increments the badge. go vet/test clean,
  CGO_ENABLED=0 build ok; exe built locally (gitignored). Merged.
- 2026-12-05 security audit of IDUPI Desk dispatched (audit-3,
  IDU-20261205192112-audit-3-u1eb, read-only).
- 2026-12-05 F1 (work-1): 3b29d1a, ee2f950, 7d7d874, 6c4978b — phone `media
  list|pull` (MediaStore, WhatsApp/camera, READ_MEDIA_IMAGES, counts-only logs,
  read = no approval), server media upload store, python-pptx builder with
  named templates (built-in "idupi", owner templates in
  idupi-server/data/presentation-templates/), `idupi-desk present`, delivery
  through Entregas. python-pptx 1.0.2 installed for the PC user. Merged;
  server 1378 tests, 1377 pass, 1 skipped.
  Follow-up idea: D2 meal photos could reuse the media upload path.
- 2026-12-05 H1 (work-2): 5bb4d61, c81ab32 — routine learner (21-day
  category x hour histograms, >= 60 % of matching days), suggestion policy
  (upcoming routine, evening alarm check, unfinished PC work, meals; max
  3/day, 2 h apart, 08:00-22:30, 24 h per-kind cooldown, 7-day dismiss),
  hourly WorkManager pass, water-drop notifier, "Sugerencias de rutina"
  switch. Kind/count-only logs. Merged. Main app integration run after
  G2+G3+G4+F1+H1: 3349 tests, 0 failures.
- 2026-12-05 desk security audit (audit-3) verified by the orchestrator:
  HIGH pre-approved `open` launches executables via explorer.exe; HIGH token
  readable through Grep/Glob (deny covered Read only) and exfiltrable via
  open-URL; MEDIUM auth-failure log printed token prefixes and query
  strings; plus adb-shell auto-approval, bidi approval spoofing, run after
  cancel. Fix dispatched as SEC1 (work-1, IDU-20261205193647-work-1-gz7r,
  branch fix/idupi-desk-hardening). Bash prefix parser and approval second
  factor documented as known limitations.
- 2026-12-05 SEC1 (work-1): 426c8fc, 6bade08, a62227b, d27c317, 9e65452,
  82b2497 + orchestrator 85aac9f (secret-like URL paths need approval).
  Merged; server 1391 tests, 0 fail.
- 2026-12-05 owner decision: no constant approvals. 87a5b96 — trust mode
  also lets `open` launch programs/any URL and gains "Siempre" (until turned
  off, persisted in data/desk-trust.json). Token/secret read denials and log
  redaction stay on in every mode. Server 1394 tests, 0 fail.
- 2026-12-05 release 2.43 (144): 346414e; app 3349 tests 0 failures,
  assembleRelease ok; APK pushed to /sdcard/Download/IDUPI-2.43.apk; server
  restarted via start-server.ps1 -Restart (0 open PTYs).
- 2026-12-05 owner pointed at Gentle Dot (MIT, Tauri+Node daemon, rose
  widget, one continuous chat with Engram memory, computer use with session
  grant/panic stop/blocklist/risky-word confirmations, voice, connectors; no
  phone side; Windows computer use not shipped yet) as the target feel for
  PC + phone, using the phone's glass+liquid bubble. New tasks:
  - [ ] G4c living glass+liquid bubble on the PC (work-3,
    IDU-20261205195614-work-3-n8bc).
  - [ ] G5a computer use for the desk agent (work-1,
    IDU-20261205195616-work-1-66zu).
  - [ ] G5b PC voice (push-to-talk + spoken replies, local STT).
  - [ ] G5g point at the screen (owner 2026-12-06): the owner marks a region
    or element on the PC screen and asks about it; the agent can also
    highlight where it will act (Gentle Dot parity).
  - [ ] G5c one continuous desk conversation with Engram memory and
    summary rollover (today: 6 turns / 4 h of context).
  - [ ] G5d connectors with send approvals (Gmail, Notion, Slack...).
  - [ ] G5e "project doors" (owner vision 2026-12-05): a project mention
    resolves among registered projects, reads that project's Engram memory
    (verified: one DB, HTTP API 127.0.0.1:7437 /projects with directories,
    /context?project=, /search?project=), says where it left off, takes
    extra instructions, opens the project with its agent and hands over the
    context via a server-side handoff file, reports what it starts with and
    notifies when the agent goes idle. Server part dispatched (work-2,
    IDU-20261205201446-work-2-wvi1); phone bubble + desk UI next.
  - [ ] G5f personal memory used across agents: relationships and habits
    ("mi mujer" → the right contact), learned from usage and confirmed once,
    shared by the phone bubble and the PC desk.
- 2026-12-05 G5e merged (594ee82..b854bc3; resume/handoff routes, idle
  notifier; live check matched idupi). Known issue for the bug pass: the
  resume summary picks an old session summary and skips odd/tasks.
- 2026-12-05 G5a merged (b5331f0..5b6b79f; computer use, panic Ctrl+Alt+Esc,
  blocklist, risk cards, trust bypass). Server 1480 tests, 0 fail (a hang was
  two concurrent suites on screen-stream; run suites with --test-timeout).
- 2026-12-05 be3e48a desk agent gets the Engram MCP (`engram mcp
  --tools=agent --project idupi`, allowed `mcp__engram`); live turn answered
  from memory. Server restarted; desk shell running.
- 2026-12-05 G4c merge with G5a in progress (work-3); owner rejected the desk
  panel look → DESK-UI redesign dispatched to design-2
  (IDU-20261205215420-design-2-9ydj): glassmorphism, water header, tabs
  Chat/Avisos/Aprobaciones/Proyectos/Ajustes, transparent page for a
  frameless rounded native window (work-3 next).
- 2026-12-05 (after power outage): G4c living bubble merged (41d9c08, Go 87 tests
  + server 1481/0 fail). Desk UI redesign merged: work-1 liquid-glass tabbed panel
  (31a0b24), kimi polish (719abfe, design-2 now runs on opencode), in-shell CSS
  (700a776). Native window: frameless glass (494c79f), single glass layer
  (bcd6069 merge), caption strip removed + Mica dark (01506c6), dark in-shell tint
  (d6f5d4a). Bug fixed: bubble invisible on build 26300 — UpdateLayeredWindow with
  NULL pptSrc is a silent no-op; now passes POINT{0,0} (8ea4dc5). Verified by real
  screen capture: bubble visible, panel dark single layer. Server suite 1493/0 fail
  (one flaky run, clean on rerun).

## Next step

Batch 1 results → merge, single release build, owner test; then batch 2.
