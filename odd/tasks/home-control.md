# Home control (LAN devices phase 2)

Locator: `odd/tasks/home-control.md` · Engram mirror: `odd/home-control/tasks`
Branch: `feat/alert-actions` (published together with F1-F6)

## Objective

"Control total de la casa con el teléfono", without the PC: every connected
device has a room and a nickname like Alexa / Google Home / SmartThings /
Xiaomi Home, so "sube el volumen a 30 en la tele del cuarto" just works; the
agent can also maintain devices ("quita la publicidad de la tele del cuarto",
"optimízala", "¿tiene actualizaciones?", wake it if it is on the Wi-Fi), and
IDUPI knows every device on the network, not only the ones that announce
themselves. Generic for other users' equipment (owner rule 2026-11-28).

## Owner feedback (2026-11-28 11:35, 1.95)

- LG and Google TV pair and work.
- "Dispositivos de tu Wi-Fi" must leave Ajustes > Asistente del teléfono and
  be its own section.
- The remote works badly: it flickers and jumps while used, buttons are badly
  laid out, a text button "Derecha" looks horrible.
- Shared repos to evaluate: EnriqueForte/wifi-guardian, Art-Phy/Devices_in_Wifi,
  sukigsx/dispositivos_conectados, GitHub topic wifi-analyzer.

## Scope

- A. Own top-level section "Hogar": rooms with their devices, device detail,
  a redesigned remote (stable layout, no flicker, icon D-pad in a circle with
  OK in the middle, volume rocker, mute, power, home/back, app shortcuts; no
  layout jump on state change; haptic tick; actions do not rebuild the list).
- B. Rooms and nicknames: a home model (rooms: Living, Cuarto, Cocina... plus
  owner-made rooms), each device gets room + nickname (+ default device per
  kind per room); the agent resolves "la tele del cuarto", "la LG", "el
  televisor del living"; `devices list` shows room/nickname; `devices do`
  accepts those names; the agent can also set them ("la LG está en el
  living").
- C. Device care (after research): ads/ACR off, optimization, update check,
  wake (WoL), per platform (Android/Google TV through network adb with the
  existing in-app adb client, LG webOS, Samsung Tizen, Roku, Fire TV).
- D. Network inventory (after research): every device on the Wi-Fi through
  the shell bridge (`ip neigh` / ARP + ping sweep), vendor from MAC OUI,
  new-device notice ("se conectó un equipo nuevo"), names/rooms for them too.

## Tasks

- [ ] T1 Research: C per platform (what is possible locally, commands,
      risks, what each needs from the owner once), the four shared repos
      (what they do, reusable ideas/licenses), and the room/nickname model of
      Google Home / Alexa / SmartThings / Mi Home.
- [ ] T2 App: "Hogar" section + remote redesign + rooms/nicknames (store,
      UI, matcher, `devices` command fields). Tests.
- [ ] T3 Server: `devices` room/nickname fields + `devices set` (room,
      nickname), prompt rules for room-qualified requests. Tests.
- [ ] T4 Plan C + D from T1 (new tasks added after the research).
- [ ] T5 Live: "sube el volumen a 30 en la tele del cuarto" from the bubble.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
