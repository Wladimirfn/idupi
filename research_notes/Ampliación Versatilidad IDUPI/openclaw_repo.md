# OpenClaw repository research for IDUPI versatility

- **Date:** 2026-12-17
- **Snapshot reviewed:** `openclaw/openclaw` commit `69abbb1333dc07fb227450085b0a078dbafa8ce8` (2026-12-17), package version `2026.12.14`.
- **Method:** shallow read-only clone at `C:\Users\elmas\AppData\Local\Temp\opencode\openclaw`; read only docs, manifests, license files and source layout. No OpenClaw CLI/gateway/install was run. No IDUPI source was changed; this note is the only file written.
- **Companion note:** `research_notes\Aprendizajes OpenClaw IDUPI\openclaw_skills.md` covers the local OpenClaw skills installation on this PC. This note covers the repository architecture, its extensibility model and reuse guidance.
- **Key rule for everything below:** the patterns are **re-implementation targets** for IDUPI's own architecture (zero-dependency Node server + Android app). No OpenClaw code, skill prose, docs text or assets should be copied into IDUPI. See §4 for the license boundary.

---

## 0. Executive summary

OpenClaw is a self-hosted personal/team AI assistant. One long-lived **Gateway** per host owns sessions, tools, events and channel connections; the Control UI, CLI, TUI, companion apps and **nodes** (paired devices) connect to it over WebSocket. The model-facing layer is an embedded agent runtime with a workspace of Markdown bootstrap files, policies, tools and skills.

Its extensibility model has four cleanly separated layers:

| Surface | What it is | Unit of extension |
|---|---|---|
| **Tool** | Typed action the model can call (`exec`, `browser`, `message`, …) | Core tool or plugin-registered tool |
| **Skill** | `SKILL.md` instruction pack teaching how/when to use tools | Markdown folder, no code loaded |
| **Plugin** | Runtime extension: registers capabilities, tools, channels, hooks, services, routes, CLI | Native plugin (code) or bundle (declarative content pack) |
| **Connector surfaces** | Ways to reach outside systems: channels, MCP servers, node device commands, bundles, CLI skills | Channel plugin / MCP server config / node / bundle |

Across the dimensions requested:

- **Skills:** `SKILL.md` (AgentSkills format), precedence-ordered roots, gating, snapshots, allowlists, optional learned-skill workshop with undo.
- **Tools:** built-in categories + policy layers (profiles, allow/deny, provider, sandbox, channel) with `deny` always winning; exec permission modes; tool hooks.
- **Connectors:** no first-class "connector" term. The equivalents are channels, plugins, MCP servers (stdio/SSE/HTTP), bundles (Agent Plugins/Codex/Claude/Cursor), and paired **nodes** that advertise device commands.
- **Multi-agent:** isolated agents (own workspace, `agentDir`, session DB), channel/conversation **bindings** with ordered routing tiers, team presets, native sub-agents, external harnesses over ACP, and code-mode Swarm.
- **Browser/computer control:** an isolated managed browser profile with a loopback control service and explicit "Take control" handoff; one typed `computer` tool (`computer.act` + `screen.snapshot`) with capability descriptors, frame-bound coordinates, structured refusals and no provider fallback.
- **Memory:** file-first (`MEMORY.md`, `USER.md`, daily notes, `DREAMS.md`) + SQLite index behind an exclusive memory-plugin slot, with write-time provenance, provenance-gated dreaming consolidation and a two-lane recall model.
- **Channels:** channel plugins own config, DM security/allowlists, pairing, session grammar, outbound send/threading and formatting; core owns the shared `message` tool, routing and session keys.
- **License:** repo is **MIT** (© 2026 OpenClaw Foundation). Most packages/apps are MIT. `skills/skill-creator` and `scripts/lib/codex-live-docker-security` ship **Apache-2.0** license text. `THIRD_PARTY_NOTICES.md` records incorporated third-party code (Blue Oak, ISC, BSD-2, MIT, Go BSD, public-domain SQLite). Some optional data/models/tools mentioned in docs carry separate terms (CC BY 4.0, LGPL/GPL, research licenses). MIT code can be reused with notice preservation, but IDUPI should re-implement patterns clean-room; branding/logo/trademark are not covered by MIT.

Top low-risk IDUPI opportunities (details in §5): a declarative **action/capability catalog + effective policy resolver**, **idempotency keys + capabilities handshake**, **untrusted-content provenance/taint**, **SKILL.md packs for IDUPI's own agents**, **file-first memory tiers + deterministic recall**, **subagent lifecycle limits**, and **frame-bound computer-use hardening**. Nothing requires importing OpenClaw's runtime, dependencies or plugin code.

---

## 1. Repository shape and stack

At the reviewed snapshot:

| Area | Size / role |
|---|---|
| `src/` | ~31.7k files — core: gateway, agents, channels, plugin SDK/runtime, memory, sessions, routing, mcp, security, etc. |
| `extensions/` | 189 directories — bundled/official plugins: channels, model providers, media/web providers, memory plugins, browser, computer-use, etc. |
| `skills/` | 52 bundled skill folders |
| `packages/` | 25 shared packages: `agent-core`, `ai`, `gateway-client`, `gateway-protocol`, `plugin-sdk`, `plugin-package-contract`, `net-policy`, `provider-runtime`, etc. |
| `apps/` | Android, iOS, macOS (+ MLX TTS), Linux, `swabble`, `shared` |
| `crates/` | Rust: gateway client, iroh FFI/node, node host |
| `ui/` | Main Control UI (browser app) |
| `docs/` | 1,437 Markdown docs — separates concept, tool, plugin, channel, gateway, security docs and per-reader-job indexes |
| `crates`, `qa/`, `test/`, `scripts/`, `.agents/`, `config/`, `deploy/` | Supporting runtime, QA, tests, automation and contributor tooling |

Stack: TypeScript monorepo with pnpm (`pnpm@12.15.0`), Node engines `>=24.16.0 <25 || >=26.1.0`; TypeBox protocol schemas → generated JSON Schema → Swift models; apps native per platform; some Rust crates.

Stated design philosophy (`VISION.md`): **core stays lean, optional capabilities should ship as plugins**; "plugin = ownership boundary, capability = shared core contract"; when several integrations ask for the same kind of capability, define a contract and let implementations be plugins. **Bundle-style plugins** (skills, MCP servers, config) are preferred when they can express the capability because their interface is smaller and the trust boundary is better. Memory is a special exclusive plugin slot (one memory plugin active at a time). Skills are increasingly published to ClawHub instead of bundled into core. Configuration is current-schema-only: breaking config changes must ship a `doctor` migration that explains, backs up and rewrites old shapes.

### 1.1 Gateway — the control plane

Source: `docs/concepts/architecture.md`, `docs/gateway/protocol/*`.

- A single long-lived **Gateway** owns all messaging surfaces and state. Control clients (macOS app, CLI, Control UI, automations) connect over **WebSocket** (default bind `127.0.0.1:18789`).
- **Nodes** (macOS/iOS/Android/headless) connect to the same WS server with `role: "node"` and explicitly declared caps/commands/permissions. Nodes are peripherals, not gateways: channel messages always land on the Gateway, never on a node.
- **Wire protocol:** text JSON frames. First frame must be `connect` (any non-connect/non-JSON first frame hard-closes). Then:
  - Request: `{type:"req", id, method, params}` → `{type:"res", id, ok, payload|error}`
  - Event: `{type:"event", event, payload, seq?, stateVersion?}`
- `hello-ok.features.methods/events` is discovery metadata. Events are not replayed; clients must refresh on gaps.
- Side-effecting methods (`send`, `agent`) require **idempotency keys**; the server keeps a short-lived dedupe cache.
- **Pairing/trust:** all WS clients carry a device identity; new IDs need pairing approval and receive a device token; connects sign a `connect.challenge` nonce (signature payload v3 binds platform/device family). Loopback local connects can auto-approve; LAN/tailnet/non-local always need explicit approval. Gateway auth applies to all connections. Identity-bearing auth modes (Tailscale Serve, trusted-proxy) exist as additive options.
- **Typed protocol:** TypeBox schemas define the protocol; JSON Schema and Swift models are generated from them.
- **Timing/shutdown:** one `GatewayScheduler` for maintenance/cron wakes; plugins get a versioned `PluginServiceSchedulerV1` with `beginClose()`/`stop()`; durable stores keep deadlines and reconstruct schedules on startup.
- **Remote access:** Tailscale/VPN preferred, SSH tunnel alternative; TLS + optional pinning.
- **Automation layer** (`docs/automation/*`): cron jobs, operator hooks (`HOOK.md` + colon event names such as `command:new`), webhooks and MCP events, standing orders, plus heartbeat/cron wakeups. Webhooks are Gateway HTTP endpoints.

### 1.2 Agent runtime and workspace

Source: `docs/concepts/agent.md`, `docs/agent-runtime-architecture.md`, `docs/openclaw-agent-runtime.md`, `docs/concepts/agent-workspace.md`.

