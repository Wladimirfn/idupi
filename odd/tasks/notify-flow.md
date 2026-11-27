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

- [ ] T1 Server: `isGroup` on items; stack-aware per-message analysis (open
      stack as context, cap 20, 15 s debounce per conversation); group
      conversations skip per-message runs; group digest timer (default 30 min,
      configurable) + on-demand digest returning importance; API exposes stack
      count and the latest digest on items. Tests.
- [ ] T2 App capture + notifier: read `isGroupConversation` (MessagingStyle)
      and send `isGroup`; one phone notification per conversation (updated in
      place) with "Responder" and, for groups, "Resumir ahora"; Alertas
      conversation card uses the stack summary/reply and shows "Resumir ahora"
      for groups. Tests.
- [ ] T3 Bubble Navi: `InboxAlertHost` (mirrors `SuggestionBubbleHost`) fed by
      newly-ready items at the owner's level; wiggle + chip + count badge;
      compact list card with Responder / Abrir / Copiar; F1 suggestion merged
      as a row type. Tests for the policy/state.
- [ ] T4 Bubble header: icon buttons (minimize glyph, expand -> Alertas via
      `openAlerts()`); content descriptions for accessibility.
- [ ] T5 Setting "Avisos en la burbuja" (Ajustes > Alertas) + group digest
      interval.
- [ ] T6 Live test on the owner's phone.
- [ ] T7 Research then implement: keep the source app's notification from
      showing (per-app channel muting through the shell bridge, DND policy or
      snooze), so IDUPI is the one that notifies.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` touched files + full suite (known flakes:
  sessions-runtime OpenCode SIGTERM, pty-manager real cmd.exe, screen-stream
  timing).

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|

## Next step

T1 (server worker) and T2 (app worker) in parallel, then T3-T5.
