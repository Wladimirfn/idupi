# Alert actions (phase 2 backlog F1)

Locator: `odd/tasks/alert-actions.md` · Engram mirror: `odd/alert-actions/tasks`
Branch: `feat/alert-actions` (from main 3a94d6c + the phase 2 backlog doc)

## Objective

An instruction written on an alert gets done where it belongs: phone actions
(reply, open, call, take a photo...) run on the phone, investigation runs on the
PC. "Abrir" on an alert goes straight to the original message or app in one tap.
The phone agent is resourceful and asks only for the approvals that matter.

## Owner rules (2026-11-27 15:10)

- "Que haga las cosas siendo muy intuitivo para que logre los objetivos, pero con
  la aprobación justa, como yo hablándote a ti." The owner can ask "abre la cámara
  y toma una foto", "mira mis procesos y optimiza los recursos" or anything else,
  and it must not end in "no tengo los permisos / no tengo las aprobaciones".
- Use the IDUPI fleet to move fast, test and improve.
- Neutral Spanish (tú) in UI copy and agent answers.

## Evidence

- `inb-81b7f4fd44bb` (Messenger, Gustavo, Blackview BL8800): instruction
  "envíale el mensaje que sí se puede bajar el precio y que me dé un valor" went
  to the read-only PC investigation agent (`idupi-server/lib/inbox-agent.mjs`,
  interaction runner in `inbox-routes.mjs`), answer "no puedo enviar mensajes".
- The app already captures notification reply actions per conversation
  (`InboxNotificationListener.registerReplyAction`, `ReplyActionRegistry`).

## Contract

- Routing (server): an alert instruction runs as a phone-agent owner turn
  (consent = the owner wrote it) with the alert as context (app, sender,
  conversation, text, summary, suggested reply, recent messages of the same
  conversation), unless a project is selected AND the instruction is
  investigative (no phone verb such as envía/responde/contesta/escríbele/
  manda/abre/llama/agenda/recuérdame), which keeps the PC investigation agent.
  The interaction answer is the turn's final answer; progress shows as today.
- Phone command `reply`: `{ "type": "reply", "args": { "conversationKey":
  "<key>", "text": "<message>" } }` (plus optional `alertId`). The phone sends
  it through the captured reply action (RemoteInput) of that conversation. If no
  live reply action exists it fails with "sin respuesta rápida" so the agent
  falls back to opening the app and typing. Risk category `message`.
- Phone command `open-alert`: opens the original message (cached content intent
  of the captured notification), falling back to launching the app.
- Alertas "Abrir" button: the same open path, in one tap.
- Approvals in an owner turn: auto-approved for every category except money
  (payments, transfers, banking confirmations stay on the notification). The
  agent prompt carries the judgment: act on clear requests, ask in the answer
  only when the request is genuinely ambiguous or irreversible and not named.
- Agent ethos (phone-agent prompt): resourceful; try the shell bridge, the
  accessibility actions and app navigation before saying something cannot be
  done; never answer "no tengo permisos/aprobaciones" when a path exists.

## Tasks

- [x] T1 Server: alert-instruction routing to a phone-agent turn with alert
      context; `reply` and `open-alert` command types (store validation, risk,
      CLI); owner-turn auto-approval for all non-money categories; prompt ethos.
      Tests.
- [x] T2 App: `reply` executor through `ReplyActionRegistry` (keyed by the
      conversation key the server sends); cache content intents per captured
      notification; `open-alert` executor; Alertas "Abrir" button; phone gate
      accepts owner-turn grants for non-money categories. Tests.
- [x] T3 Live: the Gustavo-style instruction on a real alert sends the reply;
      "Abrir" opens the Messenger/WhatsApp thread; "abre la cámara y toma una
      foto" from the bubble works.
