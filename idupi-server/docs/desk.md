# IDUPI Desk — PC assistant API and panel

`/desk` is the PC half of the IDUPI Desk: a chat panel served by the server
where the owner asks the PC agent to read files, open things, keep a terminal
running in a project, or do something on the phone. The native always-on-top
bubble (G4b) will host this same page in WebView2; the page works on its own in
any browser on the PC.

Everything except the static page requires the bearer token, exactly like the
rest of `/api/v1/*`. The page itself is served before the token check but only
to loopback clients, same as `/terminal`.

## How to open it

1. Start the server on the PC (`idupi-server/start-server.ps1`, or however the
   owner normally starts it).
2. Open `http://127.0.0.1:8788/desk/` in a browser on that PC.
3. Paste the token from `.idupi-token` (or open
   `http://127.0.0.1:8788/desk/#token=<token>` once; the page moves it to
   sessionStorage and strips the fragment from the address bar).

Only loopback clients can load the page; a phone on the LAN gets `403`.

## Routes

Source: [`lib/desk-routes.mjs`](../lib/desk-routes.mjs).

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/v1/desk/turns` | one owner request: `{ text, attachmentIds?, projectId? }` → `202 { turn }` |
| GET | `/api/v1/desk/turns?limit=20` | recent turns, newest first |
| GET | `/api/v1/desk/turns/{id}?wait=0..30` | one turn; holds until it changes or `wait` elapses |
| POST | `/api/v1/desk/turns/{id}/cancel` | cancel a queued/running turn |
| GET | `/api/v1/desk/stream` | SSE: `snapshot`, `turn`, `turn_delta`, `turn_finished`, `approval`, `approval_resolved`, `notification`, `notification_removed`, `trust` |
| POST | `/api/v1/desk/attachments?name=<file>` | raw body upload (≤ 50 MB), answers `201 { attachment }` |
| GET | `/api/v1/desk/approvals` | pending command approvals |
| POST | `/api/v1/desk/approvals/{id}` | `{ decision: "approve" \| "reject" }` |
| GET/POST | `/api/v1/desk/trust` | read or set “Modo confianza” (`{ enabled: bool, forever?: bool }`) |
| GET | `/api/v1/desk/projects` | registered project list for quick-open |
| POST | `/api/v1/desk/actions/open-terminal` | `{ projectId, agentId? }` (called by `idupi-desk`) |
| POST | `/api/v1/desk/actions/open` | `{ target }`, a path or http(s) URL; executable/script/shortcut files and non-loopback URLs with a query/fragment are refused |
| POST | `/api/v1/desk/actions/copy` | `{ text }` |
| POST | `/api/v1/desk/actions/run` | `{ command }`; needs `x-idupi-desk-turn`, parks an approval, then runs |
| POST | `/api/v1/desk/presentations` | `{ template, title, subtitle?, images, notes? }`: builds a `.pptx` from pulled images and registers it as a delivery (see [Presentations](./presentations.md)) |
| POST | `/api/v1/desk/notifications/{id}/reply` | `{}` uses the item's suggested reply; `{ text }` overrides |
| POST | `/api/v1/desk/notifications/{id}/open` | asks the phone to open that alert |

Turns are serialized: one desk agent child at a time, and a new request
supersedes the previous queued/running one, exactly like the phone bubble.

## The desk agent profile

Source: [`lib/desk-agent.mjs`](../lib/desk-agent.mjs).

It is a **second profile**, not a loosened phone profile. The phone profile in
`phone-agent.mjs` still gets only `idupi-phone` and no file tools.

| Concern | Desk profile |
|---------|--------------|
| CLI | Claude only (`--output-format stream-json`, partial messages) |
| Pre-approved | `Read`, `Glob`, `Grep`, `idupi-phone`, `idupi-desk` |
| Denied | `Edit`, `Write`, `MultiEdit`, `Task`, `WebFetch`, `WebSearch`, every other Bash |
| Working dir | desk workspace (`data/desk`, attachments included) or the named project |
| Secrets | `IDUPI_*TOKEN*` scrubbed; `Read`/`Grep`/`Glob` deny rules for `.idupi-token`, the server data secrets (Xiaomi extractor area, `*token*`, `*.key`, `credentials*`) and `local.properties`/`keystore.properties`/`*.keystore` |
| Liveness | `activity` / `lastActivityAt`, 10 minute cap, 60 s stall in the panel |
| Output | final answer stored with the phone turn caps (1200 chars) |

### Approvals: the documented choice

Claude Code 2.1.x can be told who answers a permission prompt, but the server
does not ship a verified host permission tool, and `-p` turn prompts have no
interactive answer path. What **is** verified and used here:

- `--permission-mode dontAsk` + `--permission-prompts none` denies every
  non-pre-approved tool itself. Nothing hangs waiting for an answer.
- The desk profile therefore pre-approves only read-only file tools and the two
  helper CLIs, and **every other command goes through
  `idupi-desk run "<command>"`**.
- `idupi-desk run` posts the command to `/api/v1/desk/actions/run`, the server
  parks an approval in the panel and the CLI blocks. The command executes only
  after **Aprobar**. **Rechazar**, a 120 s timeout or a cancelled/finished turn
  all mean “nothing ran”.
- The CLI carries the live turn id in `IDUPI_DESK_TURN_ID`; the route refuses a
  `run` that does not belong to a running desk turn. The shared bearer token is
  not an approval by itself.
- `BASH_DEFAULT_TIMEOUT_MS` is raised to 300 s for the child so the CLI can
  wait for the owner without the agent's own Bash tool cutting it off.
- **Modo confianza** skips the approval card for `idupi-desk run` and lets
  `idupi-desk open` launch executables, scripts, shortcuts and any http(s) URL.
  It lasts 2 hours, or with **Siempre** (`forever: true`) until the owner turns
  it off; "always" is kept in `data/desk-trust.json` across restarts. Token and
  secret read denials and log redaction apply in every mode.

A file is therefore changed by an approved `idupi-desk run` command (for
example PowerShell), never by a silent `Write`. This is deliberate: the owner
sees the exact command before it executes.

### Opening files and URLs (`open`)

`open` is pre-approved, so it only accepts shapes the default app cannot use to
run code:

- Folders are always allowed; opening one only shows its contents.
- Files with an executable, script, installer or shortcut extension are refused
  with `BLOCKED_TYPE` (`.exe`, `.bat`, `.cmd`, `.com`, `.scr`, `.pif`, `.hta`,
  `.msi`, `.msp`, `.lnk`, `.url`, `.ps1`, `.psm1`, `.vbs`, `.vbe`, `.js`,
  `.jse`, `.wsf`, `.wsh`, `.reg`, `.cpl`, `.jar`, `.appref-ms`,
  `.application`, `.settingcontent-ms`, `.library-ms`, `.scf`, `.inf` and the
  rest of the Windows blocked-extension set). Trailing dots/spaces and NTFS
  alternate-stream syntax (`file.txt:stream`) are refused the same way, and a
  symlink whose real target has a blocked extension is refused too.
- An http(s) URL is allowed when its host is loopback (`localhost`,
  `127.0.0.1`, `[::1]`) or when it carries **no** query string and **no**
  fragment. Anything else answers `NEEDS_APPROVAL`: a non-local URL with a
  query could carry a token the owner never saw in the card.

`BLOCKED_TYPE` and `NEEDS_APPROVAL` tell the agent to use `idupi-desk run`,
which parks an owner approval. The same rule is in the desk agent prompt.

Approval cards strip bidi controls and zero-width characters from the shown
`detail` and set `suspicious: true`; the panel then shows a visible
**“El comando contiene caracteres ocultos”** warning. `run` refuses such a
command outright (`HIDDEN_CHARACTERS`) because the shown and executed strings
would differ.

If an approval is approved after its turn was cancelled, superseded or already
finished, the route answers `409 TURN_ENDED` and executes nothing.

### Open project terminal and G1

`lib/desk-actions.mjs` exposes an injectable
`openProjectTerminal({ projectId, agentId })`. The default implementation
validates the **registered project id**, creates a plain PTY in that project
through the existing `PtyManager`, and best-effort opens `/terminal/` in the
browser.

Agent-aware PTY creation is task **G1** and lands on another branch. Until it
exists:

- `agentId` is accepted and reported back as `agentApplied: false`;
- the terminal is the default shell in the project directory;
- the TODO in `createProjectTerminalOpener` names G1 so the wiring is not
  forgotten.

## Attachments

Source: [`lib/desk-workspace.mjs`](../lib/desk-workspace.mjs).

- Raw body + `?name=<file>`; the server reads the bytes (50 MB cap) and stores
  them in `data/desk/attachments/` as `<att-id>-<sanitized-name>`.
- Names drop directories, control and reserved characters, Windows device
  names and excess length; an unusable name becomes `archivo`.
- The turn prompt lists each attachment's absolute path; images are just files
  the model can `Read`, which is what lets it actually work on them.
- Attachment contents and names never reach the server log.

The panel uploads every dragged or pasted file with the same route.

## Phone notifications

Source: `inbox-store` + `lib/desk-routes.mjs`.

The panel streams only **open items the inbox classified as important**
(`state === "open"`, `importance === "high"`), with `appLabel`, sender,
conversation, a 160-character text and the item id. These fields are the
owner's own notification content: they go to the localhost panel and are never
logged.

- **Responder** queues a `reply` command on the existing phone command queue
  with the item's conversation key and its suggested reply. Sends outside an
  owner turn still wait for the owner's approval **on the phone**, which is the
  existing safety rule; the panel never invents an approval.
- **Abrir en el teléfono** queues `open-alert`.
- **Pedir al agente** only prefills the composer with the notification as
  context; it sends nothing.

## Privacy

- The server log for desk carries only the opaque turn id and a fixed outcome
  word (`created`, `done`, `failed`, `cancelled`), plus fixed route names.
- Prompts, answers, commands, attachment names and notification text are never
  logged.
- The approval command is shown only in the owner's panel; step records keep
  just the helper subcommand (`idupi-desk run`), never its arguments.
- Auth rejections (`server-auth.mjs`) log the method, the pathname (never the
  query or fragment), the remote address and a fixed reason kind with lengths
  only: no character of the presented token, of the expected token or of the
  `Authorization` header.

## Known limitations

These two findings from the security audit are **not** fixed here; they are
documented so nobody assumes more protection than exists:

- **Bash prefix allowlist (M1).** The desk profile pre-approves Bash only for
  the `idupi-desk` and `idupi-phone` command prefixes, and Claude Code matches
  those prefixes itself. A prefix allowlist is not an argument parser: the model
  can still pass any arguments a single helper call supports, and each helper's
  own validation is the real boundary. Anything outside the two helpers still
  requires `idupi-desk run`.
- **Second factor for approvals (M2).** Aprobar is one click in a browser
  session that can also read the bearer token from disk. There is no TOTP, push
  confirmation or separate secret for approvals, so a compromised owner session
  can approve its own commands. The approval protects against an agent acting
  silently; it is not protection against a compromised PC account.

## Tests

```
node --test idupi-server/test/desk-agent.test.mjs
node --test idupi-server/test/desk-workspace.test.mjs
node --test idupi-server/test/desk-approvals.test.mjs
node --test idupi-server/test/desk-actions.test.mjs
node --test idupi-server/test/desk-routes.test.mjs
node --test idupi-server/test/desk-web-routes.test.mjs
node --test idupi-server/test/desk-auth-order.test.mjs
node --test idupi-server/test/idupi-desk-cli.test.mjs
node --test idupi-server/test/server-auth-log.test.mjs
```

They cover: the desk argv never equals the phone argv; approval approve,
reject, timeout, cancel and trust bypass; attachment name sanitizing and the
byte cap; the SSE notification filter; the desk route mounted after
`requireAuth` and the attachment-only body limit; CLI parsing.
