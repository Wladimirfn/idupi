# IDUPI server — documentation index

The IDUPI server is a zero-dependency Node.js HTTP server that runs on the user's
Windows PC. It owns the interactive PTY terminals, the PC-to-phone file deliveries,
the system metrics and process list, the remote screen stream and the legacy agent
chat endpoints. The Android app and the PC CLIs talk to it over LAN or Tailscale.

Everything except the loopback-only browser terminal page requires the bearer token.

## Index

| Document | Contents |
|----------|----------|
| [`phone.md`](phone.md) | Phone agent contract for PC agents: status snapshot, command queue, `idupi-phone` CLI, screen dump format, calendar and health |
| [`desk.md`](desk.md) | IDUPI Desk (G4a): `/desk` panel, desk agent profile, approval flow and `idupi-desk` CLI |
| [`app-settings.md`](app-settings.md) | Shared phone + desk settings: storage, GET/PUT, validation, SSE change stream and default project agent |
| [`round2-server-api.md`](round2-server-api.md) | Round 2 additions: terminal state/title and text SSE, desk `terminals` event, notice deletion, derived turn agent and `POST /projects/create` |
| [`xiaomi-cloud.md`](xiaomi-cloud.md) | PC-assisted Xiaomi account link (T9): the signed RC4/QR port (MIT notice), the `/api/v1/xiaomi/link` contract, memory-only tokens |
| [`sensors.md`](sensors.md) | Elevated sensor helper: install, uninstall, pinned hashes, version bumps |
| [`../../README.md`](../../README.md) | Product overview, quick start, app screens, build |
| [`../../PRIVACY.md`](../../PRIVACY.md) | Privacy policy |

## Authentication

- The token is read from `IDUPI_TOKEN` or from `.idupi-token` at the repository root.
  It is generated on first start and printed in full only then (or with
  `IDUPI_SHOW_TOKEN=1`); later starts print a masked value.
- Every `/api/v1/*` route requires `Authorization: Bearer <token>`. A missing or
  wrong token answers `401` with `WWW-Authenticate: Bearer`.
- The only exception is the `/terminal/*` static page, which answers before the
  token check **but only for loopback clients** (`127.0.0.1` / `::1`). Non-loopback
  clients get `403`, so the page is never exposed to the LAN or Tailscale.
- Handlers split out of `index.mjs` (`lib/pty-routes.mjs`, `lib/delivery-routes.mjs`,
  `lib/system-metrics-routes.mjs`, `lib/os-processes-routes.mjs`,
  `lib/screen-routes.mjs`, `lib/inbox-routes.mjs`, `lib/project-routes.mjs`,
  `lib/app-settings-routes.mjs`, `lib/phone-routes.mjs`,
  `lib/phone-calendar-routes.mjs`, `lib/xiaomi-link-routes.mjs`,
  `lib/health-routes.mjs`, `lib/desk-routes.mjs`) are mounted after
  `requireAuth`.

## API routes

### PTY terminals

