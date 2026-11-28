# Notification flow: stacking + Navi bubble (phase 2 backlog F2 + F3)

Locator: `odd/tasks/notify-flow.md` · Engram mirror: `odd/notify-flow/tasks`
Branch: `feat/alert-actions` (continues on top of F1; published together)

## Objective

Messages from the same person (chat and email) become one alert that is
re-summarized with the whole stack and ready to answer; group chats are
summarized every so often or on "resumir ahora"; the bubble pops "Navi"-style
with processed items by the owner's level, lists them on the minimized side and
answers in one tap; the bubble header uses icons (minimize, expand -> Alertas).

## Owner request (2026-11-27)

- "Apilarlos y obtener más contexto y volver a pensar" when the same person
  sends a second message (chats and email); reply to each or to all.
- Groups: summarize every so often, or "resumir ahora".
- Bubble: pops showing the processed notification (messages + alerts by the
  chosen level: only high, or medium + high plus messages), tap to answer; the
  minimized side lists notifications; minimize as an icon plus an expand icon
  that opens IDUPI Alertas.
- IDUPI should route notifications instead of letting them show and then
  clearing them (researched last, T7).

## Evidence (explore-1 map, 2026-11-27)

- One server item per notification; one serialized agent run per message
  (`inbox-routes.mjs` analyze, context = 5 earlier items via `store.related`).
- Digests exist (`inbox-digest.mjs`, prompt + cache) but run only on demand
  (Alertas auto-asks at >= 3 messages while the screen is open).
- No group signal: `MessagingStyle.isGroupConversation` is never read; the
  conversation key is the group name or the contact name.
- Phone notifier posts one notification per item; the bubble has no inbox
  source; header has a text "Minimizar" button; `openAlerts()` exists.

## Decisions (orchestrator, owner trusts the choices)

- 1:1 chats and email: per-message analysis keeps giving importance, but its
  context becomes the whole open stack of that conversation (cap 20), so the
  newest item's summary and suggested reply cover every unanswered message.
  Bursts are debounced (wait ~15 s of quiet before analyzing a conversation).
- Groups (`isGroup`): no per-message run; a server timer digests open group
  conversations every N minutes (default 30, setting) and "resumir ahora" runs
  it at once (Alertas, phone notification action, bubble). The group digest
  also returns an importance (high when the owner is mentioned or asked).
- Phone notifications: one per conversation (updated in place) instead of one
  per message, with actions "Responder" (suggestion through the quick reply)
  and "Resumir ahora" (groups).
- Bubble pops: owner setting "Avisos en la burbuja": Solo importantes | Medios
  e importantes + mensajes (default the second). A ready item at that level
  makes the bubble wiggle, show a text-sized chip ("Ana · 3 mensajes: …") and
  keep a count badge. Tapping the badged bubble opens a compact list card (not
  the big panel): per row sender, summary, and buttons Responder (sends the
  suggested reply), Abrir (F1 path), Copiar; "Ver en Alertas" at the bottom.
  The F1 suggestion becomes one row type of the same card.
- Reply to all = one message for the stack (existing group reply); reply to
  one message is out of scope for now.

## Tasks

- [x] T1 Server: `isGroup` on items; stack-aware per-message analysis (open
      stack as context, cap 20, 15 s debounce per conversation); group
      conversations skip per-message runs; group digest timer (default 30 min,
      configurable) + on-demand digest returning importance; API exposes stack
      count and the latest digest on items. Tests.
- [x] T2 App capture + notifier: read `isGroupConversation` (MessagingStyle)
      and send `isGroup`; one phone notification per conversation (updated in
      place) with "Responder" and, for groups, "Resumir ahora"; Alertas
      conversation card uses the stack summary/reply and shows "Resumir ahora"
      for groups. Tests.
- [x] T3 Bubble Navi: `InboxAlertHost` (mirrors `SuggestionBubbleHost`) fed by
      newly-ready items at the owner's level; wiggle + chip + count badge;
      compact list card with Responder / Abrir / Copiar; F1 suggestion merged
      as a row type. Tests for the policy/state.
- [x] T4 Bubble header: icon buttons (minimize glyph, expand -> Alertas via
      `openAlerts()`); content descriptions for accessibility.
- [x] T5 Setting "Avisos en la burbuja" (Ajustes > Alertas) + group digest
      interval.
- [x] T8 Handled per conversation: "Abrir"/"Responder" from Alertas, the
      bubble list or the notification close the WHOLE open stack of that
      conversation (live 2026-11-27 22:59: superseded items stayed open, so the
      card never left Alertas; Mercado Pago/WhatsApp opened from the bubble
      stayed too).
