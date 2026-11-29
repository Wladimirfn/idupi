# Agent direct actions (phase 2, owner 2026-11-27 22:45)

Locator: `odd/tasks/agent-direct-actions.md` · Engram mirror: `odd/agent-direct-actions/tasks`
Branch: `feat/alert-actions` (published together with F1-F3)

## Objective

"Envía X a Y" gets done in one go, like Gemini: the phone resolves the contact
(tolerant of dictation errors) and sends through the shortest path, instead of
the agent walking the UI step by step. Approvals inside an owner turn never
interrupt a send, and a voice approval never types its own words into the chat.

## Evidence (turns 2026-11-28 01:36-01:42 UTC, approvals, logcat)

- `pat-77daadfbc3e4` "mi cachonín llamada": STT turned "Amada" (contact "Mi
  Canchonini Amada 🥰❤️") into "llamada"; the agent placed a WhatsApp call
  although the pending request (previous turn) was "send option 2".
- `pat-10ed9e9fbed2` "Envía el mensaje...": 10 UI steps; the send tap raised
  `apr-2fe2e9cd54ff` (`phone_detected_risky_target`, target "Enviar",
  `ownerTurnId` set) with `foregroundApp = com.twitter.android` while WhatsApp
  was in front, so the owner-turn grant did not apply.
- Voice approval: `ApprovalScreenReader: append to compose field: ok` three
  times (22:39:46, :56, 22:40:05): "envía" and "elimina enviar" were typed
  into the chat instead of approving/rejecting; then notification fallback,
  rejected.

## Contract

- Phone command `message`: `{ "type": "message", "args": { "app":
  "whatsapp|telegram|messenger|instagram|sms", "to": "<name as said>",
  "text": "<message>" } }`. Risk category `message` (auto-approved in owner
  turns). The phone resolves `to` with the contact matcher, then sends by:
  1. a live notification reply action for that app+conversation
     (ReplyActionRegistry) — no UI;
  2. WhatsApp only, contact with a phone number: open
     `https://api.whatsapp.com/send?phone=<digits>&text=<urlencoded>` in
     `com.whatsapp`, wait for the chat, tap `com.whatsapp:id/send` (internal
     tap inside the approved command: no second approval);
  3. in-app search fallback run by the phone as one command (open app, search
     the name, open the first exact/fuzzy hit, type, send).
  Result text: `sent via reply|link|search to "<resolved name>"`, or a
  failure `ambiguous: A | B | C`, `not found`, `no path: <reason>`.
- Phone command `contacts`: `{ "type": "contacts", "args": { "query":
  "<text>", "limit": 5 } }` -> lines `name<TAB>score<TAB>sources<TAB>phone(0|1)`
  (sources: `contacts` = Android Contacts with READ_CONTACTS, `chats` = chat
  titles seen in captured notifications).
- Matcher (pure, tested): case/accent/emoji-insensitive tokens, edit distance
  per token, prefix/containment, nickname tokens; scores 0..1; a single hit
  >= 0.8 with a 0.15 lead resolves, otherwise ambiguous.
- Agent (server prompt): prefer `message` for any send; use `contacts` only
  to disambiguate; never call unless the request clearly asks to call
  (llama/llámala/llamar a); a pending request from `<recent_turns>` wins over
  a reinterpretation, and a word that matches part of a contact name being
  asked about is that name (STT errors: "llamada" ~ "Amada").

## Tasks

- [x] T1 App: owner-turn grants apply to phone-detected risky taps whatever
      the foreground app (non-money), and the foreground package comes from
      the accessibility active window, not a stale tracker. Tests.
- [x] T2 App: voice approval classifier: approve = sí/dale/ok/envía/enviar/
      envíalo/mándalo/hazlo/listo/confirmo...; reject = no/cancela/elimina/
      borra/para/detente...; compose append only with an explicit prefix
      (agrega/añade/escribe ...) and never the decision words. Tests.
- [x] T3 App: `message` and `contacts` executors + pure contact matcher,
      chat-title source from captured notifications, READ_CONTACTS request
      in Ajustes (optional source). Tests.
- [x] T4 Server: `message` / `contacts` command types (validation, risk
      `message`, CLI, docs), phone-agent prompt rules above. Tests.
- [x] T5 Live (owner 23:50 "ya fue mejor"; turns 02:45-02:46 UTC: `message` alone, `contacts` once, `IdupiMessage: path=link app=whatsapp`): "envía hola a mi cachonín amada" sends in one command; a
      dictation error still resolves; voice "envía" approves.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` touched files + full suite (known flakes).

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | a16208b | work-1: `ForegroundPackagePolicy` (active window first; the evidence's stale `com.twitter.android` loses to `com.whatsapp`), owner-turn grants allow phone-detected risky taps except money. |
| T2 | f2d672a | work-1: `ApprovalAnswerClassifier` (reject first; "envía"/"enviar" approve, "elimina enviar" rejects), unclear re-asked once then notification, never appended; edits only with agrega/añade/escribe/pon. |
| T3 | 0240ecb | work-1: `message` / `contacts` executors, `ContactMatcher` ("mi cachonin llamada" -> "Mi Canchonini Amada"), `ChatTitleStore`, optional READ_CONTACTS card (Ajustes > Asistente del teléfono), reply -> WhatsApp link (+56 default) -> search routine, tag `IdupiMessage`. App 1737 ok. 1.88-envio-directo (versionCode 89). |
| T4 | 73a6b9b | work-2 (stuck on the full-suite screen-stream hang; parent stopped it and committed): command types, risk (`message` = message, `contacts` free), CLI, docs, prompt rules (one `message`, no calls unless asked, pending request wins, STT name errors). Touched tests 141 ok; full suite not rerun (known hang). Server restarted 23:10, 1.88 installed by adb. |
