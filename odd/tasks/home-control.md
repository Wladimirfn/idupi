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

## Owner rule (2026-11-28 11:50, binding)

"No quiero limitaciones, quiero recomendaciones y que me sigas y que me
adviertas de cuál es mejor, por qué sí, por qué no... el usuario sabe sus
límites, el agente te limpia la vista." Unofficial / community paths
(clean-your-tv-lg-webos, lglow, tv-detox, google-tv-debloat projects, LG
Luna tricks) are OPTIONS ranked with risk, reversibility and the revert step;
the agent recommends, the owner picks, the agent executes or guides. Never
"no se puede porque no es oficial". T7 is rewritten accordingly after the
community-tools research.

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

- [x] T1 Research (`odd/research/home-control.md`): C per platform (what is possible locally, commands,
      risks, what each needs from the owner once), the four shared repos
      (what they do, reusable ideas/licenses), and the room/nickname model of
      Google Home / Alexa / SmartThings / Mi Home.
- [x] T2 App: "Hogar" section + remote redesign + rooms/nicknames (store,
      UI, matcher, `devices` command fields). Tests.
- [x] T3 Server: `devices` room/nickname fields + `devices set` (room,
      nickname), prompt rules for room-qualified requests. Tests.
- [x] T4 Plan C + D from T1 (tasks T6-T8 below).
- [x] T6 App: Android/Google TV care over network adb with the existing
      libadb client: pair with the TV's Wireless debugging code (or 5555 +
      RSA prompt), then `devices care <id> <optimize|updates|ads>`:
      optimize = trim-caches + storage report (force-stop only on request);
      updates = build/security patch + open the update screen; ads = list the
      vetted candidates present and disable only the ones the owner approves,
      originals recorded and restorable; never launcherx/gms/setupwraith.
- [x] T7 App: LG/Samsung/Roku care as a ranked options menu (official and
      community methods: ads, ACR, telemetry, optimize, updates) with risk,
      reversibility and revert; the agent runs the owner's pick over SSAP /
      ECP / Tizen, or guides step by step when only the TV remote can do it.
      Research done: `odd/research/tv-cleanup-options.md`. LG: SSAP
      get/setSystemSettings (homePromotion, screenSaverAd, adCookie,
      option.livePlus...) with snapshot + revert, Luna-through-alert option,
      update info; guided steps for the rest.
- [ ] T8 App: network inventory through the shell bridge (`ip neigh`,
      `/proc/net/arp`, bounded ping sweep), IEEE OUI vendor downloaded and
      cached, private-MAC label, rooms/nicknames for every device, "equipo
      nuevo visto" notice (opt-in).
- [x] T9 Server: `devices care` + inventory commands, prompt playbook.
- [x] T5 Live: room-qualified volume from the bubble (owner 14:50 on 1.99: Google TV "quedó súper bien"; closed for this version). T8 network inventory deferred.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | odd/research/home-control.md | consult-1: per-platform care (Google TV via network adb is the only platform with real local ads/optimize/update control; LG/Samsung/Roku privacy and updates only via on-TV settings), repos (wifi-guardian MIT, Devices_in_Wifi MIT, dispositivos_conectados unlicensed), OUI data licensing unresolved -> runtime IEEE download, room model. |
| T3 | 4cb6ebc | work-2: `devices set {id, room?, nickname?}` (free), list lines with room + nickname, CLI, prompt (room/nickname/kind resolution, volume_set N, ask once when ambiguous). Touched tests 154 ok. |
| T2 | 867c5f6 | work-1: Hogar drawer destination after Dashboard (Ajustes keeps a one-line link), rooms grouping (defaults + custom, "Sin habitación" last), device sheet (nickname, room picker, Vincular/PIN, remote); remote redesign (fixed 24 dp status line, circular D-pad with icons + round OK, volume rocker, mute, power, home/back, app chips only with launch, disabled not hidden, haptics, one command in flight, volume repeat, list and sheet state split); LanHome store + matcher (cuarto/dormitorio/LG/living, ambiguity, room default); `devices set`; 8-column list lines. App 1901 ok. 1.96-hogar (versionCode 97) installed by adb; server restarted (4cb6ebc live). |
| Live T2 | 04dfed1 | 11:53 owner: Ajustes vanished from the drawer after Hogar was added (11 items, no scroll). Fix: scrollable destination list, compact header; 1.97-menu (versionCode 98) by adb. Owner 11:58: "ya apareció, perfecto, corriendo bien". |
| Research 2 | odd/research/tv-cleanup-options.md | consult-1: clean-your-tv-lg-webos, lglow, tv-detox, cleanyourtv, free-my-tv, tellyscope (GPL), tcl optimizer; ranked LG and Google TV menus with exact SSAP/Luna/adb calls, risk and revert. |
| T6+T7 | b3b39b5 | work-1: `data/lan/care/` CareCatalog (LG 8, Google TV 5, Samsung 2, Roku 3) with why/why-not/revert/steps; LG SSAP + Luna-alert apply with originals in noBackupFilesDir `lan/care.json` and read-back verified/unverified; revert by recorded values; Android TV `TvAdbClient` (separate libadb manager per target, same AdbKeyStore), adb-pair/connect/shell (8 KB cap), info/updates/optimize, telemetry disable only feedback + remotecontrol.logging; Hogar "Cuidar" section + "Activar adb" flow. App 1927 ok. |
| T9 | 14cd5c7 | work-2: care/explain/apply/revert/adb-pair/adb-connect/adb-shell validation, risk, CLI, advisor playbook. Touched tests 154 ok. |
| Live smoke | - | 1.98-cuidar-tv (versionCode 99) by adb; server restarted. `devices care LG options` lists the 8 LG options; `care info/updates` only return the platform name + guided update path (getCurrentSWInformation likely denied: needs READ_UPDATE_INFO; follow-up). Nothing applied yet: owner picks. |
| Live volume + fix | e837e0c, 73d2f2d | 14:24 owner: "baja a 15" on the Google TV failed: `volume_set` unsupported by the Android TV driver, level unknown, agent pressed one step per request and suggested adb. Fix (work-1): decode RemoteMessage field 50 (level/max/muted) per session, `volume_get` on all drivers (LG `ssap://audio/getVolume`, Roku `/query/volume`), Android TV `volume_set` steps with read-back (`VolumeSetPlan`, 60-press cap), `volume_up/down` with steps; Hogar remote shows the level. Server (work-2): `volume_get` free, steps 1..50, playbook: number = one `volume_set`, relative = `volume_get` + `volume_set`, never step-by-step or adb. App 1935 ok, server touched 154 ok. 1.99-volumen (versionCode 100) by adb; live read: Google TV `Volumen: 18/100`, LG `Volumen: 16/100`. |
