# App settings

One server-owned settings document for the phone and the desk. The Android app
keeps a DataStore copy as an offline cache; the server file is the source of
truth.

The provider/model/effort data that fills `options` comes from the agent
catalog: see [agent-catalog.md](agent-catalog.md).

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
`claude-sonnet-5-5`. Selecting a terminal agent that is also a turn runner
(`claude` or `opencode`) moves the turn agent to that harness.

## Endpoints

All of them sit behind the same bearer token as every other `/api/v1` route.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/v1/app-settings` | Full body: `revision`, `theme`, `agent`, `options`. |
| PUT | `/api/v1/app-settings` | Partial merge of `theme` and/or `agent`. |
| GET | `/api/v1/app-settings/stream` | SSE: first `settings` frame, then one per accepted PUT. |

`options` is read-only catalog data: `agents` (with `turnSupported` and
`turnSupportedBySurface`), `terminalAgents` (with `available`), `providers`,
`models`, `agentCatalogs`, `efforts`, `modes` and `presets`. Harnesses whose
turn runner exists report `turnSupported: true` (`claude` and `opencode`); the
per-surface object keeps the phone/desk truth separate.

`providers` and `models` are derived from the active agent catalog
(`GET /api/v1/agent-catalog`): models are already filtered to providers whose
key is active, and `agentCatalogs` carries the full entry (providers with
`keyActive`, models with per-model `efforts`). Without catalog data (boot
before the first probe) the historical Claude static list is the fallback.
An agent whose CLI is not installed reports `available: false` there and
`status: "not_installed"` in its catalog entry; no probe is attempted until
the CLI appears.

The settings body also carries a top-level `catalogRevision`. It changes when
the catalog's provider/model data changes, without changing the settings
`revision`.

### Agent bindings

Every terminal agent has a persisted binding:

```json
"agent": {
  "agent": "opencode",
  "provider": "openai",
  "model": "openai/gpt-5.4",
  "effort": "high",
  "terminalAgentId": "opencode",
  "bindings": {
    "claude": { "provider": "anthropic", "model": "claude-sonnet-5-5", "effort": "medium" },
    "opencode": { "provider": "openai", "model": "openai/gpt-5.4", "effort": "high" }
  }
}
```

- `terminalAgentId` selects the catalog shown in Ajustes.
- `agent.agent` remains the actual turn runner (`claude` or `opencode`). It may
  differ from `terminalAgentId` only when that agent cannot run turns.
- `agent.provider/model/effort` mirror the runner's binding for old clients.
  A PUT that carries these legacy fields edits the runner's binding.
- A model that disappears from the catalog falls back to the first active
  model (with its provider and a valid effort); the settings file is rewritten,
  the settings `revision` increases and the `settings` SSE frame is emitted.

### PUT validation

The body accepts `theme`, `agent` and `baseRevision`. Every field is checked
against `options`:

- `theme.mode`, `theme.preset`, and 32-bit ARGB values in `theme.custom`.
- `agent.terminalAgentId` must be an available terminal agent. The visible
  selector is **"Agente de terminal"**; `agent.agent` is derived from it: it
  equals `terminalAgentId` when that agent is also a turn agent, otherwise
  `"claude"`. A PUT that carries `agent.agent` is still accepted for
  compatibility, but ignored when it disagrees with this derivation.
- `agent.bindings[agentId]` accepts a partial or full `{provider, model,
  effort}` merge. The provider must be active and the model must exist in that
  agent's catalog; effort must be offered by that model (or by the legacy
  global list when the model declares no per-model efforts). An agent whose
  catalog is still empty keeps an empty placeholder binding, so unrelated PUTs
  never fail while a CLI probe is running.
- `agent.provider`, `agent.model` and `agent.effort` are the legacy form of the
  runner's binding; valid values are persisted into
  `agent.bindings[agent.agent]`.
- `baseRevision`, when present, must match the stored revision; otherwise the
  answer is `409 STALE_REVISION`.

Bad input answers `400` with `code: "INVALID_SETTINGS"` and the dotted `field`
name (for a binding, e.g. `agent.bindings.opencode.model`). The rejected value
is never echoed or logged.

## Change notification

- `GET /api/v1/desk/stream` snapshot now carries a `settings` field and emits a
  `settings` event with the full body whenever any PUT is accepted.
- `GET /api/v1/app-settings/stream` is the phone-friendly equivalent; it uses
  `: ping` keepalives and closes with the client.
- Both streams also emit a `settings` frame when the agent catalog changes.
  The frame carries the new `catalogRevision` (and the repaired bindings, when
  a model disappeared), so clients refetch options without a settings PUT.

## Consumers

- Phone bubble turns and desk turns call the settings getter at turn start, so
  a PUT applies to the next turn without a server restart.
- The agent catalog (`docs/agent-catalog.md`) feeds `options.agentCatalogs`,
  `options.providers`, `options.models` and the binding repair.
- Renderer: theme edits apply to CSS variables; the "Agente de terminal"
  selector edits `agent.terminalAgentId`, and the server derives `agent.agent`
  from it. "Modelo del chat" edits the runner's binding (legacy
  `agent.model`).
- Project terminal and project handoff use `agent.terminalAgentId` when the
  request does not name an agent.
- Desk shell (Go) reads the theme on startup and again on `settings`.

## Privacy

Logs carry section counts and revisions only:
`[app-settings] updated sections=2 rev=8`. Setting values never reach the log.