- [x] T9 Owner opens the chat on his own: when the owner opens a conversation
      with a pending alert outside IDUPI (source app cancels its notification
      while in front, or the chat title matches), the conversation is marked
      handled and its suggested reply is offered to the bubble (waits if the
      analysis is still running).
- [x] T10 Learn how the owner writes, per contact: owner's own lines (from
      MessagingStyle: messages from the style's user, e.g. "Tú") are style
      samples, never alerts (live: a "Tú" alert appeared); plus the text the
      owner sends from the chat (compose field cleared after a send). The
      server keeps the last samples per conversation (and a global set) and
      the stack analysis, digests and alert turns write suggested replies in
      the owner's voice for that contact (vocabulary, length, emojis, slang,
      affection), never more formal than the samples. Owner example: IDUPI
      suggested "Mi amor, te entiendo, qué frustrante..." while he wrote
      "Pucha amochito nada que hacerle :( a la vida profesores de mrd...".
- [ ] T6 Live test on the owner's phone.
- [ ] T7 Research then implement: keep the source app's notification from
      showing (per-app channel muting through the shell bridge, DND policy or
      snooze), so IDUPI is the one that notifies. Owner 2026-11-27 20:40:
      "avancemos" while T6 soaks. Split:
  - [x] T7a Helper 0.6 (d7c81e5, work-1; app 1658 + helper 13 tests ok,
        live probe rides T7b's toggle): actions `channels <pkg>` (id, name, importance,
        ringtone usage flag) and `channel-importance <pkg> <channelId> <1..5>`
        (never 0/NONE: it blocks listener delivery) through the hidden
        `INotificationManager.getNotificationChannelsForPackage` /
        `updateNotificationChannelForPackage` (shell holds STATUS_BAR_SERVICE;
        the adopted identity must pass `enforceSystemOrSystemUI`); the bridge
        starts with `am instrument --no-hidden-api-checks`. Live probe on the
        S24 before T7b.
  - [x] T7b (cf14783 work-1 + e40f66e dedupe; app 1686 ok; live pending)
        App "Avisos solo de IDUPI" (Ajustes toggle, off by default): for
        each followed chat/mail package, lower every channel above LOW to LOW
        and persist the original importance; skip call/ringtone channels
        (ringtone audio usage or call|llamada|voip in id/name) so calls still
        ring; a newly seen channel above LOW on a captured post is lowered and
        recorded; restore everything on toggle off and when the listener
        disconnects or capture is unhealthy; the A1 clear and InboxNotifier
        keep working as today, and IDUPI posts an immediate audible notice for
        captured chat messages from muted packages (updated by the processed
        alert). Tests.

## T7 progress (2026-11-27 20:52)

- T7a d7c81e5 (work-1): helper 0.6 `channels <pkg>` / `channel-importance
  <pkg> <id> <1..5>` via hidden INotificationManager; bridge starts with
  `--no-hidden-api-checks`.
- T7b cf14783 (work-1): Ajustes -> Alertas card "Avisos solo de IDUPI"
  (`inbox_quiet_alerts_enabled`, default off); `data/inbox/quiet/` ledger
  persisted before each write, call/ringtone channels skipped, restore on
  toggle off / listener disconnect / unfollow, retry on bridge ready; IDUPI
  notice on channel "Mensajes de tus apps", same conversation id as the stack;
  logs `IdupiQuiet`.
- e40f66e (parent review): chat apps re-post the same notification, which
  rang IDUPI again for the same message; `QuietNoticeDedupe` keeps the last
  announced text hash per conversation, cleared on closure. 4 tests.
- 1.86-avisos-idupi (versionCode 87) via Entregas `dlv-d8c172f54efc` (owner
  away from home, adb off). Live probe pending: toggle on, check `IdupiQuiet`
  for helper SecurityException (adopted identity vs enforceSystemOrSystemUI),
  WhatsApp message arrives silent from WhatsApp and audible from IDUPI, calls
  still ring, toggle off restores.

- Live 21:27 (1.86 + helper 0.6 installed by adb): toggle on ->
  `apply(enabled): packages=75 lowered=263 failed=7` (the 7 = uninstalled
  followed apps). dumpsys: WhatsApp individual_chat_defaults_4 and
  group_chat_defaults_5 = 2, voip_notification_15 untouched = 4. The adopted
  identity passes; the hidden API works on One UI 8.