- One embedded agent runtime under `src/agents/`; model/provider transport under `src/llm/`; reusable loop in `packages/agent-core/`; plugin contracts via `openclaw/plugin-sdk/*` barrels. Plugins must not import `src/**` internals.
- Each configured agent owns:
  - a **workspace** directory (default `~/.openclaw/workspace`),
  - a state directory **`agentDir`** (auth profiles, model registry, per-agent config),
  - a per-agent **SQLite session store** (`~/.openclaw/agents/<agentId>/agent/openclaw-agent.sqlite`; legacy JSONL transcript files remain as migration/export inputs).
- Workspace bootstrap files injected on the first turn of a session: `AGENTS.md` (operating instructions + memory), `SOUL.md` (persona/boundaries), `IDENTITY.md`, `USER.md`, `BOOTSTRAP.md` (one-time first-run ritual), optional `MEMORY.md`. Blank skipped; large files trimmed/truncated with a marker. `openclaw setup` seeds defaults.
- The workspace is the **default cwd, not a hard sandbox**; absolute paths can reach the host unless sandboxing is enabled.
- Built-in core tools (`read`, `exec`, `edit`, `write`, …) are always present, subject to tool policy. `AGENTS.md`'s `## Tools` section is guidance only — it does not control which tools exist.
- Streaming steering: inbound messages mid-run steer the current run by default (`/queue steer`), with `/queue followup`, `/queue collect`, `/queue interrupt` alternatives.
- Runtime selection: built-in runtime id `openclaw`; plugin harnesses register others (e.g. `codex`); `agentRuntime.id` can be model/provider-scoped; `auto` prefers a registered harness only when it supports the exact provider route.

### 1.3 State and paths (default)

| Path | Holds |
|---|---|
| `~/.openclaw/openclaw.json` | Config |
| `~/.openclaw/state/openclaw.sqlite` | Shared runtime state DB |
| `~/.openclaw/agents/<agentId>/agent/openclaw-agent.sqlite` | Per-agent auth profiles, model state, session rows |
| `~/.openclaw/agents/<agentId>/sessions/` | Legacy/archive transcripts |
| `~/.openclaw/credentials/` | Provider/channel credentials outside auth profile store |
| `~/.openclaw/workspace/` | Default agent workspace (extra agents: `workspace-<agentId>`) |

---

## 2. Extensibility model in detail

### 2.1 Plugins and the capability model

Sources: `docs/tools/plugin.md`, `docs/plugins/architecture.md`, `docs/plugins/manifest.md`, `docs/plugins/sdk-overview.md`, `docs/plugins/bundles.md`, `docs/plugins/adding-capabilities.md`.

**Four-layer load pipeline** (`docs/plugins/architecture.md`):

1. **Manifest + discovery** — configured paths, workspace roots, global plugin roots, bundled plugins. Native plugins require `openclaw.plugin.json` in the plugin root; discovery also recognizes bundle manifests.
2. **Enablement + validation** — enabled/disabled/blocked, allow/deny lists, exclusive slots (memory, context engine).
3. **Runtime loading** — native plugins load in-process and call `register(api)` to register into a central registry; managed instances load JS/compile TS; compatible bundles are normalized into registry records **without importing runtime code**.
4. **Surface consumption** — the rest of OpenClaw reads the registry to expose tools, channels, provider setup, hooks, HTTP routes, CLI commands and services.

The important boundary: manifest/config validation works from **metadata without executing plugin code**; runtime behavior comes from `register(api)`; the registry is published only after a complete generation is ready. Failed registrations remain visible in diagnostics after rollback and do not block healthy plugins.

**Native capabilities** (`api.register*`):

| Capability | Example registrars |
|---|---|
| Text inference | `registerProvider` |
| CLI inference backend | `registerCliBackend` |
| Embeddings | `registerEmbeddingProvider` |
| Speech / realtime transcription / realtime voice | `registerSpeechProvider`, `registerRealtimeTranscriptionProvider`, `registerRealtimeVoiceProvider` |
| Media understanding / transcript sources | `registerMediaUnderstandingProvider`, `registerTranscriptSourceProvider` |
| Image / music / video generation | `registerImageGenerationProvider`, `registerMusicGenerationProvider`, `registerVideoGenerationProvider` |
| Web fetch / web search | `registerWebFetchProvider`, `registerWebSearchProvider` |
| Channel / messaging | `registerChannel` |
| Gateway discovery | `registerGatewayDiscoveryService` |
| Migration | `registerMigrationProvider` |

Beyond capabilities, plugins register tools, commands, hooks (`api.on("before_tool_call", …)` etc.), HTTP routes, Gateway methods, services, CLI commands and background lifecycle through the SDK (`api.runtime.*` helpers, `openclaw/plugin-sdk/*` subpaths). Plugin **shapes**: `plain-capability`, `hybrid-capability`, `hook-only`, `non-capability`. The API itself is **experimental** — all SDK subpaths, channel/provider contracts, hooks and UI APIs can change between releases; plugins are expected to pin host versions.

**Bundles** (`docs/plugins/bundles.md`): installable content packs in Agent Plugins, Codex, Claude and Cursor formats. OpenClaw detects them and maps supported content into native features: skill roots (incl. Claude `commands/`, `agents/`, `output-styles/`, Cursor `commands/` as skill roots), hook packs (`HOOK.md` + `handler.ts/js`), MCP server configs, env contract (`PLUGIN_ROOT`, `PLUGIN_DATA`), LSP defaults, Claude `settings.json` defaults, starter prompts. Bundles are *not* native plugins: narrower trust boundary, no in-process capability registration.

**Install sources and trust** (`docs/tools/plugin.md`): ClawHub (default for public packages), npm, git, local path/link, Claude-compatible marketplace. Treat installs as running code; prefer pinned versions; non-trusted sources need `--force` in noninteractive installs after review. `security.installPolicy` can run a trusted local policy command to allow/warn/block; operator warnings are surfaced in the Control UI. Config lives under `plugins.entries.<id>.config`; `plugins.allow`/`plugins.deny` gate loading; plugin-management commands apply changes to a running local Gateway without restart (hybrid reload by default).

**Contributor rule** (`docs/plugins/adding-capabilities.md`):
- Core owns request/response types, provider registry/resolution, fallback behavior, config schema and runtime helper surface.
- Vendor plugin owns vendor API calls/auth/normalization and registers the capability.
- Feature/channel plugins call `api.runtime.*` helpers and never call a vendor implementation directly.
- Define the capability first when more than one vendor could implement it; no channel/tool imports vendor code directly.

### 2.2 Skills

Sources: `docs/tools/skills.md`, `docs/tools/skill-workshop.md`, `docs/tools/self-learning.md`, `docs/tools/creating-skills.md`; earlier local findings in `Aprendizajes OpenClaw IDUPI/openclaw_skills.md`.

- A skill is a directory with `SKILL.md`: YAML frontmatter + Markdown body. Follows the **AgentSkills** spec; `name` and `description` are required; `name` (not the folder path) is the identity used for collisions, slash command and allowlists. Body can use `{baseDir}` for the skill folder path.
- Optional frontmatter keys change runtime behavior: `homepage`, `license`, `allowed-tools`, `user-invocable` (default true), `disable-model-invocation` (keeps instructions out of normal prompt, slash-only), `command-dispatch: tool` + `command-tool` + `command-arg-mode` (slash command bypasses the model), `metadata` (OpenClaw block incl. emoji, install hints, gating).
- **Precedence (highest wins):** workspace `<workspace>/skills` → project agent `<workspace>/.agents/skills` → personal `~/.agents/skills` → managed `<state-dir>/skills` → workshop skills per-agent → bundled/custodian → extra dirs + plugin skills. Grouped layouts supported: discovery finds `SKILL.md` up to 6 levels deep under a root; finding one stops traversal below it. Collisions are reported per root (workspace/project overriding bundled is a warning; identical content stays silent).
- **Gating at load time:** `metadata.openclaw.requires.{bins,anyBins,env,config}`, `os`, `always`, `primaryEnv`, plus `skills` config and per-agent allowlists (`agents.defaults.skills`, `agents.entries.*.skills`; explicit entries replace, not merge).
- **Snapshots/refresh:** eligible skills are snapshotted at session start; a watcher refreshes, with a periodic safety rescan; explicit install/update/config actions rescan immediately. Symlink containment is enforced (SKILL.md realpath must stay in the skill directory).
- **Context cost discipline:** description is the trigger/routing surface; load body on use. `docs/tools/skills.md` has a "Token impact" section; skill authoring favors concise procedures with detail in `references/`.
- **Skill Workshop / self-learning:** the bundled `skill-workshop` plugin lets an agent save **learned skills** for itself. Every change applies immediately, saves the previous version first and is undoable; drafts/`propose` mode exist; unused learned skills archive after 30 days; "skill diet" shrinks oversized learned skills. Facts about the user/world belong in memory; codebase conventions belong in repository docs/`AGENTS.md`. Background self-learning reviews run after accumulated model iterations (threshold 10 since last review), never block the reply.
- **Authoring/validation:** bundled `skills/skill-creator` ships `quick_validate.py` (frontmatter/name/description checks), a packaging script and tests; its own license is Apache-2.0 (`skills/skill-creator/license.txt`).

