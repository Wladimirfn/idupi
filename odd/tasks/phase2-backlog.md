# Phase 2 backlog (owner, 2026-11-27 15:00)

Locator: `odd/tasks/phase2-backlog.md` · Engram mirror: `odd/phase2-backlog/tasks`
Base: main 3a94d6c (release v1.76). Each feature below gets its own
`odd/tasks/<feature>.md` and branch when it starts.

## Owner request (summary, verbatim points in Spanish kept short)

- The agent must tell PC work from phone work and do what is asked.
- Alerts: go straight to the message or app in one tap (reels, images).
- Entregas for every file IDUPI brings (txt, pdf, video...), with a "llegó
  algo nuevo" notice, working away from the home Wi-Fi, plus cloud (Drive /
  OneDrive) to centralize.
- The phone optimizer must get better: act on what the screen says (e.g. "puedes
  liberar 2 GB de RAM"), use the shell like a daemon, keep background processes
  that spy, send telemetry or waste resources (e.g. "efecto de video") in check,
  and work on other phones (Motorola, Honor, Xiaomi), not only the S24.
- Detect devices on the phone's Wi-Fi (TV, any equipment) and use them.
- Notifications: IDUPI should route them instead of letting them show and then
  clearing them; stack messages from the same person (chat and email) and
  re-think with the added context; summarize groups every so often or on
  "resumir ahora"; reply to each message or to all with one.
- Bubble: a "Navi"-style pop with the processed notification (messages + alerts
  by the chosen level: high, or medium + high), ready to answer; tap it to
  reply; the minimized side lists notifications; minimize as an icon, plus an
  expand icon that opens IDUPI Alertas.

## Evidence (2026-11-27)

- Alert instruction on `inb-81b7f4fd44bb` (Messenger, Gustavo, Blackview
  BL8800): "envíale el mensaje que sí se puede bajar el precio..." went to the
  read-only PC investigation agent (`idupi-server/lib/inbox-agent.mjs`), which
  answered "no puedo enviar mensajes". The phone could have replied (owner
  instruction = consent for messaging; notification reply actions exist,
  `ReplyActionRegistry.kt`).
- Bubble turn 17:45 "puedes optimizar la ram": trim-caches + background limits,
  RAM 4.36 -> 4.34 GB free; Device Care's own RAM action was not used. Turn
  17:45:48 "aprobado" was asked again instead of executing the proposal.

## Features (proposed order)

- [x] F1 Alert actions (closed 2026-11-27, `odd/tasks/alert-actions.md`): route an alert instruction to the phone when it asks for
      a phone action (reply, open, call) and to the PC agent when it asks for
      investigation; send the reply through the notification's reply action or
      the phone agent; "Abrir" opens the original message/app in one tap (the
      captured notification's content intent, app launch as fallback).
- [ ] F2 Notification routing + stacking: stack consecutive messages from the
      same sender/thread (chat and email) and re-summarize with the full stack;
      reply to one or all; group chats summarized on a timer or "resumir
      ahora"; IDUPI becomes the one that notifies (per-app channel muting through
      the shell bridge where allowed) instead of show-then-clear.
- [ ] F3 Bubble notifications ("Navi"): pop with the processed item by the
      owner's level (high | medium+high | + messages), tap to reply, a
      notifications list on the minimized side, icon buttons (minimize,
      expand -> Alertas).
- [ ] F4 Entregas for everything: any file the PC brings lands in Entregas with
      a notice; off-LAN through Tailscale (already the app's host); optional
      cloud bridge (Drive / OneDrive) to centralize.
- [ ] F5 Phone guardian: RAM actions that work (background kill / Device Care
      equivalent through the shell), a watch list of telemetry/spy/resource-hog
      packages kept restricted on a schedule (daemon-like), better confirmation
      handling ("aprobado" executes the proposal), OEM profiles for Samsung,
      Motorola, Honor and Xiaomi.
- [ ] F6 LAN devices: discover devices on the phone's Wi-Fi (mDNS, SSDP/DLNA,
      Cast) and control the ones with open APIs (TV first).

## Delivery plan (owner, 2026-11-27 18:05)

- F1 stays on `feat/alert-actions`; F2 + F3 continue on top; publish all
  together afterwards (PR + release).
- Before publishing: migrate the repository to the owner's GitHub organization
  "idubox" (Enterprise subscription). A small migration (remote, CI, release
  links); done together with the owner, not unilaterally.

## Next step

Owner picks the starting feature; recommended F1 (small, fixes a real failure),
then F2 + F3 together (same notification pipeline), then F4, F5, F6.
