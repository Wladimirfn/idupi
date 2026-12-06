# Agent catalog

Per-agent provider/model/effort catalog for the shared app settings. It answers
"what can this terminal agent run?" from the CLIs and config files installed on
the PC, without reading credential files.

## Endpoints

Behind the same bearer token as every other `/api/v1` route.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/v1/agent-catalog` | Every agent plus `catalogRevision`. |
| GET | `/api/v1/agent-catalog/{agent}` | One agent (`claude`, `opencode`, `pi`, `codex`). |

List body:

```json
{
  "catalogRevision": 3,
  "agents": [
    {
      "id": "opencode",
      "label": "OpenCode",
      "available": true,
      "status": "ok",
      "stale": false,
      "refreshedAt": "2026-12-06T12:00:00.000Z",
      "providers": [{ "id": "openai", "label": "OpenAI", "keyActive": true }],
      "models": [
        {
          "id": "openai/gpt-5.4",
          "provider": "openai",
          "label": "gpt-5.4",
          "efforts": ["low", "medium", "high"]
        }
      ]
    }
  ]
}
```

Single-agent body: `{ "catalogRevision": 3, "agent": { ... } }`. Unknown ids
answer `404 NOT_FOUND`; non-GET answers `405`.

`status` is `ok` (both probes succeeded), `loading` (first attempt running),
`degraded` (a probe failed but last-good data is still served) or `error`
(both probes attempted and failed). `stale` means the cache is past its TTL and
a refresh is running in the background. `available` comes from the existing
PATH probe (`lib/agents.mjs`), not from auth.

## Adapters

| Agent | Providers (`keyActive`) | Models | Per-model efforts |
| --- | --- | --- | --- |
| `claude` | `claude auth status` → `loggedIn` only | static app-settings list + `~/.claude/settings.json` model (aliases resolved) | `claude --help` `--effort` enum; fallback `low, medium, high, xhigh, max` |
| `opencode` | `opencode auth list --format json` → provider `id`/`name` only | `opencode models` lines, filtered to active providers | `~/.cache/opencode/models.json` → `reasoning_options[type=effort].values` |
| `pi` | `pi auth check --provider <id> --json` → `status === "ready"` | `pi --list-models` rows | `thinking: yes` → `off, minimal, low, medium, high, xhigh, max`; else none |
| `codex` | `codex login status` | configured-only: `model` in `~/.codex/config.toml` | configured-only: `model_reasoning_effort` |

Models are filtered to providers whose `keyActive` is true. A model with no
effort declaration reports `efforts: []`.

## Caching

- Models TTL: 60 s. Auth TTL: 300 s.
- Reads are **stale-while-revalidate**: a stale entry answers immediately and
  refreshes in the background; the next read sees the updated data.
- Probes are **single-flight** per `(agent, resource)`. Concurrent reads share
  one CLI call.
- `catalogRevision` increases only when provider/model data actually changes.
  Subscribers receive the new snapshot; the app-settings store repairs any
  binding whose model disappeared.

## File watchers

Watchers exist to invalidate the cache quickly when the PC changes:

- OpenCode: `auth.json` (auth, mtime only), `~/.cache/opencode/models.json`
  (models).
- Pi: `models-store.json`, `models.json` (models), `auth.json` (auth, mtime
  only).
- Claude: `~/.claude/settings.json` (models), `~/.claude/.credentials.json`
  (auth, mtime only).
- Codex: `config.toml` (models), `auth.json` (auth, mtime only).

`fs.watchFile` compares **mtimes only**. Auth file contents are never opened,
parsed or logged. Events are debounced (250 ms) before one refresh runs.

## Settings integration

`GET /api/v1/app-settings` now carries:

- top-level `catalogRevision`;
- `agent.bindings[agentId] = { provider, model, effort }`;
- `options.agentCatalogs[agentId]` (the compact entry above), while legacy
  `options.providers` / `options.models` are derived from the active catalog;
- `options.agents[].turnSupported` (phone ∩ desk) plus
  `turnSupportedBySurface: { phone, desk }`.

`agent.agent` stays the actual turn runner (claude until the OpenCode chat
spike passes). `agent.provider/model/effort` mirror that runner's binding for
older clients. When a binding's model disappears, the server selects the first
active model, updates provider/effort, persists the settings file, bumps the
settings revision and emits the existing `settings` SSE frame — which now also
carries the new `catalogRevision`.

## Privacy

- Auth probes are CLI commands that print status. Only provider ids, labels and
  booleans survive; emails, org ids, connection ids and credential material are
  discarded and never returned or logged.
- Logs carry kinds and counts only:
  `[agent-catalog] refreshed revision=2 agents=4 providers=5 models=210`.
- Auth files are watched by mtime and never read.

## Tests

`test/agent-catalog*.test.mjs` use fake CLI runners, fixtures and fake
watchers. No real CLI is spawned by the unit suite.