- Bug found live: 1.86 kept helper 0.5 running ("acción inválida"): an app
  update does not stop the helper instrumentation and recovery returned
  AlreadyActive. 267ae72: recovery treats an outdated helper as Proceed
  (reinstall + restart), and MY_PACKAGE_REPLACED runs the recovery. 2 tests,
  app 1688 ok. Not installed yet (owner testing a WhatsApp message).

- Live 21:34-22:16 owner: quiet mode works ("todo llega a IDUPI"), but the
  suggestion bubble showed only for the first message. Logs: the Navi card
  row "Abrir" (21:39, 21:46) closed the conversation with no offer, and the
  quiet notice opened the source app directly (no close, no offer).
  a2b23eb (work-1): `ReadySuggestionPolicy` shared by the bubble row, Alertas
  and the listener; quiet notice carries app/conversation extras and its
  REASON_CLICK removal runs the self-open close + offer. App 1696 ok.
  1.87-sugerencia-siempre (versionCode 88) installed by adb 22:27.

## T7 research (consult-1, 2026-11-27; AOSP android16 sources in the run log)

- No public listener-only switch hides another app's notification while
  keeping normal listener delivery. Channel IMPORTANCE_NONE or a disabled
  package blocks posting (the listener gets nothing).
- IMPORTANCE_LOW/MIN still posts to listeners with no sound and no heads-up
  (still in the shade, which A1 already clears after capture). AOSP lets shell
  call `INotificationManager.updateNotificationChannelForPackage`; whether the
  helper's adopted identity passes (the check may be UID-based) must be tested
  on the device.
- Snooze on post is too late to stop a heads-up/sound; `getSnoozedNotifications`
  is public (API 26) — a possible way to keep content intents across restarts.
- DND with exceptions is phone-wide and unsafe if IDUPI dies; Notification
  Assistant needs a signature|privileged|role permission (not for a sideloaded
  app).