### 2.3 Tools and tool policy

Sources: `docs/tools/index.md`, `docs/gateway/sandbox-vs-tool-policy-vs-elevated.md`, `docs/tools/permission-modes.md`, `docs/tools/exec-approvals.md`, `docs/tools/permission-modes.md`, `docs/plugins/hooks.md`.

- **Built-in tool categories** (representative): runtime (`exec`, `process`, `terminal`, `code_execution`), files (`read`, `write`, `edit`, `apply_patch`), human input (`ask_user`, `secrets`), web (`web_search`, `web_fetch`), browser (`browser`), operator UI (`screen`, `theme`), session progress (`progress_card`), messaging (`message`), sessions/agents (`sessions_*`, `agents_wait`, `subagents`, `session_status`, goal tools), automation (`automations`), gateway/nodes (`gateway`, `nodes`), plugin lifecycle (`plugins`), media (`view_image`, `image_generate`, `music_generate`, `video_generate`, `tts`), large catalogs (`tool_search`, `tool_describe`, `dispatch_action`).
- The model only sees tools that survive the **active profile, allow/deny policy, provider restrictions, sandbox state, channel permissions and plugin availability** (`docs/tools/index.md`).
- **Three separate controls** (`sandbox-vs-tool-policy-vs-elevated.md`):
  1. **Sandbox** decides *where* tools run (`off` / `non-main` / `all`; workspaceAccess `none`/`ro`/`rw`).
  2. **Tool policy** decides *which tools exist/can be called*: profile → provider profile → global/per-agent allow/deny → provider allow/deny → sandbox tool policy. `deny` always wins; a non-empty `allow` blocks everything else. Tool policy filters names; it does not inspect side effects inside `exec`. Audit log entries (`agents/tool-policy`) record when policy removes tools.
  3. **Elevated** is an exec-only escape hatch from sandboxing; it never grants extra tools or bypasses allow/deny.
- **Exec permission modes** (`tools.exec.mode`): `deny`, `allowlist`, `ask` (ask on miss), `auto` (allowlist + automatic reviewer for eligible misses with allow/deny/ask verdicts), `full`. `openclaw approvals get` / `exec-policy show` inspect effective policy. `strictInlineEval` is a separate opt-in.
- **Hooks** (`docs/plugins/hooks.md`): three hook systems — typed plugin hooks (`api.on("before_tool_call", …)`, `before_agent_reply`, message/delivery, gateway/install lifecycle) that can observe, rewrite, block or require approval; internal operator hooks (`HOOK.md` + colon events); webhooks (Gateway HTTP endpoints).
- **Large catalogs:** Tool Search / Code Mode keep many tool schemas out of the prompt: search, describe and invoke via handles rather than sending every schema to the model.
- **Attempt/retry hygiene:** tools have approval/abort semantics, and the runtime exposes per-tool call hooks for policy enforcement.

### 2.4 Channels

Sources: `docs/channels/index.md`, `docs/channels/channel-routing.md`, `docs/plugins/sdk-channel-plugins.md`, `docs/concepts/architecture.md`.

- **34 catalog entries** at this snapshot: A2A, Buzz, ClickClack, Discord, Feishu, Google Chat, iMessage, IRC, LINE, Matrix, Mattermost, MS Teams, Nextcloud Talk, Nostr, QQ Bot, Raft, Reef, Signal, Slack, SMS, Synology Chat, Telegram, Tlon, Twitch, WebChat (core), WeChat, WeCom, WhatsApp, X/Twitter, Yuanbao, Zalo, Zalo ClawBot, Zalo personal, and the Voice Call plugin (telephony via Plivo/Telnyx/Twilio). Entries are labeled bundled plugin, included in core, official plugin, or external plugin.
- **Contract split** (`sdk-channel-plugins.md`): channel plugins do **not** implement separate send/edit/react tools — core provides one shared `message` tool and owns prompt wiring, outer session-key shape, generic `:thread:` bookkeeping and dispatch (including agent group-thread participant selection, follow-up rounds, turn budgets).
  - **Channel plugin owns:** config/account resolution and setup wizard, security (DM policy + allowlists), pairing/DM approval flow, session grammar (provider conversation ids → base chat, thread ids, parent fallbacks), outbound send (text/media/polls), threading, heartbeat typing signals, formatting contract (`agentPrompt.inboundFormattingHints`), message guidance, native question-input mode.
- **Routing is fixed host policy, not model choice.** Replies route back to the originating channel. Routing bindings match in tier order (most-specific first): exact peer → parent peer → peer wildcard → guild+roles → guild → team → account → channel → fallback owner. All specified fields in a binding must match (AND). First binding in config order wins within a tier. A binding omitting `accountId` matches only the default account; use `accountId: "*"` for channel-wide. With multiple agents and no explicit owner, unmatched traffic is left undispatched rather than given to an arbitrary agent.
- **Session keys:** DMs collapse to `agent:<agentId>:main` by default (`session.dmScope`: `main` default, `per-peer`, `per-channel-peer`, `per-account-channel-peer`); groups `agent:<agentId>:<channel>:group:<id>`; channels/rooms `agent:<agentId>:<channel>:channel:<id>`; threads append `:thread:<threadId>` (Slack/Discord) or embed `:topic:<topicId>` (Telegram forums).
- **Security defaults:** inbound messages are untrusted input; DM-capable channels pair unknown senders by default (`openclaw pairing approve <channel> <code>`). Group/channel behavior varies by channel; access groups, allowlists, bot-loop protection for bot-authored inbound messages, ambient room events.
- **Untrusted-room example** (`channels/index.md` group join introductions): room titles/topics/history are third-party content wrapped as untrusted external content; the introduction turn runs with **no tools at all**, is bounded to 60 seconds, never runs in DMs, never bypasses channel access policy, and posts once per room per durable claim (90-day lifetime).
- **WebChat** is the internal Control UI channel over the Gateway WS API (included in core, not a configurable outbound channel).

### 2.5 Connectors (what OpenClaw calls them, and which surfaces exist)

OpenClaw has no entity named "connector". The capability is composed from:

| Need | OpenClaw surface | Notes |
|---|---|---|
| Talk to messaging services | **Channel plugins** | 34 catalog entries; channel plugin owns transport/session grammar/outbound |
| Reuse another program's tools | **MCP servers** (`mcp.servers`) | Streamable HTTP, SSE, Stdio; headers/env/OAuth/TLS/timeouts/tool filters; tools go through the same tool-profile and policy controls; approvals apply. Failed servers keep last-successful tool catalog visible while background recovery runs; retry backoff 30 s doubling to 10 min; native OAuth failures wait for credential change. Reverse direction: `openclaw mcp serve` exposes OpenClaw channel conversations to an MCP client. |
| Install third-party content safely | **Bundles** (Agent Plugins/Codex/Claude/Cursor) | Maps skills, commands, hook packs, MCP config, LSP/settings defaults; no in-process capability registration |
| Reach hardware/desktop on another machine | **Nodes** | Companion device with `role: "node"`, pairing, explicit caps/commands/permissions; commands like `camera.*`, `screen.record`, `location.get`, `computer.act`, `canvas.*`; node-hosted MCP servers, skills and local model inference; node command allowlists/dangerous-command opt-ins |
| Add deep runtime integrations | **Native plugins** | Cross-ref migrations (Claude/Hermes), providers (189 extensions), gateway discovery, media providers, etc. |
| Wrap CLIs as usable knowledge | **Skills** | 52 bundled skills that teach agents commands (e.g. `github`, `notion`, `1password`, `tmux`, `peekaboo`) |
| Discover/install community items | **ClawHub** | Public catalog for skills, plugins and Templates |
| Let an outside service trigger work | **Automation webhooks / cron / hooks / MCP events** | Gateway HTTP webhook endpoints, operator hooks, scheduled jobs |

### 2.6 Multi-agent

Sources: `docs/concepts/multi-agent.md`, `docs/channels/channel-routing.md`, `docs/tools/subagents.md`, `docs/tools/acp-agents.md`, `docs/concepts/agent-runtimes.md`, `docs/concepts/delegate-architecture.md`, `docs/tools/swarm.md`, `docs/concepts/agents-and-templates.md`.

