# Polish round (owner 2026-11-28 15:00, after home control closed)

Locator: `odd/tasks/polish-round.md` · Engram mirror: `odd/polish-round/tasks`
Branch: `feat/alert-actions` (published together with the rest)

## Owner feedback

1. "Chats silenciados por IDUPI" (Alertas settings): "No hay chats
   silenciados", nothing ever arrives there and there is no way to assign a
   chat to it.
2. Pasting the bubble's suggestion into a chat still prepends "Mensaje"
   (the 1.82 `ComposeFieldText` hint fix does not cover the case).
3. Salud: Xiaomi Home compatibility for the owner's scale ("o bien tomar
   control de la pesa").
4. Agenda: an automatic mode: when an alert brings something schedulable,
   IDUPI registers it in the calendar, tells the owner, and the alert
   disappears.

Advisor rule applies (recommend options with tradeoffs, execute the pick).

## Tasks

- [x] T1 App: silenced chats usable: a way to silence/unsilence a chat from
      Alertas (card menu + the Interactuar sheet) and from the settings list
      (add from recent conversations), the list shows app + chat + since; the
      empty state explains how to add one; verify silenced chats really go
      digest-only. Tests.
- [x] T2 App: "Mensaje" on paste: log (no text) hint/showingHint/
      contentDescription/className/text length when pasting; treat the field
      as empty when its text equals hintText, contentDescription, paneTitle,
      or a known placeholder list (Mensaje, Message, Escribe un mensaje, Type
      a message, Aa, Enviar mensaje..., Mensaje..., Responder...), when
      isShowingHintText, or when the text is what the app shows with no
      typed input; replace instead of append in those cases. Tests.
- [x] T3 Research (`odd/research/xiaomi-scale.md`; next: owner's model decides the path): the owner's Xiaomi scale via Xiaomi Home (Mi Home) or
      Mi Fitness / Zepp Life: Health Connect sync paths, direct BLE reading
      (MiBeacon / bindkey, openScale, Home Assistant xiaomi_ble), what IDUPI
      can do per option.
- [x] T4 Agenda auto mode (server + app): setting `autoAccept` (off by
      default); when on, calendar proposals created from alerts are accepted
      through the existing accept path, the owner gets "Agendé: <título>
      <fecha>" and the source alert is marked handled; a short undo window.
      Tests.
- [x] T6 App: S200 scale (owner said "perfecto" 15:50): consented live
      capture of FE95 MiBeacon frames while the owner steps on the scale
      (product id 0x45C9/0x4C04/0x4DCB, frame control, counter, raw hex; no
      key, MAC redacted), then decide passive bindkey decode (object 0x4E16,
      weight uint32 LE / 100 kg) vs authenticated GATT; write WeightRecord
      with clientRecordId after the owner confirms against the display.
- [x] T7 App: error banners are scoped to the screen that raised them
      (device matrix screenshots: Proyectos/Terminales 401 banner shown on
      Hogar and Ajustes); clear or hide on navigation.
- [ ] T5 Live: each item verified on the owner's phone.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | 7160653 | work-1: "Silenciar en IDUPI" in the Alertas card menu and Interactuar sheet, settings "Agregar chat" picker (ChatTitleStore + InboxSession), rows with app/chat/since + Quitar, `since` migration, silenced captures digest-only and excluded from the bubble. |
| T2 | 6a35c4f | work-1: `ComposeFieldText` empty when hint shown or text equals hint/contentDescription/paneTitle/tooltip/known placeholders (ellipsis-insensitive) -> set text, else append with one space; `IdupiBubble` paste log (booleans/lengths/class/package only). |
| T4 | 1602daf | work-2: `GET/PUT /api/v1/phone/calendar/settings {autoAccept}`, safe proposals auto-accepted with `autoAcceptedAt`, source inbox item handled, app writes the event, notice "Agendé: <título> · <fecha hora>" + Deshacer (5 min, deletes the event, rejects the proposal); Agenda switch "Agendar automáticamente". Server 32 ok, app 1964 ok. |
| Install | - | 2.00-pulido (versionCode 101) by adb 15:35; server restarted. Owner's scale = Xiaomi Smart Scale S200 MJTZC02YM (Xiaomi Home): follow-up research running. |
| T6+T7 | dc4acd7, 971a04c | work-1: Salud card "Pesa Xiaomi S200": 60 s FE95 scan, MiBeacon parser, 200-frame diagnostic with Copiar (MAC redacted), optional bindkey (Keystore AES-GCM), AES-CCM decrypt + object 0x4E16 (tested with the xiaomi-ble S200 vector, 62.25 kg), WeightRecord write after owner confirmation; error snackbars scoped to their screen. Unit tests + 2-AVD matrix PASSED. 2.01-pesa (versionCode 102) via Entregas (adb off). Live capture pending. |