- Candidate for T7: per-app channel importance LOW for followed chat apps via
  the helper (silent arrival) + A1 clear + IDUPI notifies, with a restore path
  (Ajustes toggle and an automatic restore when IDUPI's capture is unhealthy).

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` touched files + full suite (known flakes:
  sessions-runtime OpenCode SIGTERM, pty-manager real cmd.exe, screen-stream
  timing).

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | ef7626d | work-2: `isGroup`, `stackCount`, `supersededBy`, digest fields on items; 15 s debounce per conversation, newest item analyzed with the open stack (20 items, 16k chars), older entries settle without runs; groups stored ready/low and digested by `inbox-group-scheduler.mjs` every `groupDigestMinutes` (default 30); digest returns importance. Server tests 169 ok (spot 104 ok); full suite only the known sessions-runtime flake. |
| T3 + T4 + T5 | (working tree) | T5: `BubbleAlertLevel` DataStore key next to the phone bubble switch ("Solo importantes" / "Medios e importantes + mensajes", default the second); `InboxAlertsSection` shows both options and the group digest 15/30/60/120, saved on selection through `PUT /inbox/config` (`groupDigestMinutes` added to `InboxConfig`/`updateInboxConfig`; the Analyst Save preserves it). T3: pure `InboxAlertPolicy` (level/type qualification, superseded skip, newest per conversation, chip text, badge count, row actions) + `InboxAlertHost` fed once per newly-ready item by the listener's existing reminder poll; overlay reuses the F1 pending/gate/chip/card machinery, shows a count badge, and opens a compact scrolling card (4 rows visible) with Responder (quick reply + conversation `handled`), Abrir (F1 open path + handled), Copiar, "Ver en Alertas", and the F1 suggestion as a Pegar/Copiar row. T4: panel header now has compact "—" / "▤" glass icon buttons with content descriptions "Minimizar" and "Abrir Alertas". Full suite: `:app:testDebugUnitTest` 1629 ok, `assembleRelease` ok. No commit yet. |
| T8 | (working tree) | `InboxClosePolicy` removes every open item of the conversation; `InboxConversationClosures` (process-wide replay) lets Alertas and the bubble update at once. Alertas single card Abrir and Enviar/Editar sugerencia, conversation card Abrir/Enviar/Editar/Marcar todo atendido, bubble rows Responder/Abrir, and the notification action now use `setInboxConversationState(..., handled)` (never per-item) with an optimistic removal. The bubble host rows are dropped by conversation. Tests cover the close decision. |
| T9 | (working tree) | `ForegroundAppTracker` (accessibility window stream) + `onNotificationRemoved`: app-cancel only counts while its app is in front; the whole stack is bulk-closed and the newest ready reply is offered through `SuggestionBubbleHost` (awaiting map up to 5 min when the analysis is still running). The compose capture's chat header (WhatsApp contact id, Messenger/Instagram top band) feeds `InboxSelfOpenHost` immediately and the listener also matches the current foreground chat each tick. |
| T10 | (working tree) | Self lines: `MessagingStyle` user/Person and `Tú`/`You` fallback are detected in capture, never alerts; they are posted to `POST /inbox/style-samples` (source `notification`) under the real conversation (title/other participant, self-only titles skipped). Replies sent through `ReplyActionRegistry.send` (Responder, quick reply, agent reply, auto-reply) post source `reply`. Compose capture in the accessibility service observes editable, non-password text plus send taps, and posts the cleared text with source `compose` and the header conversation. New pure tests: self lines, send state machine, header matching, close decisions. Full suite `:app:testDebugUnitTest` 1649 ok, `assembleRelease` ok. Server T10 is the parallel worker's. |
| T8-T10 | e49cb28, 521e46b | Live 1.84 findings: superseded items stayed open (cards never left Alertas, also after bubble Abrir); a "Tú" alert from the owner's own reply; suggested reply far from the owner's voice. Server (work-2): per-item handled/replied closes the open stack, `inbox-style-store.mjs` (40 per conversation, 150 global, 10 min dedupe), `POST/GET /inbox/style-samples`, `fromOwner` messages become samples, `<owner_style>` block in stack/digest/alert prompts with voice-matching rules; 216 tests ok. App (work-1): conversation-wide close everywhere with optimistic removal (`InboxClosePolicy`, closure bus), self-opened chats (app-cancel while in front, chat header match) close the stack and offer the suggestion (retries 5 min), own MessagingStyle lines -> samples (never alerts), IDUPI sends -> samples, compose capture (typing -> send click -> cleared) -> samples; app 1649 ok. 1.85-estilo-propio (versionCode 86) via Entregas `dlv-b227d092bbd9`; server restarted. |
| T3-T5 | e5fbd4d | work-1: `InboxAlertPolicy` + `InboxAlertHost` fed once by the listener poll (level filter, superseded skipped, one row per conversation), wiggle + chip + numeric badge, compact list card (Responder / Abrir / Copiar, Ver en Alertas; F1 suggestion as a Pegar row), header icons "—" Minimizar and "▤" Abrir Alertas, Ajustes "Avisos en la burbuja" (`inbox_bubble_alert_level`) and group digest interval chips (15/30/60/120 -> `groupDigestMinutes`). App 1629 ok. 1.84-avisos-navi (versionCode 85) installed by adb; server restarted with T1. |
| T2 | 33d3959 | work-1: `isGroupConversation` captured and uploaded; one phone notification per conversation (`InboxNotificationStack`, stable id, 5 lines, count, stack summary) with "Responder" and, for groups, "Resumir ahora" (`InboxStackActionReceiver`); Alertas card uses digest/newest summary, groups show "Resumir ahora". App 1617 ok, `assembleRelease` ok. |
| T2 | (working tree) | Capture: `snapshotOf` reads `MessagingStyle.isGroupConversation` into `NotificationSnapshot`/`CapturedMessage`; `InboxMessageRequest.isGroup` (false omitted; mail false) and the retry queue persist it. Items parse `isGroup`, `stackCount` and the server's flat `digestSummary` / `digestSuggestedReply` / `digestImportance` (plus an optional nested digest and legacy defaults). Notifier: one notification id per conversation key (`InboxNotificationStack`), InboxStyle lines oldest→newest (max 5), count in the title, attached digest/summary as the body, `setOnlyAlertOnce`; "Responder" sends the stack suggestion through `ReplyActionRegistry` and closes the conversation `handled` (new `InboxStackActionReceiver`), "Resumir ahora" runs `requestInboxDigest` for groups. Alertas conversation card resolves summary/reply from the digest or the newest item, singular/plural count, and groups use the conversation card with "Resumir ahora" even with one item. Silent capture summary untouched. `:app:testDebugUnitTest` 1617 ok, `assembleRelease` ok. Server T1 runs in parallel and was not touched. |

## Next step

T1-T5 and T8-T10 are implemented; run T6 on the owner's phone: a burst closes
as a whole from Alertas, the bubble and the notification; opening the chat
from the notification/app closes it and offers the reply; owner lines never
become alerts and learn the voice; compose text and IDUPI replies post style
samples. T7 (route notifications instead of letting the source app show them)
is still research.