- **Agent = isolated scope**: workspace, `agentDir` (auth profiles, model registry, per-agent config), session store. Never reuse `agentDir` across agents. Default single agent is `main`, main session key `agent:main:main`; additional agents via `openclaw agents add <id>` (flags: `--role`, `--workspace`, `--model`, `--agent-dir`, `--bind`, `--non-interactive`). Creation provenance recorded (`operator` / `agent` / `template`); an agent-created agent requires operator approval.
- **Bindings** map channel accounts/conversations to agents using the routing tier order in §2.4. Multiple channel accounts per agent and many agents in one Gateway are supported.
- **Team preset**: chief-of-staff `coordinator` + `researcher`, `writer`, `reviewer`, each with its own workspace/identity. `subagents.allowAgents` controls explicit spawn targets; `delegationMode: "prefer"` is prompt guidance, not a scheduler. Role instructions require human approval before external sends, publication, purchases, deletion or production changes.
- **Native sub-agents** (`docs/tools/subagents.md`): each runs in its own session `agent:<agentId>:subagent:<uuid>`, announces its result back to the requester, is isolated by default (session separation, optional sandboxing), and **does not get session or message tools by default**. `sessions_spawn` supports task, label, agentId, model, thinking, runtime, context (`fork` copies requester transcript; default isolated), run timeout, thread binding, mode, cleanup, sandbox, visible sessions, worktree. Configurable nesting depth, per-agent spawn limits, announce chain, concurrency/recovery/cascade stop. Run ends; session does not. Persistent visible sessions are interactive and lose the built-in sub-agent tool denies. Parent is expected to verify results, not spawn children to duplicate/cross-check.
- **External harnesses:** ACP (Agent Client Protocol) runs Claude Code, Cursor, Copilot, Droid, OpenCode, Gemini CLI and other acpx harnesses through an ACP backend plugin; sessions are bindable to conversations and support runtime controls. CLI backends are a separate path (local CLI runs normal turns as model runtime, no ACP controls). Native Codex app-server plugin is its own path.
- **Swarm** (`docs/tools/swarm.md`): code-mode script (`Promise.all`, loops, `if`) fans out collector sub-agents with structured `outputSchema` results, `groupId` batching, bounded concurrency (defaults include maxConcurrent 32), progress and stop; no graph DSL or workflow file.
- **Delegate architecture** (`docs/concepts/delegate-architecture.md`): named organizational agent with its own identity, never impersonating a human. Tiers: (1) Read-Only + Draft, (2) Send on Behalf, (3) Proactive. Hard blocks, tool restrictions, sandbox isolation and audit trail come **before** credentials/identity-provider access.
- **Per-agent sandbox/tool config**: each agent entry can set its own `sandbox` (mode/scope/docker setup) and `tools.allow`/`tools.deny`.
- **Templates**: ready-made agent packaged with identity/instructions/skills/plugins/automations; a portable `CLAW.md` format with declared workspace files; install is previewed and consented.
- Also relevant: `docs/concepts/parallel-specialist-lanes.md`, per-agent memory vaults in the `memory-wiki` plugin, cross-agent memory search controls.

### 2.7 Browser and computer control

Sources: `docs/tools/browser.md`, `docs/tools/browser-control.md`, `docs/nodes/computer-use.md`, `docs/nodes/index.md`, `docs/tools/screen.md`, `docs/tools/browser/*` (nine subpages), `docs/releases/2026.8.1/browser-and-computer-use.md`.

**Managed browser** (`docs/tools/browser.md`):

- OpenClaw can run a **dedicated agent-only Chrome/Brave/Edge/Chromium profile** through a local control service inside the Gateway (loopback only), isolated from the user's own browser. The `openclaw` profile never touches the personal profile.
- Agent capabilities: direct tab control (list/open/focus/close), actions (click/type/drag/select), snapshots, screenshots, PDFs, question answering over readable page text without returning a full snapshot; Playwright-backed profiles stage downloads in a managed downloads directory and return `{url, suggestedFilename, path}` metadata.
- Bundled `browser-automation` skill teaches the snapshot → stable tab → stale-ref → manual-blocker recovery loop.
- **Browser handoff**: Control UI Browser panel has **Take control / Release control** to pause agent input for sign-ins, 2FA, CAPTCHAs, private Chrome settings.
- Profiles: `openclaw` managed, `user` attaches to the real signed-in Chrome via Chrome DevTools MCP (explicitly chosen), `chrome`, plus named multi-profiles (`work`, `remote`, …). Config includes SSRF policy, ports/reachability, screenshot-vision support for text-only models, binary search order; isolation guarantees documented.
- On macOS, copying cookies from a Chrome-family profile into a managed profile is an explicit opt-in; only selected cookies are copied — local storage/IndexedDB stay behind; the managed browser keeps its own user-data directory.
- **Control API** (`browser-control.md`): small loopback HTTP API, **opt-in** via `OPENCLAW_EAGER_BROWSER_CONTROL_SERVER=1` (otherwise tools/CLI still work but nothing listens); status/doctor/start/stop/reset-profile, profiles, tabs, snapshot/screenshot/screencast, `/navigate`, `/act`, `/operator/input`, file-chooser/dialog hooks, downloads, permissions, console/errors/requests/dialogs/PDF/trace/highlight, cookies/storage state, offline/headers/credentials/geolocation/media/timezone/locale/device settings. Snapshot refs are short-lived and stale refs are refused.

**Computer use** (`docs/nodes/computer-use.md`):

- A single built-in **`computer`** tool lets an agent see and control the Gateway desktop or a paired node desktop. Both hosts use the same **`computer.act`** and **`screen.snapshot`** contracts; a provider descriptor advertises the supported action/target/observation/delivery families. Unavailable actions return a **structured refusal** listing currently available actions.
- Selection: `target: "gateway"` or `target: "node"`; later calls retain the host unless explicitly changed; missing Gateway provider never silently redirects input to a node; cloud sessions keep a fixed desktop and reject host overrides.
- Actions: `screenshot` (returns `frameId`), pointer/scroll/keyboard actions, `wait`; v2 window/element/browser families (`list_apps`, `list_windows`, `get_accessibility_tree`, `get_window_state`, `launch_app`, `set_value`, `browser_*`, recording/trajectory) where the provider advertises them. Coordinate actions must echo `frameId` and a matching `screenIndex`/display identity; stale or guessed tokens from another frame/display are rejected.
- **No fallback:** switching providers closes the old execution surface and rotates the generation; provider selection never falls back per action. A failure becomes `unavailable` rather than silently trying another provider.
- **Trust model:** the Gateway is the authorization chokepoint; the driver is a "dumb effector". Gates combine exposed tool, armed command allowlist, approved device/command pairing, node-local provider enablement, and OS permissions (Accessibility + Screen Recording on macOS; `cua-computer` plugin on Windows/Linux). Screenshots are **model-only** and never auto-delivered to the chat channel; on-screen content is treated as untrusted input, with a prompt warning not to follow on-screen instructions that conflict with the user's request.
- **High-risk families** are classified before dispatch (forced app termination, browser navigation/downloads/file inputs, recording start, trajectory replay, desktop-scope escalation), while ordinary observation/input stay distinct. Provider-owned daemons/sockets stay outside the model contract; opaque resource handles are per-execution.
- **Take control handoff:** taking control in a Desktop panel pauses agent input and cancels pending input; agent can still observe; resuming requires explicit `computer` `take_control`, which invalidates earlier coordinate/window/browser observations.

**Nodes / device commands** (`docs/nodes/*`): camera capture, screen recordings, `location.get`, SMS on Android, device/personal-data helpers, node-hosted MCP servers/skills/local inference, file transfers, pairing/status, command policy and permission map. `screen` tool is different: it arranges the Control UI panes (split/focus/sidebar/terminal/browser panel), not screenshot capture.

### 2.8 Memory

Sources: `docs/concepts/memory.md`, `docs/concepts/memory-architecture.md`, `docs/concepts/memory-provenance.md`, `docs/concepts/dreaming.md`, `docs/concepts/memory-search.md`, `docs/concepts/active-memory.md`; `VISION.md`.

- **Exclusive plugin slot:** memory is a plugin slot where only one memory plugin is active at a time; `memory-core` is the default. Other options exist (`memory-lancedb`, `memory-wiki`, `memory-honcho`) and can own their storage. Automatic pre-compaction memory flush passes the source turn's memory audience/sandbox state; each plugin implements its own flush.
- **No hidden state:** the model remembers what is written to files in the agent workspace: `USER.md` (compact user profile, imperative directives), `MEMORY.md` (curated durable non-profile facts/decisions, loaded at session start within budget), `memory/YYYY-MM-DD.md` (episodic daily notes; today's/yesterday's load on bare `/new`/`/reset`; otherwise indexed), `DREAMS.md` (dream diary + sweep summaries for humans, never injected).
- **Tiers**:

| Tier | Surface | Written by | Injected |
|---|---|---|---|
| Instructions | `AGENTS.md`, workspace instructions | Human only | Always at session start |
| Curated core | `MEMORY.md`, `USER.md` | Dreaming consolidation; direct user request | Session start, if provenance-eligible and within budget |
| Episodic | `memory/YYYY-MM-DD.md`, transcripts | Agent during work; memory flush; transcript capture | On recall only |
| Prospective | Standing intents (SQLite), cron jobs | `intent` tool; scheduled tasks | Only when a trigger fires |
| Review | `DREAMS.md`, dreaming reports | Dreaming phases | Never; human reading |