Source: [`lib/pty-routes.mjs`](../lib/pty-routes.mjs), manager in
[`lib/pty-manager.mjs`](../lib/pty-manager.mjs).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/v1/pty` | Bearer | List live terminals (each with `state`, `lastActivityAt` and `title`) |
| POST | `/api/v1/pty` | Bearer | Create a terminal; body `{cols, rows, cwd?}`, answers `201 {id, pid, ...}` |
| GET | `/api/v1/pty/{id}/stream` | Bearer | Chunked `application/octet-stream`: 256 KiB replay ring, then live output |
| GET | `/api/v1/pty/{id}/text` | Bearer | SSE text view: `tail` (last ≤ 200 lines), `lines` (batched ≤ 250 ms), `exit`; ANSI stripped, CR/LF normalized |
| POST | `/api/v1/pty/{id}/input` | Bearer | Send input; body `{data}` (UTF-8 string) |
| POST | `/api/v1/pty/{id}/resize` | Bearer | Resize the PTY; body `{cols, rows}` |
| DELETE | `/api/v1/pty/{id}` | Bearer | Kill the terminal and its whole process tree; `404` when unknown |
| POST | `/api/v1/pty/{id}/open-on-pc` | Bearer | Open a console window on the PC attached to this same PTY ("Continuar en PC"); answers `{ok, launcher}` |

A PTY has one size; the last client to resize wins. Reconnecting to `stream`
replays the ring before live bytes, so the phone, the browser page and
`idupi-term` can share one terminal.

`open-on-pc` runs `idupi-term attach <id>` in a new window — Windows Terminal
(`wt -w new ...`) when it is available, otherwise `cmd /c start`. The argv and the
working folder come from the server's terminal entry, never from the request
body; the child's environment drops the agent harness variables and pins
`TERM`. The phone's stream stays attached, so both stay live. Source:
[`lib/open-on-pc.mjs`](../lib/open-on-pc.mjs).

Each listed terminal also carries `context`: the live `cwd` (read from the PEB
of the running agent, falling back to the shell and then the launch cwd), the
git `project` and `branch` (`detached: true` with the short sha as branch), and
the `agent` running in it (`{id, name, pid}`, or `null` when only the shell is
there). Source: [`lib/pty-context.mjs`](../lib/pty-context.mjs); it is sampled
at most every 3 s, only while terminals exist, and any failure degrades to
`null` fields instead of failing the list.

Round 2 adds `state` (`working`/`idle`/`finished`/`crashed`), `lastActivityAt`
(ISO time of the last output byte) and `title` (the context project, else the
shell basename). The desk stream snapshot carries the same list and republishes
a coalesced `terminals` event at most once per second. The `/text` SSE is the
phone-friendly view: last ≤ 200 lines on connect, live lines batched every
≤ 250 ms and a final `exit`, all ANSI-stripped. Details in
[`round2-server-api.md`](round2-server-api.md).

### File deliveries

Source: [`lib/delivery-routes.mjs`](../lib/delivery-routes.mjs), registry in
[`lib/delivery-registry.mjs`](../lib/delivery-registry.mjs).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/v1/deliveries` | Bearer | List published deliveries |
| POST | `/api/v1/deliveries` | Bearer | Register an existing file; body `{path, name?}` (absolute, regular file, max 4 GiB); snapshots it and returns `{id, name, kind, mimeType, file, size, sha256, sourcePath, createdAt}` |
| GET / HEAD | `/api/v1/deliveries/{id}/download` | Bearer | Stream the snapshot with its `Content-Type` and `Content-Length`; HEAD returns headers only |
| DELETE | `/api/v1/deliveries/{id}` | Bearer | Remove a delivery |

Any regular file is accepted: the extension decides `kind` (`apk` for `.apk`,
`file` otherwise) and `mimeType` (a small built-in map, `application/octet-stream`
when unknown). The snapshot is stored as `<id>.<ext>` with the extension
sanitized to `[a-z0-9]{1,10}`, or as the bare `<id>` when there is none. Entries
written before files were supported have no `kind`: they are read as `apk` and
keep their `<id>.apk` path.

Snapshots live in `idupi-server/deliveries/` (`index.json` plus the stored
files); the newest 10 entries are kept. The hash is computed while copying, so
later rebuilds do not change the bytes of an already-published delivery. The
download always names the file after the delivery: an ASCII-safe `filename` plus
the exact name in RFC 5987 `filename*` when it has accents.

### PC observability

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET / HEAD | `/api/v1/system/metrics` | Bearer | CPU/RAM usage, GPU usage/temp/power/VRAM, CPU temp and power, storage per disk; unknown sensors are `null` |
| GET / HEAD | `/api/v1/os/processes` | Bearer | All PC processes with memory, CPU, category and protection flag (2 s server cache) |
| POST | `/api/v1/os/processes/{pid}/kill` | Bearer | End a process; `409 protected` for critical system processes, `404` when gone |

Sources: [`lib/system-metrics.mjs`](../lib/system-metrics.mjs),
[`lib/os-processes.mjs`](../lib/os-processes.mjs). CPU temperature and power come
from the elevated helper described in [`sensors.md`](sensors.md) when it is
installed; GPU data comes from `nvidia-smi`.

### Terminal browser page

Source: [`lib/terminal-web-routes.mjs`](../lib/terminal-web-routes.mjs), page in
[`web/`](../web).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET / HEAD | `/terminal/` | None; **loopback only** | Static page that lists, creates and attaches to PTYs |
| GET / HEAD | `/terminal/app.js`, `/terminal/app.css` | None; loopback only | Page assets |
| GET / HEAD | `/terminal/vendor/xterm.js`, `xterm.css`, `addon-fit.js` | None; loopback only | Vendored xterm.js reused from the app |

