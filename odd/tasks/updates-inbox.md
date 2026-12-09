# Feature: updates-inbox (issue #48)

Objective: "Actualizaciones" inbox in the desk bubble and the phone, fed by `idu-pi updates`. Branch `feat/updates-inbox` (from `main`). Delivery: `ask-on-risk`. Test runner: `node --test` per file (server), Gradle unit tests (phone). Implementation is delegated to the idu-pi fleet (`work-*`); the orchestrator writes specs/RED tests, reviews diffs and runs checks.

## Specs

- **S1 — Feed source (pull).** IDUPI pulls; idu-pi owns detection, notes, compatibility and the update command. Commands (verbatim from the brief):
  - `idu-pi updates --json` → feed `{items, tracked}`; each item has `id, installed, latest, updateAvailable, update (argv o null), status, notesUrl` (observed also: `name, kind, source, usedBy[], notes[]`; `tracked` is a number).
  - `idu-pi updates --notes <id> --json` → "novedades (para 'ver novedades' y 'resumir')" (observed: `{item, notes: {id, url, releases: [{version, body}]}}`).
  - `idu-pi updates --preview <id> --json` → "veredicto compatible|review (~30 s)".
  - `idu-pi updates --lessons --json` (observed: `{lessons: [{id, from, to, verdict, ...}]}`).
  - idu-pi must be launched without a shell. Its shim `%LOCALAPPDATA%\idu-pi\bin\idu-pi.ps1` is `& node "<repo>\dist\src\cli.js" @args`: resolve the `cli.js` path and run it with `process.execPath`.
- **S2 — Server feed.** "`GET /api/v1/updates`: cached feed, refreshed by a scheduler (e.g. every few hours) and on demand." Module: `idupi-server/lib/updates-routes.mjs` + store + scheduler.
- **S3 — Notes and summary.** "`GET /api/v1/updates/:id/notes` and `POST /api/v1/updates/:id/summary` (summary through the existing inbox-agent pattern)." Acceptance: "'Ver novedades' and 'resumir' work for npm, MCP and winget items."
- **S4 — Apply as async job.** "`POST /api/v1/updates/apply` with one or several ids: runs as an **async job** (installs take minutes, beyond the 60 s desk-action cap), runs `--preview` first, applies only the item's `update` argv, then re-reads the feed. Items with `update: null` show the manual note instead." The `update` argv runs without a shell (`npm` is a `.cmd` shim on Windows: resolve its JS entry).
- **S5 — Approval and auto-update.** "Approval gate like the other desk actions; optional 'auto-update' setting that applies only `compatible` items." Decision: "Actualización automática solo para items 'compatible'."
- **S6 — Desk bubble tab.** "new tab 'Actualizaciones', hidden/empty state until the feed has items; badge through the existing SSE channel. Per item: version change, 'ver novedades', 'resumir', 'aplicar'; multi-select apply." Decision: "Lista oculta hasta que haya algo nuevo."
- **S7 — Phone.** "`UpdatesScreen` (polling, same actions; apply requests go through the server job)." Decision: "el teléfono también consulta periódicamente, sin push."
- **S8 — Acceptance (verbatim).**
  - "A new version of any tracked item appears in both the bubble and the phone without manual configuration; nothing shows when everything is current."
  - "Applying one or several items runs the preview first, reports the verdict, and the item disappears from the inbox once updated."
  - "A broken MCP launcher appears as broken with its reason."

- **S9 — API contract (design, derived from S2–S7; not user wording).** All under `requireAuth`. Item ids contain `:`, `/`, `@` → URL-encoded in paths.
  - `GET /api/v1/updates` → `{items, tracked, refreshedAt, refreshing, error}` (`items` as idu-pi returns them; `error` null or `{code, message}`; the last good feed is kept on failure).
  - `POST /api/v1/updates/refresh` → single-flight refresh, answers the refreshed feed.
  - `GET /api/v1/updates/:id/notes` → `{id, url, releases: [{version, body}]}`.
  - `POST /api/v1/updates/:id/summary` → 202 and starts a summary; `GET /api/v1/updates/:id/summary` → `{status: pending|ready|failed, text, error}`.
  - `POST /api/v1/updates/apply` `{ids: [...]}` → 202 `{jobId}`; `GET /api/v1/updates/jobs/:jobId` → `{id, status, items: [{id, verdict, status, note, error}]}`; `POST /api/v1/updates/jobs/:jobId/confirm` `{ids}` for items whose verdict is `review`.
  - `GET|PUT /api/v1/updates/settings` → `{autoUpdate: boolean}`.
  - Desk SSE event `updates` `{count}` on `/api/v1/desk/stream` whenever the feed changes.
- **Assumptions (to confirm or correct, not user requirements):** A1 — the owner pressing "aplicar" in the desk or phone is the approval; a `review` verdict pauses that item until the owner confirms; agent-initiated applies go through the desk approval registry (`desk-approvals.mjs`). A2 — scheduler interval 4 h, plus a refresh on server start. A3 — auto-update runs after each scheduled refresh and applies only `compatible` items.

## Tasks