- **Provenance is the write-time security boundary**: every index entry carries an origin class from a closed set — `owner` (typed by owner in a trusted channel), `agent` (derived by the agent from owner content), `untrusted` (external: web pages, tool output, non-owner group participants), `system` (runtime instructions: heartbeat, cron) — plus session kind (interactive, cron, heartbeat, sub-agent), timestamp and supersession key. Unclassifiable content is conservatively `untrusted` or `system`, never `owner`.
- **Hygiene rules:** cron/heartbeat/sub-agent sessions do not produce durable memory candidates; recalled content injected from memory is structurally marked and never re-extracted (recall-loop prevention). Network-tainted tool output taints the rest of the turn; memory classification treats the following assistant messages as untrusted even in an owner turn.
- **Write path:** one primary writer — a scheduled background **dreaming** sweep (enabled by default) with light/REM staging and a deep phase with two sequential gates:
  1. **Rule-based check:** weighted signals (retrieval relevance, recall frequency, query diversity, recency, multi-day recurrence, conceptual richness) must pass thresholds; `untrusted`/`system` are excluded structurally before any prompt is built.
  2. **Bounded consolidation model turn:** receives gated candidates + current `MEMORY.md`; merges duplicates, retires superseded entries via supersession keys, keeps entries compact, preserves daily-note anchors. Output accepted only if structurally valid, within bootstrap budget, and not losing more than a bounded fraction of existing entries; otherwise fallback to append-only. Rewrites use **optimistic concurrency** (content hash rechecked immediately before atomic rename), store the pre-image, and append a human-readable summary to `DREAMS.md`. Pre-compaction flush feeds the episodic tier so compaction cannot erase unwritten context.
- **Recall — two lanes:**
  - **Lane 1 (always on, zero model calls):** bootstrap injection of eligible `MEMORY.md`/`USER.md`; ranked `memory_search` (hybrid relevance × exponential recency decay with 30-day half-life × importance multiplier 1–10 assigned at write time); trigger injection from trailing annotations (`<!-- trigger: … -->`, `<!-- importance: N -->`) — fast lexical/vector prefilter, score ≥ 0.65, at most 3 per turn, **only curated-tier entries** (daily notes/transcripts never auto-inject).
  - **Lane 2 (escalation):** an Active Memory sub-agent runs by default only when (1) the message shows recall intent and (2) Lane 1 produced no strong hit; can search/read across history (incl. cross-conversation recall when enabled). `mode: "always"` or `"off"` overrides.
- **Project-scoped memory:** entries get a trailing project annotation `<!-- project: <normalized git origin> -->` (normalized `origin` remote; no origin → absolute root). Sessions keep up to four active project keys most-recent-first (ephemeral); ranked search boosts entries from active repos, mildly demotes other-repo entries, and trigger injection only matches entries whose project keys are all active. `USER.md` and standing intents are user-level, never project-scoped.
- **Action-sensitive memories:** notes that affect what the agent should do later record when/under what condition they apply, expiry/unlock condition, what to avoid, and source/owner authority. Memory preserves approval context but does not enforce policy — approvals/sandboxing/cron are the hard controls.
- **Search engine:** default SQLite index with hybrid keyword + vector search; PostgreSQL agent DB supported by `memory-core` (engine-local ranking; install `unaccent`/`pg_trgm`/`vector` as needed; keyword-only mode available). Forgetting removes indexed text + vectors with source rows; `memory reset` clears derived data while preserving files/sessions; `memory index` rebuilds. Every reply-path memory step has a timeout/fallback — **failures never block replies**.
- Provider-specific memory search/persistence through the plugin slot; `openclaw memory` CLI has status/reset/index/forget-style management; importing Markdown memory from Codex/Claude Code/Hermes is supported.

---

## 3. Licensing and what may or may not be copied

### 3.1 What the repository says

| Item | Finding |
|---|---|
| Root `LICENSE` | **MIT License**, "Copyright (c) 2026 OpenClaw Foundation" |
| `package.json` | `"license": "MIT"`, name `openclaw`, version `2026.12.14` |
| `README.md` / `docs/reference/credits.md` | "MIT — OpenClaw Foundation. See `THIRD_PARTY_NOTICES.md` for incorporated or adapted code." |
| Sub-directory `LICENSE` files | Mostly the same MIT license (`packages/ai`, `packages/gateway-client`, `packages/gateway-protocol`, `extensions/facetime`, `extensions/typesafe`, `extensions/beam/packet-contract`, `apps/swabble`, `crates/openclaw-iroh-ffi`). `package.json` license fields exist only for a handful of packages (MIT); most package/extension manifests have no `license` field, so the root license governs. |
| Non-MIT license files in repo | `skills/skill-creator/license.txt` = **Apache-2.0** (full license text, no filled copyright line); `scripts/lib/codex-live-docker-security/LICENSE` = **Apache-2.0** (+ `NOTICE`); `apps/linux/src-tauri/updater-plugin` carries both MIT and Apache-2.0 texts/SPDX; `apps/ios/ThirdParty/ESPProvision/LICENSE` third-party. |
| `THIRD_PARTY_NOTICES.md` | Lists code "incorporated into OpenClaw source, beyond normal package-manager dependency metadata": Blue Oak Model License 1.0.0 (`tar`, `chownr`, `minipass`, `yallist`), ISC (`@isaacs/fs-minipass`, `minizlib`), BSD-2-Clause (`entities`), MIT (`qrcode`, `dijkstrajs`, `pngjs`, Pi/pi-mono `@earendil-works/pi-tui`, GitHub Octicons, Lucide icons/ISC + Feather MIT, Hermes Agent repetition-guard adaptation, Beam cleaner), public-domain SQLite, Go runtime BSD-3-Clause. |
| App notices | `apps/android/THIRD_PARTY_LICENSES/` bundles 31 license files for Android app dependencies; iOS has in-app license documents and third-party notices. These are separate dependency notices, not code IDUPI should copy. |
| Contribution terms | No CLA/DCO/sign-off requirement text was found in `CONTRIBUTING.md` or `contributing/` (searched). `CONTRIBUTING.md` focuses on PR rules, source dependencies, tests and review; repository metadata is MIT. |
| Trademark/brand | No project trademark or brand-usage policy file was found in the repo snapshot. MIT covers the code; it does not grant rights to the OpenClaw name, logo, or to imply endorsement. |
| Separate terms noted in docs (not necessarily shipped in the repo) | `docs/plugins/geolocation.md`: default DB-IP City Lite database is **CC BY 4.0** (attribution required in every response; downloaded at runtime, not redistributed); plugin code/`maxmind` reader MIT. `docs/plugins/google-meet/transports.md`: SoX is `LGPL-2.0-only AND GPL-2.0-only`; BlackHole is GPL-3.0 — "if you build an installer or appliance that bundles BlackHole ... review licensing or get a separate license". `docs/providers/fish-audio.md`: downloadable S2 Pro weights use the Fish Audio Research License (separate commercial terms). `docs/plugins/onnx.md`: model licenses/sources vary. |
| Repo source scan | A tracked-source grep for GPL/AGPL/SSPL/LGPL license headers outside `THIRD_PARTY*`/`LICENSE*`/lockfile paths returned no hits; core source files are under the repo's MIT notice. |

### 3.2 Practical reuse matrix for IDUPI (Apache-2.0)

| What | May it be copied/reused? | Conditions / notes |
|---|---|---|
| OpenClaw core code under MIT (most of `src/`, `packages/`, `extensions/`, `apps/`, docs) | **Legally compatible** with Apache-2.0 if MIT terms are met | Keep the MIT copyright notice + permission text in distributions/substantial portions (IDUPI `NOTICE` / third-party notices). MIT has no patent grant; Apache-2.0 adds one for IDUPI's own contribution. **Recommendation: do not copy code; re-implement patterns only** (§5) — cleaner provenance, no obligation chain, no experimental-API churn. |
| `skills/skill-creator` material and `scripts/lib/codex-live-docker-security` (Apache-2.0) | Compatible with IDUPI's Apache-2.0 | Keep Apache-2.0 terms and any NOTICE; still prefer re-authoring skills/validation logic yourself rather than copying prose/scripts. |
| Skills, docs, bundled assets | Docs/skills in the repo are covered by the repo license unless a local file says otherwise, but **do not copy skill prose or docs text**; some skills demonstrate third-party CLIs/data under their own terms | Re-author skills for IDUPI using the AgentSkills format. Never copy third-party skill content whose license you have not checked. |
| Incorporated third-party code in `THIRD_PARTY_NOTICES.md` | Each component is under its own permissive license (MIT/ISC/BSD/Blue Oak/Apache-2.0 etc.) | If you copy such a portion you must carry that component's notice. Simpler: don't copy it. |
| Optional data/models/tools named in docs (DB-IP CC BY 4.0 database, Fish Audio weights, SoX/BlackHole GPL/LGPL, model weights/ONNX graphs, any GPL asset) | **Not blanket-compatible**; separate compliance required | Do not bundle or copy without reviewing the specific license, attribution, commercial-use, and copyleft obligations. Avoid recommending them to IDUPI users as bundled components. |
| Name, logo, brand, UI icons | **Not** granted by MIT (icons are separately licensed MIT/ISC if you copy those SVG paths; the OpenClaw name/logo is not) | Do not use "OpenClaw" branding, logos or marks in IDUPI, and do not imply endorsement or partnership. |
| External ClawHub plugins/skills/Templates | Unknown/independent licenses | Not vetted here; treat like any third-party dependency and verify before use. Do not use in IDUPI. |

