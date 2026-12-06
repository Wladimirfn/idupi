# App settings

One server-owned settings document for the phone and the desk. The Android app
keeps a DataStore copy as an offline cache; the server file is the source of
truth.

## Storage

`idupi-server/data/app-settings.json` (gitignored):

```json
{ "version": 1, "revision": 7, "theme": { ... }, "agent": { ... } }
```

Writes are atomic (temp file + rename, same pattern as `lib/inbox-store.mjs`)
and `revision` increases by one on every accepted PUT. A corrupt file falls
back to the defaults without losing the server.

Defaults are `DARK` / `INDIGO` with the phone ARGB palette
(`0xFF6366F1`, `0xFF0B0F19`, `0xFF161E2E`, `0xFFF8FAFC`) and a `claude` turn
agent using `IDUPI_DESK_AGENT_MODEL`, then `IDUPI_PHONE_AGENT_MODEL`, then
`claude-sonnet-5-5`.

## Endpoints

All of them sit behind the same bearer token as every other `/api/v1` route.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/v1/app-settings` | Full body: `revision`, `theme`, `agent`, `options`. |
| PUT | `/api/v1/app-settings` | Partial merge of `theme` and/or `agent`. |
| GET | `/api/v1/app-settings/stream` | SSE: first `settings` frame, then one per accepted PUT. |

`options` is read-only catalog data: `agents` (with `turnSupported`),
`terminalAgents` (with `available`), `providers`, `models`, `efforts`, `modes`
and `presets`. Only harnesses whose turn runner exists today report
`turnSupported: true` (`claude`).

### PUT validation

The body accepts `theme`, `agent` and `baseRevision`. Every field is checked
against `options`:

- `theme.mode`, `theme.preset`, and 32-bit ARGB values in `theme.custom`.
- `agent.terminalAgentId` must be an available terminal agent. The visible
  selector is **"Agente de terminal"**; `agent.agent` is derived from it: it
  equals `terminalAgentId` when that agent is also a turn agent, otherwise
  `"claude"`. A PUT that carries `agent.agent` is still accepted for
  compatibility, but ignored when it disagrees with this derivation.
- `agent.provider`, `agent.model` and `agent.effort` must exist for the derived
  turn agent. A non-turn agent may still be the terminal agent; it may not run
  bubble/desk turns.
- `baseRevision`, when present, must match the stored revision; otherwise the
  answer is `409 STALE_REVISION`.

Bad input answers `400` with `code: "INVALID_SETTINGS"` and the dotted `field`
name. The rejected value is never echoed or logged.

## Change notification

- `GET /api/v1/desk/stream` snapshot now carries a `settings` field and emits a
  `settings` event with the full body whenever any PUT is accepted.
- `GET /api/v1/app-settings/stream` is the phone-friendly equivalent; it uses
  `: ping` keepalives and closes with the client.

## Consumers

- Phone bubble turns and desk turns call the settings getter at turn start, so
  a PUT applies to the next turn without a server restart.
- Renderer: theme edits apply to CSS variables; the "Agente de terminal"
  selector edits `agent.terminalAgentId`, and the server derives `agent.agent`
  from it. "Modelo del chat" edits `agent.model` (provider/effort stay).
- Project terminal and project handoff use `agent.terminalAgentId` when the
  request does not name an agent.
- Desk shell (Go) reads the theme on startup and again on `settings`.

## Privacy

Logs carry section counts and revisions only:
`[app-settings] updated sections=2 rev=8`. Setting values never reach the log.