| ID | Specs | Route | Status | Commit / evidence |
|---|---|---|---|---|
| T1 | S1, S2, S9 (feed, refresh, SSE hook) | delegated work-1 — idu-pi resolver + store + scheduler + GET/refresh routes + wiring | done | RED: 4 suites failed at import; GREEN: 22 new tests pass; full suite fail=0; real smoke 21 items/46 tracked, one CLI run for 2 concurrent refreshes |
| T2 | S3, S9 (notes, summary) | delegated work-1 after T1 (same routes file) | done | RED: module missing + new route tests 404; GREEN: routes 14/14, summary 9/9; full suite fail=0. Real summary call not exercised (needs the server's agent resolver) — check from the UI in T4 |
| T3 | S4, S5, S9 (apply job, confirm, settings, auto-update) | delegated work-1 after T2 (same routes file) | todo | |
| T4 | S6, S8, S9 (desk tab + SSE badge) | delegated work-2, parallel with T5 after T3 (disjoint: web/desk + desk-routes publish) | todo | |
| T5 | S7, S8, S9 (phone UpdatesScreen) | delegated work-3, parallel with T4 after T3 (disjoint: app/) | todo | |

Route evidence: explore-1 map (run IDU-20261209001100-explore-1-tiut). Templates: `lib/delivery-routes.mjs` (routes), `lib/atomic-rename.mjs` (store), `lib/inbox-group-scheduler.mjs` (scheduler), `lib/health-routes.mjs` jobs Map (async job), `inbox-routes.mjs runDigestJob` + `createInboxAgentRunner.runPrompt` (summary), `desk-routes.mjs publish` + `web/desk` Avisos tab (`PANEL_TABS` in `web/desk/ui-state.mjs`), phone `AlertsViewModel`/`AlertsScreen`/`RealIduPiClient` (Ktor)/`AppNavigation.kt`.

## Log

- **L1 (2026-12-08, user request, verbatim):** "Proyecto IDUPI (repo Wladimirfn/idupi). Primero mirá las issues abiertas (gh issue list --state open) y proponé un orden de trabajo, agrupando por causa raíz. La principal es #48: la bandeja "Actualizaciones" en la burbuja (desk /desk) y en el teléfono (UpdatesScreen), alimentada por idu-pi. Del lado de idu-pi ya está mergeado (IDU-PI #745) [...] Decisiones ya tomadas: - IDUPI consulta el feed (pull); el teléfono también consulta periódicamente, sin push. - Aplicar va como job asíncrono (las instalaciones superan el límite de 60 s de las acciones del desk), con preview antes y aprobación. - Lista oculta hasta que haya algo nuevo. - Actualización automática solo para items "compatible". Plan del servidor: idupi-server/lib/updates-routes.mjs + store + scheduler. Seguí ODD con un feature doc en odd/tasks/. Antes de tocar código, leé #48 completa."
- **L2 (2026-12-08, issue #48 user request, verbatim):** "en la burbuja como en el telefono deben de llegar en un apartado las actualiaciones de las cosas que tienes en el pc ejemplo idu-po , gentle-ai, engram como ejemplo. ahi te dira lo que tiene una nueva vercion un boton para ver de que trata y las novedades mas una opcion para resumir y otra para pedirle al agente que aplique uno o varias o actualizacion automatica el agente va y actualiza las cosas que llegan a esa bandeja." / "tener la lista oculta pero cuando se detecta una nueva vercion aparece . y cada cosa que montas la apps la detecta e idu-pi sabe como gestionar esa solicitud"
- **L3 (2026-12-08):** Order approved by the user: #47 first (done, commit `1b7d31f` on `fix/opencode-bun-resolver`, `Refs #47`; the reporter will close it after testing), then #48. User correction: "recuerda delegar el trabajo no comiences tu hacerlo todo" → implementation goes to idu-pi `work-*` slots.
- **L4 (2026-12-08, evidence):** idu-pi IDU-PI #745 merged 2026-12-08T23:36Z; local idu-pi 2.3.0 returns 21 items / `tracked: 46`. Example manual item: `npm-pin:@upstash/context7-mcp` with `update: null` and a pin note. Next: explore-1 maps route/store/scheduler/job/approval/SSE/desk-tab/phone patterns, then tasks get their final routes.
- **L5 (2026-12-09):** explore-1 map done (run IDU-20261209001100-explore-1-tiut); routes fixed in Tasks. Correction to the map: idu-pi runs as `node <cli.js>` parsed from the shim, not `powershell -File`.
- **L6 (2026-12-09):** T1 done by work-1 (run IDU-20261209001608-work-1-6w4y). Worker-side `inbox-agent.test.mjs` failure came from its own `OPENCODE_CONFIG_CONTENT` env; parent full suite fail=0. Worker assumptions: service factory in `updates-store.mjs`, 10 s start delay, wrong methods on known paths → 404, extra code `UPDATES_BAD_FEED`, `tracked`-only changes do not fire `onChange`. Postflight clean. Next: T2. T1 commit `71ebc25`.
- **L7 (2026-12-09):** T2 done by work-1 (run IDU-20261209002853-work-1-zmw0). Assumptions: unknown ids on summary GET/POST → 404 `UPDATE_NOT_FOUND`; a failed summary can be retried; extra codes `UPDATES_BAD_NOTES`/`UPDATES_NOTES_FAILED`; release bodies sanitized and capped at ~12000 chars, newest first. Next: T3 — it runs installers from idu-pi argv on the owner's PC, so its Risk line names items 2 and 5 and it gets an independent audit-* verifier after its own checks.