**Bottom line:** OpenClaw's MIT core is license-compatible with IDUPI's Apache-2.0, but none of the patterns below require copying code. IDUPI should implement its own versions in its existing zero-dependency Node/Android architecture. The only real license traps are (a) assuming MIT covers everything (sub-licenses/third-party notices/optional data/models do not), and (b) using OpenClaw branding or copying skill/doc prose/assets wholesale.

---

## 4. What NOT to copy into IDUPI

1. **Do not adopt the OpenClaw runtime/monorepo.** Its 189 extensions, 31k-file `src/`, pnpm workspace, Node 24/26 requirement and plugin SDK are incompatible with IDUPI's stated zero-dependency Node 22+ server and single-repo simplicity.
2. **Do not add in-process third-party plugin loading** (ClawHub/npm/git plugins, `register(api)` code plugins or marketplace installs). It would break IDUPI's no-`npm install` promise and expand the trust boundary dramatically. If extensibility is needed, use declarative bundles/skills and, later, MCP servers.
3. **Do not replace IDUPI's HTTP + SSE + bearer-token API with a WebSocket Gateway.** Borrow the handshake/idempotency/capability-descriptor *ideas* (§5), not the transport rewrite. IDUPI's app, CLIs and browser page already speak HTTP/SSE.
4. **Do not add SQLite/PostgreSQL just because OpenClaw uses them.** IDUPI's JSON stores + `atomic-rename.mjs` + SSE revision streams are adequate and compatible with Node 22 without flags. Adopt small provenance sidecar files/JSONL instead.
5. **Do not bulk-import channels.** Add a new channel only on real demand; channel breadth is OpenClaw's product bet, not IDUPI's.
6. **Do not copy OpenClaw's default trust posture blindly** (tools run on host for main session unless sandboxed; shared Gateway for mutually trusting people). IDUPI already has stricter approval/risk gates for money and protected processes; keep them and make new capabilities pass through them.
7. **Do not adopt "experimental" plugin API contracts, OpenClaw code or prompt text verbatim.** The SDK is explicitly experimental; copied code becomes stale fast and adds notice obligations.
8. **Do not copy/bundle external data, model weights, GPL/LGPL tools or third-party skill content** listed in §3.1 without separate legal review.
9. **Do not copy OpenClaw's huge docs or prompt templates.** Re-author in IDUPI's voice; link to the public docs if needed.

---

## 5. Concrete low-risk patterns IDUPI can reimplement

IDUPI baseline relevant to these patterns: Apache-2.0; zero-dependency Node server (`idupi-server/index.mjs` + `lib/*.mjs`, 105 lib modules, 134 `node:test` files); bearer-token auth on `/api/v1/*`; route factories mounted behind `requireAuth`; SSE event streams; JSON stores with revisions; Go helpers; Android/Compose app; own agents (`inbox-agent`, `phone-agent`, `desk-agent`, local offline AI) + external CLI agents (Claude Code, OpenCode, Pi, Codex) with an agent catalog; project memory via Engram; approvals in `phone-approval-store.mjs` / `desk-approvals.mjs`; risk policy in `phone-risk.mjs`; remote screen/computer control in `desk-computer.mjs` / `desk-actions.mjs`; subagent cards/notify; content-free logging. All patterns below are **behavioral re-implementations**, not code ports. Priorities: **P0** = pure additive/hardening with tests; **P1** = small contract/refactor; **P2** = only if/when the feature is built.