- [x] T5 Suggested reply after "Abrir" (owner 2026-11-27 17:00, "como la
      burbuja de Messenger pero con nuestro estilo"): "Abrir" marks the alert
      handled (it leaves Alertas); when the alert is a message with a ready
      suggested reply, the bubble gives a light wiggle (plus a light haptic
      tick), shows a text-sized chip with the suggestion for a few seconds,
      then keeps a red dot badge ("tengo tu sugerencia lista"); tapping the
      bubble opens a compact card (only as big as the text) with "Copiar" and
      "Pegar" (pastes into the focused input of the chat through
      accessibility); no big panel. The badge clears when used or dismissed.
- [ ] T4 Release: version bump, PR, release notes.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease` (JUnit4).
- Server: `node --test` on touched files + full suite (known flake:
  sessions-runtime OpenCode SIGTERM, pty-manager real cmd.exe timeout).

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | 0bebb50, f40236d | worker work-2: `alert-routing.mjs` (phone by default; PC only with a project and no phone verb), alert instruction as a real owner turn with an `<alert_context>` DATA block, `reply` / `open-alert` commands + CLI + docs, owner turns auto-approve every category except money, resourceful-ethos prompt ("aprobado" approves the proposal). Follow-up f40236d (work-1): the interaction POST starts the turn and returns `interaction.turnId`. Server tests 197 ok; full suite only the known flakes (sessions-runtime SIGTERM, screen-stream timing). |
| Closed | (docs) | Owner 18:02: "funcionó bien, lo damos como cerrado". Log on 1.83: "keyguard unlocked" 18:00:21 (the missed-unlock fix), Instagram 18:01:03 and WhatsApp 18:02:06 each: suggestion consumed -> chip -> card -> paste ok. Alert instruction -> phone reply, "Abrir" to the exact chat, suggestion bubble all proven live. Remaining: T4 PR + release when the owner asks. |
| Keyguard fix | f19424f | After 1.82 the suggestion never showed on Instagram, WhatsApp or mail: `IdupiBubble` "pending waiting: bubble not attached" until expiry. Cause: 1.82 was installed on a locked phone, the service logged "keyguard locked" at 17:46:44 and never got the unlock broadcast, so the gate kept the bubble hidden for every later use (no "keyguard unlocked" line). Fix: `onAccessibilityEvent` re-reads the keyguard on every TYPE_WINDOW_STATE_CHANGED. Mail alerts carry no suggestion by design (T5 scope: chat messages). 1.83 (versionCode 84) installed on the locked phone (same condition) for the retest. |
| T5 live | (paste fix commit) | 17:43 owner on 1.81: `IdupiBubble` shows offer -> pending -> target foreground (+268 ms) -> consumed -> chip -> card -> paste ok. Only flaw: "Pegar" produced "Mensaje hola amor..." because WhatsApp reports its empty-field placeholder as the node text; `ComposeFieldText.typed` now ignores the hint (isShowingHintText / text == hintText), 4 tests. 1.82 (versionCode 83) installed. |
| T5 fix | 3a4263c, 6c36d4a | 1.80 live: the alert left Alertas but no wiggle/chip/dot ever showed (Instagram alert with a ready reply included); the path had no logs. Cause (code reading): `offer()` ran synchronously while IDUPI's own activity was in front and a non-collapsed/absent bubble silently dropped it. Fix (work-1): pending offer (60 s, target package), consumed when the target app is in front and the bubble is collapsed (retries every 500 ms up to 10 s, wakes on visibility/collapse/package change), temporary bubble session when the owner's bubble is off (never over keyguard, hides after use or 2 min), `IdupiBubble` logs. App 1593 ok. 1.81 (versionCode 82) installed by adb. Live retest pending. |
| Abrir live | (docs) | Owner 17:00: "Abrir" opens the exact chat on WhatsApp, Instagram and Gmail for alerts that arrived after 1.79; the launcher+toast cases were alerts captured before the update (taps at 16:47:37, install 16:47:19). |
| Abrir fix | da13391 | Owner on 1.78: "Abrir" started the navigation turn (bubble + agent searched the WhatsApp chat and got lost on an Outlook mail); owner: "abrir no es interactuar con el agente, el usuario quiere ir por su cuenta a verlo", it must work like an Android notification tap. Removed the agent path: cached content intent -> active notification -> launch app + toast "El aviso original ya no está disponible; se abrió la app." New `NotificationOpenTargetPolicy`: never caches group summaries or aggregation rows, newest child per conversation wins, cached under conversation and notification keys, also for children not uploaded (the old last-write-wins cache could hold a home-opening intent: likely cause of WhatsApp home). App 1578 ok. 1.79 (versionCode 80) via Entregas `dlv-0aab70d1d6db`. Note: the intent cache lives in memory, like the notification itself; it empties when IDUPI is updated or the phone reboots. |
| T3 live 1 + fixes | 3b84fdd, 60e6973 | Owner 15:57: Gustavo instruction sent the message (agent used `open-alert` + Messenger navigation, the old notification had no live reply action); "abre la cámara y toma una foto" worked. Asked: show the result in the bubble, make the handled alert disappear, and "Abrir" must land in the chat (an older WhatsApp alert opened WhatsApp home: the in-memory content-intent cache was emptied by the update). Fixes (work-1): finished alert interactions open the bubble with the answer (notification fallback), done phone interactions set the item `handled`, "Abrir" order = cached intent -> active notification -> navigation turn ("Abre la conversación «X» en <app>...") -> launcher. Server 39 ok, app 1573 ok. 1.78 (versionCode 79) published through Entregas (`dlv-a637dff3d2c0`), server restarted. |
| T2 | e2f86b2 | worker work-1: `reply` through `ReplyActionRegistry` (`app|conversation` key, alertId fallback, "sin respuesta rápida"), content intents cached per conversation (LRU 200), `AlertOpener` (content intent with background-start opt-in, launcher fallback), "Abrir" on alert cards and the Interactuar sheet, gate accepts owner-turn grants except money, process-level `AlertInteractionTurns` registration fed by the item poll. `:app:testDebugUnitTest` 1561 ok, `assembleRelease` ok. 1.77-acciones-alertas (versionCode 78) published through Entregas (`dlv-511fb24f5820`, adb was off); server restarted 15:51. |
| T5 | 3a4263c | "Abrir" now marks the item handled after a successful open (cached intent, active notification or launcher fallback) and offers `suggestedReply` to the collapsed bubble for message alerts only. New pure `SuggestionBubblePolicy` (state machine, eligibility excluding mail/promotions, chip 70% / 4 lines) with 6 JUnit tests; process bridge `SuggestionBubbleHost`; overlay wiggle + haptic, 3 s text-sized glass chip, red dot, compact anchored card with Copiar / Pegar / X / outside dismiss; "Pegar" reuses `ApprovalScreenReader.append` with copy fallback. `:app:testDebugUnitTest` 1584 ok, `assembleRelease` ok. 1.80 (versionCode 81). |
| T5 live fix | (working tree) | Live 1.80: "Abrir" left Alertas but the bubble never showed the wiggle/chip/dot and no logs existed for the path. Cause: the one-shot `offer` ran while IDUPI's own activity was still in front and `offerSuggestion` silently returned false. Fix: `SuggestionBubbleHost` keeps a pending offer (text, source package, 60 s expiry); the overlay consumes it after the target package reaches the foreground (window event or 500 ms polling) or the 800 ms ready delay, retries every 500 ms up to 10 s and re-tries on visibility/mode changes; an expanded panel waits and shows after collapse. Bubble setting off: a suggestion-only temporary session (same gate override as the assistant, but still requires phone control + accessibility and never keyguard) shows the bubble and hides it on use/dismiss or after 2 min. Logs under `IdupiBubble` (offer/pending/consumed/dropped with reason/chip/card/copy-paste; never text or names). New pure `SuggestionOfferPolicy` + pending/expiry/consume tests; `BubbleGate` suggestion-session tests. `:app:testDebugUnitTest` 1593 ok, `assembleRelease` ok. |

## Next step

Live-validate the T5 pending-offer fix on a phone: "Abrir" on a message alert
with a ready reply must leave Alertas, then the chip must appear next to the
bubble once the chat is in front (check `adb logcat -s IdupiBubble`); the dot
opens the compact card and "Pegar" writes into the chat input. Also test with
the owner's bubble setting off (temporary session) and a locked phone (nothing
may appear above the keyguard). Then T4 release.
