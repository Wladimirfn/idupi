# LAN devices (phase 2 backlog F6)

Locator: `odd/tasks/lan-devices.md` · Engram mirror: `odd/lan-devices/tasks`
Branch: `feat/alert-actions` (published together with F1-F5)

## Objective

IDUPI finds the devices on the phone's Wi-Fi (TVs, players, speakers) and
controls the ones with an open local API: "apaga la tele", "sube el volumen",
"abre YouTube en la TV". Owner rule (2026-11-28): the first iteration must be
generic and work for other users with other equipment, not only the owner's.

## Evidence (home LAN scan from the PC, 2026-11-28 10:40)

- LG webOS TV "LG webOS TV E533" at 192.168.1.11 (`LGwebOSTV.local`, mDNS
  `_hap._tcp` with `md=WEBOS`), SSAP ports 3000 and 3001 open.
- Owner also has an Android TV / Google TV (not on the network during the
  scan); a Huawei AP (SSDP), a PC with Spotify Connect, Samsung devices
  announcing `_FC9F5ED42C8A._tcp`.

## Design

- Runs on the phone (it is the device on the same Wi-Fi and the one the owner
  talks to). Package `data/lan/`.
- Discovery: Android `NsdManager` (mDNS) for `_androidtvremote2._tcp`,
  `_googlecast._tcp`, `_hap._tcp`, `_airplay._tcp`, `_spotify-connect._tcp`,
  `_amzn-wplay._tcp`, plus SSDP M-SEARCH (`ssdp:all`, MulticastLock) reading
  each LOCATION's UPnP description (friendlyName, manufacturer, modelName,
  device type). Results merge by IP into one `LanDevice` (id = stable hash of
  MAC/uuid/host, name, ip, manufacturer, model, kind tv|speaker|player|
  router|computer|other, capabilities, driver id, lastSeen).
- Drivers behind one interface `LanDriver { id; matches(device); pair(...);
  execute(action) }`. Actions (common vocabulary): power_off, power_on,
  volume_up, volume_down, volume_set <0-100>, mute <on|off>, key <home|back|
  up|down|left|right|ok|play|pause|menu>, launch <app name or id>, open_url
  <url>, input <name>, info. Unsupported actions fail with a clear text.
  Drivers in this feature:
  - LG webOS (SSAP websocket ws://ip:3000 / wss://ip:3001): pairing prompt on
    the TV, client-key stored; power_off, volume, mute, launch (YouTube,
    Netflix, browser...), open_url, toast, input, key via the pointer socket;
    power_on through Wake-on-LAN with the stored MAC.
  - Android TV / Google TV Remote v2 (TLS 6467 pairing with the 6-hex PIN
    shown on the TV, 6466 remote): keys, power, volume, launch by deep link.
  - Roku ECP (HTTP 8060), Samsung Tizen (ws 8001/wss 8002 remote control):
    implemented to the public protocol, marked untested-live until a user
    proves them.
  - Generic UPnP/DLNA: listed with info only (media casting is later).
- Pairing data per device in encrypted/no-backup storage.
- Phone command `devices`: `{ action: list|scan|pair|pin|do, id?, pin?,
  do?: { action, value? } }` (id may be a name: fuzzy match like contacts).
- UI: Ajustes "Dispositivos de tu Wi-Fi": scan, list with kind icon and
  status, "Vincular" (LG prompt / Android TV PIN entry), and a small remote
  (power, volume, mute, arrows/OK, home/back, app shortcuts).
- Server: `devices` command type (validation, CLI, risk: `device` category,
  auto-approved in owner turns; power_on/off included), prompt playbook.

## Tasks

- [x] T1 App: discovery (mDNS + SSDP + UPnP description), registry, driver
      interface, LG webOS driver, `devices` command, Ajustes screen + remote.
      Tests.
- [x] T2 Research + App: Android TV Remote v2 protocol spec (sources) and
      driver (pairing PIN flow, keys, power, volume, deep links). Tests.
- [x] T3 App: Roku ECP + Samsung Tizen drivers (untested-live). Tests.
- [x] T4 Server: `devices` command type, CLI, risk, docs, prompt. Tests.
- [ ] T5 Live: owner's LG pairs and obeys power/volume/launch; Google TV pairs
      with PIN and obeys keys/launch; "apaga la tele" from the bubble.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T4 | ca9e436 | work-2: `devices list|scan|pair|pin|do` validation with per-action value rules, risk `device` (list/scan free), CLI, docs, playbook (list -> scan -> one `do`; pair + spoken PIN -> `pin`). Touched tests 154 ok. |
| T2 research | odd/research/android-tv-remote-v2.md | consult-1: pairing 6467 (polo proto, PIN digest over minimal magnitudes + 2-byte nonce, first byte check), remote 6466 (configure/set_active/ping, key inject codes, app links), framing varint. |
| T1 | ac0cd08 | work-1: `data/lan/` registry + NsdManager (queued resolves) + SSDP/UPnP XML, KindInference, LanDriver/LanAction (Spanish aliases), LG webOS SSAP driver (wss 3001 trust-all only for private IPv4, ws 3000 fallback, PROMPT pairing, client-key in noBackupFilesDir, WoL), `devices` command, Ajustes card + remote. NEARBY_WIFI_DEVICES neverForLocation. App 1850 ok. 1.93-dispositivos (versionCode 94) via Entregas `dlv-30cc78434452`; server restarted. T2+T3 delegated. |
| T2 | 7c957f2 | work-1: Android TV Remote v2 (hand-written protobuf, varint framing, RSA-2048 identity, PIN digest + first-byte check, TV key pinning, remote session with PING|KEY|POWER|VOLUME|APP_LINK), PIN dialog in Ajustes. |
| T3 | 811c138 | work-1: Roku ECP + Samsung Tizen drivers, both marked "(sin probar)". App 1874 ok. |
| Live LG 1 + fix | 71c5002 | 11:07 owner: LG found (`[LG] webOS TV UM7500PSB` 192.168.1.11) but Vincular said retry; log `register refused type=response` x4: the TV's interim PROMPT response was treated as refusal. Fix: `LgProtocol.registerVerdict` (registered / waiting / refused), handshake keeps waiting up to 60 s for `registered`. Google TV seen as `GoogleTV0657` 192.168.1.10. 1.94-tv-remotes (versionCode 95) installed by adb, app 1876 ok. |
| Live 2 + fix | ed97a69 | 11:20 owner: LG paired and works (`lg-webos` paired=1). Google TV detected but no Vincular: listed `other` with no driver; Spotify Connect `other` too. Cause: resolved NsdServiceInfo types carry a leading dot (`._androidtvremote2._tcp`), so every `startsWith("_...")` rule missed mDNS. PC probe: TV announces `_androidtvremote2` (TXT bt/wp=6465), ports 6465-6467 open. Fix: `LanRegistry.normalizeService` in discovery, merge, KindInference and the Android TV matcher; mDNS window 3 -> 5 s. Rescan: GoogleTV0657 `tv android-tv`, Spotify `speaker`. App 1878 ok. 1.95-google-tv (versionCode 96) installed by adb. |
