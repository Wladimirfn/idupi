# Round 2 server API

Routes added or extended for the round 2 UI (terminals, notices, agent
selector and project creation). Every route below sits behind the same bearer
token as the rest of `/api/v1`; the PTY, inbox, desk and app-settings routes
live in their existing modules.

## Terminals

Source: [`lib/pty-routes.mjs`](../lib/pty-routes.mjs),
[`lib/pty-manager.mjs`](../lib/pty-manager.mjs), view helpers in
[`lib/pty-view.mjs`](../lib/pty-view.mjs) and
[`lib/pty-text.mjs`](../lib/pty-text.mjs).

### `GET /api/v1/pty`

Every item keeps the existing fields (`id`, `pid`, `cols`, `rows`, `cwd`,
`shell`, `createdAt`, `alive`, `exitCode`, `error`, `context`) and adds:

| Field | Type | Meaning |
|-------|------|---------|
| `state` | `"working"` \| `"idle"` \| `"finished"` \| `"crashed"` | Derived state (below) |
| `lastActivityAt` | ISO string \| `null` | Time of the last output byte; `null` until the child speaks |
| `title` | string | The context's `project`, else the shell basename (e.g. `powershell.exe`) |

State derivation:

- `crashed`: not alive and (`error` or `exitCode !== 0`).
- `finished`: not alive, no error and `exitCode` is `0` or `null`.
- `working`: alive and the last output was less than 8 s ago (or there is no
  output yet).
- `idle`: alive and quiet for 8 s or more.

Light colours are UI-only: working `#F59E0B`, crashed `#EF4444`, finished
`#22C55E`, idle `#9CA3AF`; the tab light aggregates
crashed > working > finished > idle.

### `GET /api/v1/desk/stream`

The `snapshot` event now carries `terminals`: the same decorated items as
`GET /api/v1/pty`. While at least one stream client is connected the server
re-reads the terminal list once per second and, when ids/states/silence changed
(create, exit, working↔idle), publishes:

```text
event: terminals
data: {"terminals":[ ...same items... ]}
```

Coalesced by that 1 s poll, so a burst never floods the panel. The list is
empty when the server has no live terminals.

### `GET /api/v1/pty/{id}/text`

Server-Sent Events for the text view; `404` for an unknown id. ANSI/OSC
sequences are stripped and CR/LF normalized, so no raw escape bytes reach the
app. Input still goes through `POST /api/v1/pty/{id}/input {data}`.

| Event | Payload | When |
|-------|---------|------|
| `tail` | `{lines: string[]}` | On connect: the last ≤ 200 complete lines of the replay ring |
| `lines` | `{lines: string[]}` | New complete lines, batched every ≤ 250 ms |
| `exit` | `{exitCode: number \| null}` | The child exited (the response then ends) |

A partial trailing line is kept and flushed on exit; a prompt that never emits
a newline is capped at 64 KiB.

## Notices

Source: [`lib/inbox-routes.mjs`](../lib/inbox-routes.mjs), store in
[`lib/inbox-store.mjs`](../lib/inbox-store.mjs).

| Method | Path | Answer |
|--------|------|--------|
| DELETE | `/api/v1/inbox/{id}` | `200 {removed: 1}`, or `404 NOT_FOUND` for an unknown/malformed id |
| DELETE | `/api/v1/inbox` | `200 {removed: n}` (every item) |

Deleting a notice removes it from `inbox.json`; the phone list refreshes from
`GET /api/v1/inbox` as before. The desk stream keeps its existing poll and
emits `notification_removed {id}` for each desk notice that disappeared (a
deleted notice included), so an open panel drops the card without a reload.

## Agent settings

Source: [`lib/app-settings-store.mjs`](../lib/app-settings-store.mjs).
Full validation and the `PUT` body are documented in
[`app-settings.md`](app-settings.md).

The visible selector is `agent.terminalAgentId` ("Agente de terminal").
The server derives:

```text
agent.agent = terminalAgentId   when that id is a turn agent
agent.agent = "claude"          otherwise
```

`PUT /api/v1/app-settings` still accepts `agent.agent` for older clients, but
ignores it when it disagrees with that derivation. `agent.provider`,
`agent.model` and `agent.effort` remain editable ("Modelo del chat" for the
model); when the derived turn agent changes, an incompatible provider/model is
reset to the first valid one.

## Projects

Source: [`lib/project-create-routes.mjs`](../lib/project-create-routes.mjs).

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/v1/projects/create` | Body `{name}` → `201 {project}`; creates the folder and registers it |

The folder is created under the projects root:

1. `IDUPI_PROJECTS_ROOT` when the setting is present (resolved to an absolute
   path), otherwise
2. `%USERPROFILE%\Projects` (`$HOME/Projects` elsewhere).

`name` is a single folder name: trimmed, 1..64 characters, no `/` or `\`, no
`..`, no control characters, not `.`/`..`. Invalid names answer
`400 INVALID_NAME`. An existing folder answers `409 EXISTS` and nothing is
registered. The project id is a deterministic slug, with a numeric suffix on a
collision. `POST /api/v1/projects/add` (register an existing path) and
`GET /api/v1/fs/browse` are unchanged.

## Privacy

The new code logs outcome kinds and counts only (`[project-create] created`,
`[project-create] refused kind=exists`, deletion counts). Project names, paths,
notice text and terminal output never reach the server log.