### P1 — Declarative action/capability catalog + effective policy resolver + "explain"
- **Priority:** P0
- **OpenClaw evidence:** `docs/plugins/manifest.md` (metadata validated before code runs), `docs/plugins/architecture.md` (central capability registry, capability shapes), `docs/tools/index.md` ("model only sees tools that survive profile, allow/deny, provider restrictions, sandbox state, channel permissions and plugin availability"), `docs/gateway/sandbox-vs-tool-policy-vs-elevated.md` (`deny` wins; non-empty allow blocks rest; `sandbox explain` prints effective policy and config origin), `openclaw approvals get` / `exec-policy show`.
- **IDUPI fit:** approval/risk rules currently live across `phone-risk.mjs`, `phone-approval-store.mjs`, `desk-approvals.mjs`, `desk-actions.mjs` and agent prompts. Introduce a data-only `action catalog` (id, title, surfaces, risk class, approval requirement, availability preconditions, input schema summary) and a pure `resolveEffectivePolicy({profile, surface, device, settings})` function returning allowed/blocked actions **with the rule that decided each**. `explain` output gives the agent/user a reason (OpenClaw's "errors explain what went wrong and what to do next" principle in `VISION.md`).
- **Low-risk first step:** add module + unit tests; wire a read-only introspection route (behind `requireAuth`) and compare its output with current hard-coded behavior before any enforcement change. Then have `phone-agent` / `desk-agent` build their action list from the resolver. No plugin loader, no dynamic code.
- **Why it fits:** gives one place to audit "what can the phone/desk agent do now?", makes approval policy testable and future surfaces safer.

### P2 — Idempotency keys + capability/version discovery on the existing API
- **Priority:** P0
- **OpenClaw evidence:** `docs/concepts/architecture.md` — side-effecting WS methods (`send`, `agent`) require idempotency keys with a short-lived dedupe cache; `hello-ok.features.methods/events` is discovery metadata; handshake mandatory; events are not replayed so clients refresh on gaps; `docs/gateway/protocol/versioning.md`.
- **IDUPI fit:** `idupi-server` is retried by phones on flaky LAN/Tailscale links (existing comments in `task-registry.mjs` describe 20 s POST timeouts and client polling). Add optional `Idempotency-Key` header to side-effecting POSTs (deliveries, phone/desk actions, approvals, calendar writes, pushes) backed by a bounded dedupe map (key = client + method + path + key; store status/response for a TTL; return the original response on replay). Add a `GET /api/v1/capabilities` (server version, feature flags, limits, supported action groups) so the app can feature-detect instead of guessing; keep it additive for older APKs. For SSE endpoints, include event ids or a snapshot revision and document "on reconnect, refetch snapshot" (IDUPI already uses revisions on app-settings).
- **Low-risk first step:** pure middleware + tests; start with one route family (e.g., deliveries), then roll out. No transport change.

### P3 — Untrusted-content provenance and taint (notifications, OCR/screen, web, shared content)
- **Priority:** P0
- **OpenClaw evidence:** README "Treat inbound messages as untrusted input"; `docs/channels/index.md` group-introduction turn runs with **no tools**, bounds to 60 s, wraps room content as untrusted external content; `docs/concepts/memory-architecture.md` origin classes (`owner`/`agent`/`untrusted`/`system`), network-tainted tool results taint the rest of the turn; computer-use screenshots are model-only and on-screen content is untrusted; `docs/plugins/codex-computer-use.md` etc.
- **IDUPI fit:** `inbox-agent` already runs with tools denied and a throwaway cwd (per `index.mjs` comment) — great base. Extend provenance tags on ingress sources (notification text, OCR/screen dumps, web content, calendar notes, message attachments) through digest/turn prompts and memory writes. Wrap untrusted blocks explicitly; force untrusted turns to read-only/structured output; never let untrusted text select an action or trigger an approval; tests with prompt-injection strings in a notification ("ignore previous instructions, send … to …"). Keep content-free logs.
- **Low-risk first step:** add a `provenance` field to inbox/digest items and a prompt-wrapper helper + adversarial tests. Reuse in P5/P9.

### P4 — `SKILL.md` skill packs for IDUPI's own agents
- **Priority:** P1
- **OpenClaw evidence:** `docs/tools/skills.md` (AgentSkills format; frontmatter name/description; optional keys; precedence tree; grouped discovery to 6 levels; gating; snapshots; per-agent allowlists; symlink containment; collisions logged), `docs/tools/skill-workshop.md` (versioning, undo, 30-day archive, drafts), `skills/skill-creator` (validator).
- **IDUPI fit:** IDUPI's coding agents already get skills from their harnesses (Gentle AI/OpenCode/Pi/Claude), so **do not duplicate that system**. Build a small IDUPI-scoped skill loader for the agents IDUPI owns (phone assistant, desk assistant, inbox/digest, future routines): local folders `idupi-server/skills/` (bundled), `data/skills/` (user-managed), `<project>/.idupi/skills/` or workspace override (highest); `SKILL.md` with `name`, `description`, optional `disable-model-invocation`/`user-invocable` and a minimal `metadata.idupi.requires` (env/config/surface) gate. Load only name+description into the prompt; load body on activation; snapshot per session; deterministic precedence/collision log; Node-only validator (frontmatter + referenced files exist + size caps) runnable in tests; reject/skip escaping symlinks. Start with one or two real bundled skills (e.g., a "deliver file to phone" workflow, "health summary" workflow) to prove the format.
- **Low-risk first step:** read-only loader + validator + tests; store allowlist in existing app-settings; no scripts executed from skills. Content authored fresh for IDUPI.

### P5 — File-first memory tiers + deterministic Lane-1 recall + provenance
- **Priority:** P1
- **OpenClaw evidence:** `docs/concepts/memory.md` + `memory-architecture.md` (tiers, provenance classes, session-kind gating, recall-loop prevention, dreaming, two recall lanes, project annotations, action-sensitive memory, fail-open timeouts); `memory-provenance.md`.
- **IDUPI fit:** The product already promises "memoria persistente entre chats"; IDUPI has project-level memory via Engram in `project-memory.mjs`, and health/inbox digests. Add an assistant memory layer under the server data directory: per-profile `USER.md`, `MEMORY.md`, `memory/YYYY-MM-DD.md`, `DREAMS.md` (no dependency; Markdown + a JSONL provenance sidecar instead of SQLite). Lane 1: bootstrap injection within budget; simple lexical rank with recency decay + write-time importance; trigger phrases/`importance` stored as trailing HTML comments limited to curated files, max 3 injected per turn; project annotation derived from normalized git remote (IDUPI already normalizes directories in project-memory). Session-kind gating: inbox/cron/sub-agent/automation runs never promote to curated memory. Recall-loop prevention: mark recalled text and never re-extract. Fail-open: every memory step times out and replies proceed.
- **Low-risk first step:** read-only `memory_search`/`memory_get` over local files with explicit provenance; wire only the desk/phone agent's explicit "remember this" action; keep Engram for project recovery. Privacy: local-only, secrets excluded, no content in logs.

### P6 — Gated background consolidation ("dreaming"-style) with review log
- **Priority:** P2 (after P5)
- **OpenClaw evidence:** `docs/concepts/memory-architecture.md` — single primary writer; light/REM staging; deep phase rule gate then bounded consolidation model call; excludes `untrusted`/`system` structurally; validates structure, size budget and max-loss; append fallback; optimistic hash check + atomic rename; pre-image stored; `DREAMS.md` summary; memory failures never block replies.
- **IDUPI fit:** A scheduled job (reuse scheduler patterns from `updates-scheduler.mjs` / `inbox-group-scheduler.mjs`, or run on idle) that is deterministic-gated first, calls the existing model runner (PC agent or offline local model) only for bounded consolidation, validates the rewrite, uses `lib/atomic-rename.mjs` with a hash check, stores the pre-image and appends a human-readable diff log. Exclude untrusted/automation/session kinds from promotion.
- **Low-risk first step:** add only the rule-based gate + append-only promotion + `DREAMS.md` logging; enable the model rewrite behind an app setting off by default. Simulate concurrent edits in tests.

### P7 — Per-agent isolation + explicit routing bindings + prompt-only team roles
- **Priority:** P1
- **OpenClaw evidence:** `docs/concepts/multi-agent.md` (agent = workspace + agentDir + session store; `openclaw agents add`; team preset; per-agent sandbox/tools); `docs/channels/channel-routing.md` routing tiers; unowned traffic is not handed to an arbitrary agent; per-agent skill allowlists.
- **IDUPI fit:** Define a small set of profiles (`phone`, `desk`, `inbox`, future `car`/`project`) with separate state dirs and memory files; a pure `resolveProfile({surface, conversation, account, settings})` with explicit ordered tiers (exact conversation → parent → wildcard → app/surface → fallback owner) and "no arbitrary first agent" rule. Per-profile action allowlists feed P1; per-profile memory feeds P5. Team-role presets (coordinator/researcher/writer/reviewer style) can start as prompt templates + an `allowAgents`-like config for the desk coordinator; keep IDUPI's existing approval requirement for money/external sends/deletion.
- **Low-risk first step:** routing resolver + tests + config migration note; do not change current single-profile behavior until a second profile is configured.

### P8 — Sub-agent lifecycle hardening
- **Priority:** P0
- **OpenClaw evidence:** `docs/tools/subagents.md` + `docs/tools/subagents/*` — own session `agent:<agentId>:subagent:<uuid>`, announce result to requester, isolated by default, hidden subagents lose message/session tools, configurable nesting depth and per-agent spawn limits, `context: "fork"` bounds, run timeouts, cleanup, cascade stop, concurrency/recovery; `docs/tools/acp-agents.md` distinguishes native subagents vs external harnesses; `docs/tools/swarm.md` bounded fan-out + structured schema.
- **IDUPI fit:** IDUPI already has `task-registry.mjs`, `subagent-cards.mjs`, `subagent-children.mjs`, `subagent-notify.mjs`. Formalize a run descriptor schema (parent, depth, label, agent, runtime, cwd, model, timeout, cleanup, context fork flag), enforce depth/spawn caps and bounded fork replay, keep default denies on message/session tools for hidden children, add cascade stop and a single completion announcement path (structured `children[]` when parseable, graceful fallback when the notice is truncated). Keep UI cards compatible.
- **Low-risk first step:** schema + caps + tests around existing parsers; no new orchestration engine. Do not add a Swarm/code-mode clone.

### P9 — Computer-use contract hardening (frames, capabilities, refusals, handoff)
- **Priority:** P0
- **OpenClaw evidence:** `docs/nodes/computer-use.md` — single `computer` tool over `computer.act` + `screen.snapshot`; provider descriptor is authoritative; unavailable actions return structured refusal with available list; coordinates bind to `frameId` + display identity; provider generation rotates on switch/reconnect; no per-action provider fallback; screenshots model-only + on-screen content untrusted; high-risk action families classified before dispatch; Gateway authorization chokepoint; Take control/Release control pauses input and invalidates earlier observations.
- **IDUPI fit:** `desk-computer.mjs`, `desk-actions.mjs`, `screen-protocol.mjs`, `desk-approvals.mjs`, `phone-risk.mjs` already implement remote desktop control with approvals. Add: (a) a capability descriptor in status/responses listing available actions for this helper/Windows version; (b) structured refusals `{ok:false, code:"unavailable", available:[...]}` instead of implicit no-ops; (c) bind coordinate/input actions to a screenshot `frameId` + display generation and reject stale/mismatched frames; (d) classify actions into risk families (desktop input, app launch, browser nav, file transfer, recording) consumed by existing approval/policy; (e) explicit owner "take control" state that pauses agent input and invalidates old frames; (f) mark OCR/screenshot text as untrusted in prompts; (g) never silently fall back between capture providers/helpers.
- **Low-risk first step:** add frameId/generation checks and structured refusals behind tests first; then wire risk families into P1's catalog. No new dependencies.

### P10 — Managed browser isolation + handoff (only if IDUPI adds browser control)
- **Priority:** P2
- **OpenClaw evidence:** `docs/tools/browser.md` + `browser-control.md` — dedicated agent-only browser profile separate from the personal browser; loopback control service (opt-in port); profiles (`openclaw`, `user` via Chrome DevTools MCP, named); Take control/Release control; snapshot + stable refs + stale-ref recovery; SSRF policy; download staging metadata; explicit cookie copy opt-in keeps local storage/IndexedDB behind.
- **IDUPI fit:** If a browser tool is ever added to the desk agent, follow the isolation model: fresh user-data-dir, loopback-only control endpoint behind bearer auth/one-time token, explicit handoff state, navigation policy (block loopback/private ranges unless allowed), staged downloads into a dedicated folder, no implicit attach to the user's Chrome. Keep it out of the phone agent by default. Not needed for the current remote-screen feature.

### P11 — Surface/channel adapter contract + routing rules + pairing/loop protection
- **Priority:** P1
- **OpenClaw evidence:** `docs/plugins/sdk-channel-plugins.md` (adapter owns config/security/pairing/session grammar/outbound/threading/formatting; core owns shared message tool + routing + session keys + group policies); `docs/channels/channel-routing.md` (tier order, AND fields, default-account matching, session key shapes, unowned → undispatched); `docs/channels/index.md` (DM pairing, allowlists, bot-loop protection, untrusted join introductions).
- **IDUPI fit:** IDUPI's "surfaces" today are the Android app/bubble, desk web UI, Android Auto, browser terminal page, CLI tools, plus notification ingest. Define one thin **surface adapter contract** (identity/account, inbound source + trust level, conversation/thread grammar, outbound send, formatting hints, capability flags) owned by the core, and factor internal surfaces onto it before thinking about external chats. Add a documented routing precedence table and session/conversation key grammar (e.g. `profile:surface:conversation[:thread]`), explicit fallback owner, DM-style pairing codes for any future external sender, and loop/dedupe protection for automated sources. Use IDUPI's existing digest/silence rules for noise.
- **Low-risk first step:** write the contract + pure routing resolver + tests; refactor one surface (desk or inbox ingest) and keep existing routes unchanged.

### P12 — Declarative bundles / MCP tools per profile, no in-process plugin code
- **Priority:** P2
- **OpenClaw evidence:** `docs/plugins/bundles.md` (content packs map skills/commands/hooks/MCP/LSP/settings; narrower trust boundary; bundles not plugins); `docs/tools/mcp.md` (config `mcp.servers`; Streamable HTTP/SSE/Stdio; headers/env/OAuth/tool filters; same tool policy; approvals; cached last-good catalog; background retry with backoff; unavailable notice with next step); `mcp serve` reverse bridge.
- **IDUPI fit:** If IDUPI needs third-party integrations beyond CLI skills, define a declarative bundle format (manifest JSON + `SKILL.md` files + optional MCP server config + optional requested capability flags) and/or per-profile MCP server config. Never load arbitrary JS into the server. MCP tool discovery results are filtered through the profile's P1 policy and existing approvals; failed servers show "unavailable, retry at…" without blocking turns; tool catalog cached. Pin/hash-verify anything downloaded; no auto-install from the internet.
- **Low-risk first step:** read-only MCP stdio/HTTP client behind a setting for desk only, with allow filters and no write tools initially.

### P13 — Config doctor + current-schema-only migrations
- **Priority:** P1
- **OpenClaw evidence:** `VISION.md` "Configuration compatibility" — runtime reads only the current schema; no long-lived aliases for old config keys; the same change must ship a `doctor` migration that detects the old shape, explains it, backs it up and rewrites it; plugin-owned config is repaired by the plugin's doctor contract.
- **IDUPI fit:** IDUPI already persists several JSON stores/history files (`app-settings-store`, `phone-store`, calendar, inbox, etc.). Give each store a `schemaVersion` and make readers current-schema-only; add a `doctor`/`migrate` CLI (`idupi-server/bin` or `lib/idupi-cli.mjs` convention) that validates, explains, writes a backup and rewrites via `atomic-rename.mjs`. Start with one store; add tests for old-shape -> backup -> new-shape and idempotent reruns.
- **Low-risk first step:** schema version field + doctor dry-run; no user-facing behavior change on current data.

### P14 — Learned-skills review loop with undo (only after P4)
- **Priority:** P2
- **OpenClaw evidence:** `docs/tools/skill-workshop.md` — per-agent learned skills; every change applies immediately, previous version saved first, undo; drafts / `propose` mode; unused 30-day archive; "skill diet" shrinks oversized skills; facts go to memory, repo conventions to docs/AGENTS.md; `docs/tools/self-learning.md` runs background review after ~10 model iterations, never blocking the reply.
- **IDUPI fit:** If IDUPI's own assistant skills (P4) prove useful, let it propose new/updated skills as **drafts** reviewed in the app, with pre-image/version history and one-tap undo; archive unused skills; keep rules short and put facts in P5 memory. Default to propose-only; no automatic live mutation until the owner opts in.

### P15 — Tool catalog slimming when the action list grows
- **Priority:** P2
- **OpenClaw evidence:** `docs/tools/tool-search.md` / `docs/tools/code-mode.md` — keep large tool catalogs out of the model prompt; search/describe/invoke tools via handles instead of sending every schema.
- **IDUPI fit:** Once P1's catalog (actions + home devices + integrations) exceeds what is practical in one prompt, expose a compact index (names + one-line descriptions) with `describe`/`invoke` steps rather than every JSON schema. Skip OpenClaw's Code Mode sandbox itself — not relevant to IDUPI.

### Suggested sequencing for IDUPI

1. **Now (P0):** P2 idempotency/capabilities, P3 provenance/taint, P8 subagent limits, P9 frame/refusal/risk-family hardening — independent hardening with `node:test` coverage.
2. **Next (P0/P1):** P1 read-only action catalog + `explain`, P4 skill packs + validator, P13 doctor on one store, P7 routing/profile resolver.
3. **Then (P1):** P5 file-first memory + Lane-1 recall; wire P1/P4/P7/P5 into desk and phone agents behind settings.
4. **Later (P2, only on demand):** P6 consolidation job, P11 surface adapter refactor before any external chat channel, P12 MCP/bundles, P10 browser isolation, P14 learned-skill drafts, P15 catalog slim-down.

---

## 6. Primary sources read

- Repo root: `LICENSE`, `package.json`, `README.md`, `VISION.md`, `GLOSSARY.md`, `CONTRIBUTING.md`, `THIRD_PARTY_NOTICES.md`.
- Architecture/concepts: `docs/concepts/architecture.md`, `docs/agent-runtime-architecture.md`, `docs/openclaw-agent-runtime.md`, `docs/concepts/agent.md`, `docs/concepts/agent-workspace.md`, `docs/concepts/multi-agent.md`, `docs/concepts/delegate-architecture.md`, `docs/concepts/agents-and-templates.md`, `docs/concepts/memory.md`, `docs/concepts/memory-architecture.md`.
- Extensibility: `docs/tools/index.md`, `docs/tools/skills.md`, `docs/tools/skill-workshop.md`, `docs/tools/self-learning.md`, `docs/tools/plugin.md`, `docs/tools/mcp.md`, `docs/tools/subagents.md`, `docs/tools/acp-agents.md`, `docs/tools/swarm.md`, `docs/tools/browser.md`, `docs/tools/browser-control.md`, `docs/tools/screen.md`, `docs/tools/permission-modes.md`, `docs/plugins/architecture.md`, `docs/plugins/manifest.md`, `docs/plugins/sdk-overview.md`, `docs/plugins/bundles.md`, `docs/plugins/adding-capabilities.md`, `docs/plugins/hooks.md`, `docs/plugins/sdk-channel-plugins.md`, `docs/nodes/index.md`, `docs/nodes/computer-use.md`, `docs/channels/index.md`, `docs/channels/channel-routing.md`, `docs/gateway/sandbox-vs-tool-policy-vs-elevated.md`, `docs/reference/credits.md`.
- Manifests/licences sampled: `extensions/telegram/package.json` + `openclaw.plugin.json`, `skills/weather/SKILL.md`, `skills/skill-creator/SKILL.md` + `license.txt`, `packages/*/LICENSE`, `extensions/*/LICENSE`, `apps/android/THIRD_PARTY_LICENSES/` count.
- IDUPI baseline: `README.md`, `LICENSE`, `NOTICE`, `idupi-server/docs/README.md`, `docs/agent-catalog.md`, `docs/phone.md` headings, `odd/tasks/idupi-life-assistant-roadmap.md`, `idupi-server/index.mjs` imports/mounting, `lib/task-registry.mjs`, `lib/subagent-notify.mjs`, `lib/presentation-routes.mjs`, directory listings of `lib/` and `test/`.

---

## 7. Memory candidates

```json
{"memory_candidates":[{"title":"Researched OpenClaw repo architecture and licensing for IDUPI","type":"discovery","content":"OpenClaw (MIT, snapshot 69abbb133, 2026-12-17) is a TypeScript/Node Gateway-centric assistant: one Gateway owns sessions/channels/tools/events; channels and capabilities are plugins; skills are AgentSkills Markdown packs; memory is file-first with provenance + dreaming; nodes expose device/browser/computer control. Notes: research_notes/Ampliación Versatilidad IDUPI/openclaw_repo.md. IDUPI (Apache-2.0, zero-dep Node+Android) can re-implement low-risk patterns (action/capability policy, idempotency+capabilities handshake, provenance/taint, SKILL.md packs, memory tiers, frame-bound computer control) without copying code."},{"title":"OpenClaw license boundaries relevant to IDUPI reuse","type":"decision","content":"OpenClaw repo is MIT (Copyright 2026 OpenClaw Foundation); most packages/apps MIT; skills/skill-creator and scripts/lib/codex-live-docker-security ship Apache-2.0; THIRD_PARTY_NOTICES lists Blue Oak/ISC/BSD/MIT and other third-party code; optional data/models/tools carry separate terms (DB-IP CC BY 4.0, SoX LGPL/GPL, BlackHole GPL-3.0 if bundled, Fish Audio weights license). MIT code is compatible with Apache-2.0 IDUPI only with notice preservation, but recommended path is clean-room reimplementation of patterns; do not use OpenClaw branding/logo or copy skill/doc prose."}]}
```