`/terminal` redirects `301` to `/terminal/`. The page keeps the token in the URL
fragment, stores it in `sessionStorage` and sends it as `Authorization: Bearer`
to the API.

### Project doors (resume and handoff)

Source: [`lib/project-routes.mjs`](../lib/project-routes.mjs), brief in
[`lib/project-memory.mjs`](../lib/project-memory.mjs), argv/markdown in
[`lib/project-handoff.mjs`](../lib/project-handoff.mjs), idle notification in
[`lib/project-idle.mjs`](../lib/project-idle.mjs).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/v1/projects/{id}/resume` | Bearer | `{projectId, available, engramProject, lastActivityAt, summary, sources}`; `404` when the id is unknown; `available:false` when Engram is down |
| POST | `/api/v1/projects/{id}/handoff` | Bearer | Body `{agentId, request, conversation? (≤ 10 × 500 chars), target: "pc"\|"phone"\|"both"}` → `{ptyId, path, agentId, startWith, status: "working"}` |

**Resume.** The registered project is matched to one Engram project by its
directories (case, slashes and trailing separators normalized; a
`<repo>-worktrees/<x>` directory maps to `<repo>`) and, failing that, by its
normalized name (case/accent/separator-insensitive, most observations wins).
The brief reads Engram `GET /context?project=` plus the top five
`GET /search?q=progress next step&project=` hits and the newest
`<project>/odd/tasks/*.md` document (≤ 4 KB, read-only). `summary` is built
deterministically — "Meta"/"Siguiente paso"/"Último avance" lines when the
observations carry them, otherwise the newest observation titles — capped at
700 chars. Every Engram call times out at 2 s; a down Engram answers
`{available: false}` instead of throwing.

**Handoff.** The server writes `idupi-server/data/handoffs/<id>.md` (gitignored,
never inside the project repository) with the project name and path, the resume
brief, the owner's request, the recent conversation and the instruction
"Continúa este trabajo; di primero en una línea con qué vas a empezar".
It then opens the project terminal with the chosen agent and passes **only a
fixed short prompt** naming the handoff path (`Lee <path> y continúa`); no owner
text ever reaches a command line, and an unsafe path refuses the handoff.

Engram HTTP endpoints used (loopback `http://127.0.0.1:7437`, no auth):
`GET /projects`, `GET /context?project=`, `GET /search?q=&project=&limit=`,
`POST /sessions {id, project, directory?}` and
`POST /observations {session_id, project, type, title, content}`. After a
successful handoff the server saves an "IDUPI handoff" note in that project's
memory (best effort).

The prompt reaches the agent by flag (verified against each CLI's `--help`):

| Agent | How the initial prompt is passed |
|-------|----------------------------------|
| `claude` | positional prompt (interactive) |
| `opencode` | `--prompt <text>` |
| `codex` | positional `[PROMPT]` |
| `gemini` | positional query (interactive) |
| `qwen` | `-i <text>` (its positional prompt is one-shot) |
| `pi` | positional initial prompt |
| `cmdc` | positional `[prompt]` |

Any other agent id has no verified prompt flag, so the fixed prompt is typed
into the PTY once the CLI is ready. `startWith` is the agent's first meaningful
line after the handoff (ANSI stripped, ≤ 200 chars, or `null` after 45 s).

**Idle notification.** After a handoff the server watches that PTY: when it has
produced output and then stays quiet for 90 s, or exits, it adds one inbox
notification (`«Proyecto» terminó o te necesita` plus the last three non-empty,
ANSI-stripped lines, ≤ 300 chars). One notification per quiet period.

### App data

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/v1/status` | Bearer | Server and active-engine status |
| GET | `/api/v1/projects` | Bearer | Registered projects |
| POST | `/api/v1/projects/switch` | Bearer | Activate a project |
| POST | `/api/v1/projects/add` | Bearer | Register a project |
| POST | `/api/v1/projects/create` | Bearer | Create a folder under the projects root (`IDUPI_PROJECTS_ROOT` or `%USERPROFILE%\Projects`) and register it; body `{name}`, `201 {project}`, `409` when it exists |
| POST | `/api/v1/projects/remove` (also `/delete`) | Bearer | Remove a project |
| DELETE | `/api/v1/projects/{id}` | Bearer | Remove a project by id |
| GET | `/api/v1/projects/{id}/files` | Bearer | List project files |
| GET | `/api/v1/projects/{id}/file-content?path=` | Bearer | Read one project file |
| GET | `/api/v1/projects/{id}/resume` | Bearer | Where the owner left off: `{projectId, available, engramProject, lastActivityAt, summary, sources}` |
| GET | `/api/v1/fs/browse` | Bearer | Browse the filesystem to add a project |
| GET | `/api/v1/models` | Bearer | Available models |
| POST | `/api/v1/model/switch` | Bearer | Select a model |
| GET | `/api/v1/commands` | Bearer | Available commands |
| GET | `/api/v1/alerts` | Bearer | Supervisor alerts |

### Phone inbox

Source: [`lib/inbox-routes.mjs`](../lib/inbox-routes.mjs), store in
[`lib/inbox-store.mjs`](../lib/inbox-store.mjs), agent runner in
[`lib/inbox-agent.mjs`](../lib/inbox-agent.mjs).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| POST | `/api/v1/inbox/messages` | Bearer | Accept a captured notification (`app`, `appLabel`, `packageName`, `sender`, `conversation`, `text`, `postedAt`, `notificationKey`, optional `digestOnly`, optional `isGroup`, optional `fromOwner`); `app` is any followed app (preset id or a package name matching `^[A-Za-z0-9_.]{1,120}$`); `appLabel` is the optional PackageManager display name (trimmed, clipped to 60 chars); `digestOnly: true` stores the item as `ready` / `low` / category `Silenciado` without running the per-message agent; `isGroup: true` does the same with category `Grupo` and keeps the item open for the group digest timer; `fromOwner: true` stores the line as an owner style sample (source `notification`) and creates no item, answering `200 {styleSample: true}`; `202` with the stored item, `200` when the same `notificationKey` + `text` already exists |
| GET | `/api/v1/inbox?limit=50` | Bearer | Newest-first items; `limit` is 1..200. Each item carries `isGroup`, `stackCount` (open items of the same `app` + `conversation`) and, when the conversation has a ready digest, `digestSummary`, `digestSuggestedReply` and `digestImportance` |
| DELETE | `/api/v1/inbox/{id}` | Bearer | Remove one notice: `200 {removed:1}`, or `404` when unknown |
| DELETE | `/api/v1/inbox` | Bearer | Remove every notice: `200 {removed:n}` |
| POST | `/api/v1/inbox/{id}/state` | Bearer | Set `state` to `open`, `handled`, `replied`, `auto_replied` or `dismissed`. `handled`/`replied` also close every other open item of that `app` + `conversation` (superseded stack entries included) and drop its cached digest; the answer is `{item, closed}` |
| POST | `/api/v1/inbox/style-samples` | Bearer | `{app, conversation, text, sentAt?, source?}` stores one owner style sample. `text` <= 1000 chars; `source` is `notification`, `compose` or `reply` (default `notification`); identical text for the same chat within 10 minutes answers the existing sample (`duplicate: true`) |
| GET | `/api/v1/inbox/style-samples?app=&conversation=` | Bearer | Debug view `{app, conversation, counts: {conversation, global}, samples: <last 5>}` |
| POST | `/api/v1/inbox/{id}/retry` | Bearer | Re-queue the analysis; `202` with the item as `analyzing`. A group item never runs per message: it refreshes the conversation digest instead |
| POST | `/api/v1/inbox/digest` | Bearer | Summarize a conversation's open items (newest 60, ~12k chars of text) through the configured agent; `202` while `analyzing`, `200` with the cached digest when the included ids + texts did not change. Group digests also return `importance` |
| GET | `/api/v1/inbox/digest?app=&conversation=` | Bearer | Current digest state `{app, conversation, itemCount, summary, pendingForOwner, suggestedReply, importance, status, error, updatedAt}` |
| POST | `/api/v1/inbox/conversation/state` | Bearer | Close every open item of one `{app, conversation}` as `handled` or `dismissed` in one call |
| GET | `/api/v1/inbox/config` | Bearer | `{agent, model, effort, proactive, groupDigestMinutes, agents, efforts}` |
| PUT | `/api/v1/inbox/config` | Bearer | Validate and persist `{agent, model, effort, proactive?, groupDigestMinutes?}` |
| GET | `/api/v1/inbox/models?agent=opencode` | Bearer | Cached OpenCode `provider/model` list; other agents return `[]` |

Items and the agent config are persisted in `idupi-server/data/` (gitignored):
`inbox.json` keeps the newest 500 items, `inbox-config.json` keeps
`{agent, model, effort, proactive, groupDigestMinutes}`, `inbox-digests.json`
keeps one digest per conversation (pruned when the conversation has no open
items) and `inbox-style-samples.json` keeps the last 40 owner lines per
`app`+`conversation` and the last 150 globally (identical text within 10 minutes
is one sample). Analysis runs one agent process at a time, with
the message treated as untrusted data and every agent invoked without a shell
from an empty temp directory; the digest reuses the same runner, queue, no-tools
hardening and per-message delimited blocks, and is keyed by a hash of the
included item ids + texts. Auto-reply is a phone-side policy; this server only
stores state.

**Stacking (notify-flow T1).** For a non-group conversation, a new message waits
for ~15 s of quiet and then the newest open item is classified with the whole
open stack of that conversation as context (up to 20 messages, oldest dropped,
newest always kept). Its `summary` and `suggestedReply` cover every unanswered
message. The older open items of the stack are settled without another agent run
(`ready` with `supersededBy` pointing at the newest) and keep their text. Groups
(`isGroup: true`) skip the per-message run entirely: a server timer digests every
open group conversation whose cached digest is stale every
`groupDigestMinutes` (default 30, 1..1440), and `POST /inbox/digest` still runs
it on demand for "resumir ahora". A group digest returns `importance` (`high`
when the owner is mentioned, asked something or a decision involves him;
otherwise `medium`/`low`), which the app reads as `digestImportance` on the
item.

**Owner voice (notify-flow T10).** The owner's own lines (MessagingStyle "Tú"
messages uploaded with `fromOwner: true`, compose text and sent replies through
`POST /inbox/style-samples`) never become alerts. The stack analysis prompt, the
(non-promotions) digest prompt and the alert phone-turn context receive an
`<owner_style>` block with up to 12 recent samples for that contact, or up to 8
global samples when the contact has fewer than 3. Samples are sanitized untrusted
data; the prompt asks `suggestedReply` to match the owner's vocabulary, slang,
swearing level, length, punctuation, emojis/emoticons and affection, never more
formally or longer than the owner writes, and never to invent facts.

### Phone agent

Source: [`lib/phone-routes.mjs`](../lib/phone-routes.mjs), store in
[`lib/phone-store.mjs`](../lib/phone-store.mjs). Full contract, including the
screen dump format, in [`phone.md`](phone.md).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| POST | `/api/v1/phone/status` | Bearer | Phone reports a status snapshot (object, max 64 KiB); stored as latest plus a sampled 24 h history |
| GET | `/api/v1/phone/status` | Bearer | `{ latest, history, online, lastSeenAt }`; `online` means status or poll in the last 2 min |
| GET | `/api/v1/phone/commands/next?wait=25` | Bearer | Phone long-poll: oldest pending command marked `delivered`, or `204` after 1..30 s |
| POST | `/api/v1/phone/commands` | Bearer | PC queues `{type, args}`; `201 {command}` |
| GET | `/api/v1/phone/commands/{id}?wait=30` | Bearer | PC waits until `done`/`failed`/`expired` or 0..30 s |
| POST | `/api/v1/phone/commands/{id}/result` | Bearer | Phone reports `{ok, result?, error?}` |
| GET | `/api/v1/phone/commands?limit=20` | Bearer | Recent commands, newest first |

The status file is `idupi-server/data/phone-status.json` (gitignored); the
command queue is memory-only and pending commands expire after 60 s. Control
is off by default and requires the app's accessibility grant plus its master
switch.

### Xiaomi account link

Source: [`lib/xiaomi-link-routes.mjs`](../lib/xiaomi-link-routes.mjs), cloud
flow in [`lib/xiaomi-cloud.mjs`](../lib/xiaomi-cloud.mjs). Full contract and the
MIT notice in [`xiaomi-cloud.md`](xiaomi-cloud.md).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| POST | `/api/v1/xiaomi/link` | Bearer | Start a link; `201 {linkId, loginUrl, expiresAt}`. One active link; a new one cancels the old |
| GET | `/api/v1/xiaomi/link/active` | Bearer | The active link with its `loginUrl` and status, or `404` |
| GET | `/api/v1/xiaomi/link/{id}` | Bearer | `{linkId, state, regionsDone, regionsTotal, deviceCount, error?}` |
| POST | `/api/v1/xiaomi/link/{id}/claim` | Bearer | `200 {devices}` once, then `410`; `409` while not ready |
| DELETE | `/api/v1/xiaomi/link/{id}` | Bearer | Cancel (`204`) |

State is `waiting`, `scanning`, `ready`, `failed`, `expired` or `claimed`, TTL
10 min. Tokens, beaconkeys, ssecurity and serviceToken stay in memory and are
wiped on claim, expiry and cancel; nothing is written to disk or logged.

### Phone calendar

Source: [`lib/phone-calendar-routes.mjs`](../lib/phone-calendar-routes.mjs),
store and math in [`lib/phone-calendar-store.mjs`](../lib/phone-calendar-store.mjs).
Agent contract and wire examples in [`phone.md`](phone.md).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| POST | `/api/v1/phone/calendar` | Bearer | Phone replaces the snapshot: `{capturedAt, rangeStart, rangeEnd, tzOffsetMinutes, calendars[], events[]}` (max 1000 events, 512 KiB); strict ISO-8601 validation |
| GET | `/api/v1/phone/calendar?from=&to=` | Bearer | `{capturedAt, storedAt, rangeStart, rangeEnd, tzOffsetMinutes, calendars, events, conflicts}`; events sorted by start, `conflicts` are deterministic overlapping non-all-day pairs |
| GET | `/api/v1/phone/calendar/free?from=&to=&min=30` | Bearer | `{from, to, minMinutes, tzOffsetMinutes, hasSnapshot, slots}` between 08:00 and 20:00 local |
| POST | `/api/v1/phone/calendar/proposals` | Bearer | PC queues `{title, start, end?, allDay?, location, notes, calendarId?, source}`; `201 {proposal, tzOffsetMinutes}` |
| GET | `/api/v1/phone/calendar/proposals?status=` | Bearer | Proposals newest first; `status` is `pending`, `approved`, `rejected`, `expired` or `all` |
| POST | `/api/v1/phone/calendar/proposals/{id}/decision` | Bearer | Phone reports `{decision: "approved"\|"rejected", eventId?}`; `409` when already decided or expired |

`phone-calendar.json` keeps the latest snapshot and
`phone-calendar-proposals.json` the queue (both gitignored). Pending proposals
expire after 7 days. Every write happens on the phone after the owner approves;
the PC can read and propose only. Event text from notifications is untrusted:
the inbox analysis fills an `event` field and the server validates it, but the
owner confirms it on the phone.

### Phone health

Source: [`lib/health-routes.mjs`](../lib/health-routes.mjs), store in
[`lib/health-store.mjs`](../lib/health-store.mjs), ADB link in
[`lib/adb-connection.mjs`](../lib/adb-connection.mjs), hidden-display reader in
[`lib/hidden-display-reader.mjs`](../lib/hidden-display-reader.mjs) and app
profiles in [`lib/health-profiles.mjs`](../lib/health-profiles.mjs). Agent
contract in [`phone.md`](phone.md#health-read-only).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| POST | `/api/v1/health/samples` | Bearer | Phone pushes `{tzOffsetMinutes, samples[], installedApps?}`; latest capture per source/day wins, metrics merge; `200 {ok, stored, merged, pruned, dates}` |
| GET | `/api/v1/health/summary?days=7` (alias `GET /api/v1/health`) | Bearer | Merged per-day view `{rangeDays, tzOffsetMinutes, days[{date, metrics, sources, capturedAt}], latest}`; `days` is 1..120 |
| GET | `/api/v1/health/sources` | Bearer | Known sources with `lastCaptureAt` plus the phone-reported `installedApps` |
| POST | `/api/v1/health/refresh` | Bearer | `{sources?: ["huawei_health"]}`; `202 {job}`. Reads the app on a hidden virtual display and stores the parsed day |
| GET | `/api/v1/health/refresh/{id}` | Bearer | Job state `queued`, `running`, `done` or `failed` with per-source results |
| GET | `/api/v1/health/adb` | Bearer | `{adb:{path,found}, scrcpy:{path,found,version}, connected, serial, via, targets}` |
| POST | `/api/v1/health/adb/pair` | Bearer | `{hostPort, code}` (6 digits) -> `adb pair`; never saves a target |
| POST | `/api/v1/health/adb/connect` | Bearer | `{hostPort}` -> `adb connect`; saves the target on success |

`health.json` keeps up to 120 days of samples and the installed-app report;
`adb-targets.json` keeps at most 8 paired targets (both gitignored). A scheduler
refreshes Huawei Health every 3 h only when a target is saved, skips quietly
when ADB is unreachable and never overlaps a manual refresh.

### Remote screen

Source: [`lib/screen-routes.mjs`](../lib/screen-routes.mjs).

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/v1/screen/config` | Bearer | Capabilities, including whether remote input is enabled |
| GET | `/api/v1/screen/monitors` | Bearer | Monitor list |
| GET | `/api/v1/screen/stream` | Bearer | Chunked frame stream |
| POST | `/api/v1/screen/ack` | Bearer | Acknowledge a received frame |
| POST | `/api/v1/screen/quality` | Bearer | Change stream quality |
| POST | `/api/v1/screen/input` | Bearer | Mouse/keyboard input; `403` when `IDUPI_REMOTE_INPUT=0` |
| GET / POST | `/api/v1/screen/clipboard` | Bearer | Read or set the PC clipboard |
| GET | `/api/v1/screen/audio` | Bearer | Audio capture |
| GET / POST | `/api/v1/screen/virtual-display` | Bearer | Query or change the virtual display |

`/api/v1/desk/computer/*` (G5a) lets the desk agent see and operate the PC with
the same Go helper; its routes, safety rules and privacy notes are in
[`desk.md`](desk.md).

### Agent chat and activity

These routes remain in the server. The current app has no chat screen; the
**Procesos** log panel still consumes the SSE stream, and the engine/model
selection endpoints back the shared terminal workflow.

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/v1/chat/stream` | Bearer | SSE activity/log stream |
| POST | `/api/v1/chat/message` | Bearer | Send a prompt to the active engine |
| GET | `/api/v1/chat/active-task` | Bearer | Current task state |
| POST | `/api/v1/chat/ui-response/{requestId}` | Bearer | Answer an engine UI request |
| POST | `/api/v1/engine/select` | Bearer | Select the active engine |

### Legacy endpoints

Still served for older clients and server-side features; the current app UI does
not use them.

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/api/v1/terminals` | Legacy log-stream terminal list |
| GET | `/api/v1/terminals/{id}/logs` | Legacy terminal log tail |
| POST | `/api/v1/terminals/spawn`, `/exec`, `/restart` | Legacy shell commands |
| DELETE | `/api/v1/terminals/{id}` | Legacy terminal close (tree kill) |
| GET | `/api/v1/sessions`, `/sessions/counts`, `/sessions/{id}/history` | Agent session history |
| POST | `/api/v1/sessions/resume`, `/sessions/new` | Agent session lifecycle |
| GET | `/api/v1/orchestrator/status`, `/orchestrator/providers/{id}/models` | Orchestrator status and provider models |
| POST | `/api/v1/orchestrator/profiles/apply`, `/save`, `/delete`, `/models/update`, `/action` | Orchestrator profile and model actions |

## Scripts

| Script | Purpose |
|--------|---------|
| [`scripts/start-server.ps1`](../scripts/start-server.ps1) | Start `node index.mjs` detached (hidden window, logs in `idupi-server/logs/`); no-op when the port already listens; `-Restart` tree-kills the current node listener first; `-Port` overrides `8788` |
| [`scripts/install-autostart.ps1`](../scripts/install-autostart.ps1) | Add or remove (`-Uninstall`) the Startup shortcut that runs `start-server.ps1` at user logon |
| [`scripts/install-sensors-helper.ps1`](../scripts/install-sensors-helper.ps1) | Re-launch elevated, verify and install PawnIO + LibreHardwareMonitor, copy the helper to `%ProgramData%\IDUPI`, register the `IDUPI Sensors` logon task; `-Uninstall` removes it |
| [`scripts/sensors-helper.ps1`](../scripts/sensors-helper.ps1) | Elevated helper that writes `%ProgramData%\IDUPI\sensors.json` every 2 s |
| [`scripts/sensors-deps.json`](../scripts/sensors-deps.json) | Pinned versions, URLs and SHA-256 hashes of the downloaded sensor dependencies |

### Reiniciar el servidor

Ejecuta estos comandos en **PowerShell** dentro de la carpeta IDUPI
(`cd $HOME\AndroidStudioProjects\IDUPI`). El script vive en
`idupi-server\scripts\`, así que la ruta relativa debe partir de la raíz del
repositorio:

```powershell
# Reiniciar (detiene el servidor actual y lo vuelve a iniciar)
.\idupi-server\scripts\start-server.ps1 -Restart

# Iniciar si no está corriendo (si ya escucha, no hace nada)
.\idupi-server\scripts\start-server.ps1
```

`-Restart` cierra las terminales que estén abiertas dentro de IDUPI, pero el
reinicio sigue por fuera y deja su salida en `idupi-server\logs\restart.log`.
`-Port` cambia el puerto (por defecto `8788`).

## Command-line tools

| Tool | Usage |
|------|-------|
| [`bin/idupi-term.mjs`](../bin/idupi-term.mjs) (`idupi-term.cmd`) | `idupi-term` lists/attaches (creates if none), `ls`, `new [--cwd DIR]`, `attach <ref>`, `web`; `Ctrl+]` detaches without killing |
| [`bin/idupi-push.mjs`](../bin/idupi-push.mjs) (`idupi-push.cmd`) | `idupi-push <archivo> [--name <nombre>]` publishes any file (APK or not), `idupi-push ls` lists deliveries with their kind |
| [`bin/idupi-phone.mjs`](../bin/idupi-phone.mjs) (`idupi-phone.cmd`) | `idupi-phone status`, `screen`, `tap`, `long-press`, `type`, `scroll`, `back`/`home`/`recents`/`notifications`, `open`, `reply`, `open-alert`, `message <app> <to> <texto>`, `contacts <query>`, `wait`, `calendar [agenda\|free\|propose\|proposals]`, `shell [info\|scan\|trim-caches\|free-ram\|standby\|force-stop\|background\|disable\|enable\|uninstall\|batch]`, `guardian [list\|add\|remove\|run]`, `devices [list\|scan\|pair\|pin\|do\|set\|care\|explain\|apply\|revert\|adb-pair\|adb-connect\|adb-shell]`, `xiaomi [link\|status]`, `log`; see [`phone.md`](phone.md) |

Both CLIs read the token from `.idupi-token` or `IDUPI_TOKEN`, use `IDUPI_PORT`
(default `8788`) and print a hint pointing to `start-server.ps1` when the server
is unreachable.

## Environment variables

| Variable | Default | Effect |
|----------|---------|--------|
| `PORT` | `8788` | Server listening port |
| `IDUPI_TOKEN` | `.idupi-token` file | Bearer token override |
| `IDUPI_SHOW_TOKEN` | unset | `1` prints the full token on every start instead of the masked value |
| `IDUPI_REMOTE_INPUT` | enabled | `0` disables remote mouse/keyboard (`/screen/input` answers `403`) |
| `IDUPI_PORT` | `8788` | Port used by the CLIs |
| `IDUPI_PROJECTS_ROOT` | `%USERPROFILE%\Projects` | Root folder used by `POST /api/v1/projects/create` |
| `IDUPI_CORS_ORIGIN` | unset | Single explicit origin allowed for a trusted local web client; never `*` |
| `IDUPI_NO_LISTEN` | unset | `1` loads the server without listening (tests and tooling) |

## Runtime data on the PC

| Path | Contents |
|------|----------|
| `.idupi-token` | Access token (repo root) |
| `idupi-server/projects.json` | Registered projects and active project |
| `idupi-server/deliveries/` | Delivery index and file snapshots (newest 10) |
| `idupi-server/data/` | Phone inbox items/config, conversation digests, owner style samples, `phone-status.json`, `phone-calendar.json`, `phone-calendar-proposals.json`, `health.json`, `adb-targets.json` and `handoffs/<project>.md` (gitignored) |
| `idupi-server/logs/` | Server stdout/stderr from `start-server.ps1` |
| `%ProgramData%\IDUPI\` | Sensor helper, LibreHardwareMonitor DLLs and `sensors.json` |

## Layout

| Path | Role |
|------|------|
| [`index.mjs`](../index.mjs) | HTTP entry point, route chain, auth choke point, legacy chat and orchestrator routes |
| [`lib/`](../lib) | Route modules, PTY manager, deliveries, metrics, processes, screen stream, phone agent, calendar and health |
| [`screen-helper/`](../screen-helper) | Zero-dependency Go helper: screen capture and ConPTY host |
| [`web/`](../web) | Static browser terminal page |
| [`test/`](../test) | `node --test` suites |
