# Project add by path

## Objective
Register an existing folder as a project from just its path: from the desk "Agregar proyecto" form and from a chat request to the agent.

## Problem (owner report 2026-12-06)
- Desk form "Carpeta en tu PC" with `C:\Users\elmas\OneDrive\Escritorio\Mis proyectos\Programa musica live.dj` fails with "Nombre y Ruta son obligatorios".
- Cause: `web/desk/app.js submitExistingProject` posts `{path}` only; `index.mjs` `/api/v1/projects/add` requires `name` and `path`. The phone sends both.
- Owner also wants: "agrega este proyecto / trabajemos acá C:\..." in chat registers the project the same way.

## Scope
- One shared registration core used by the route and by the agent path.
- Name optional: derived from the folder basename. Surrounding quotes and trailing slashes tolerated (Explorer "Copy as path" adds quotes).
- No change to the phone client contract (name + path still accepted).

## Constraints
- Never log the path, the name or the user's words; logs carry outcome kinds only.
- Agent is free: no confirmation gate for registering an existing folder.
- Targeted tests only in workers; parent runs the full suite at merge.

## Tasks
- [x] P1 (work-1 fe87876; parent fix 35b3ece: same-name folders no longer overwrite each other) Shared `lib/project-register.mjs` core + route accepts path-only; no path echoed in errors; tests.
- [x] P2 (work-1 9216b71) `idupi-desk add-project "<ruta>"` -> POST /api/v1/desk/actions/add-project -> same core; snapshot publish refreshes Proyectos; desk prompt documents it (no approval). Targeted tests 72/72.
- [x] P3 (parent; merge 74fc01f; full suite 1661: 1659 pass, 1 screen-helper flake passed alone 10/10; server restarted with 0 terminals) Live: quoted path-only POST registered "Programa musica live.dj" (id programa_musica_live_dj).

## Acceptance
- Desk form with only the path above registers "Programa musica live.dj".
- Quoted path works; a missing folder still reports "no existe".
- Chat "agrega este proyecto <ruta>" adds it and it appears in Proyectos.

## Checks
- `node --test --test-timeout=120000 <targeted test files>` (worker), full suite (parent).

## Progress
- 2026-12-06 20:15: created; delivery strategy ask-on-risk; TDD off (no project config), ordinary checks.
- 2026-12-06 20:55: P1+P2 merged (74fc01f). Full suite rerun pending (previous run hung in screen tests, killed).
- 2026-12-06 21:05: P3 done; owner's folder registered live.
