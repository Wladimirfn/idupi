# Home control research (consult-1, 2026-11-28)

For `odd/tasks/home-control.md`. V = verified in cited docs/code; A =
recommendation or unverified. Nothing was run on the owner's TVs.

## Device care per platform

### Android TV / Google TV (owner: GoogleTV0657)
- Network adb (V): Developer options on the TV -> Wireless debugging (newer
  builds: pairing code + pairing port, then a separate connect port) or
  Network debugging on 5555 (older/vendor). Classic adb needs the RSA prompt
  accepted once; TLS wireless pairing is a different flow. Port may change and
  debugging may turn off after reboot. https://developer.android.com/tools/adb#wireless-adb-android-11
- IDUPI's libadb client already pairs over TLS (phone-shell T3, loopback), so
  the same client can pair with the TV (A: verify against a TV).
- Ads (V): "Apps only mode" (Settings > Accounts > profile) reduces
  personalized recommendations, does not remove sponsored content, disables
  Search/Assistant. No supported adb toggle. https://support.google.com/googletv/answer/10070784
- Package candidates (V-reported, cleanyourtv Chromecast list): 
  com.google.android.feedback, com.google.android.tv.remotecontrol.logging,
  com.google.android.apps.tv.netoscope, com.android.tv.feedbackconsent.
  Never disable launcherx, gms, tungsten.setupwraith. Opt-in, record the
  original state, `pm disable-user --user 0` / `pm enable --user 0`.
- Optimize (V): `pm trim-caches 999G`, `am force-stop` (ask), `df -h /data`;
  animation scales only with recorded originals (Fire OS 8 broke at 0.5).
- Updates (V): getprop ro.build.version.incremental / security_patch,
  `dumpsys update_engine`; `am start -a android.settings.SYSTEM_UPDATE_SETTINGS`
  opens the UI (may be missing).
- Power: Remote v2 key 26 (toggle); adb `input keyevent KEYCODE_WAKEUP/SLEEP`.

### LG webOS (owner: UM7500PSB)
- SSAP `ssap://settings/getSystemSettings` reads are permission/firmware
  dependent; changing privacy consent (Live Plus / Viewing Information /
  ads) is not available to paired clients (needs WRITE_SETTINGS); community
  Luna-through-notification tricks are undocumented privilege workarounds:
  not used. Guide the owner to Privacy settings instead.
- No verified paired-SSAP cache clear or update check; read device info,
  guide to Software Update.
- Power: `ssap://system/turnOff`; wake = WoL with "TV On With Mobile /
  Turn on via Wi-Fi" enabled on the TV (no acknowledgement).

### Samsung Tizen / Roku / Fire TV
- Samsung: privacy and update only via on-TV settings; KEY_POWER toggle;
  WoL needs "Power On With Mobile".
- Roku: `GET :8060/query/device-info` (version, supports-wake-on-wlan);
  privacy/updates on-TV; "Control by mobile apps" must allow ECP.
- Fire TV: ADB Debugging + RSA prompt; adb cache/package commands; no
  universal update intent; avoid animation changes.

## Network inventory (shared repos)
- EnriqueForte/wifi-guardian: Python, MIT, Scapy ARP + neighbor table + OUI
  + baseline new/absent + ARP-spoof heuristic. Ideas: baselines, private-MAC
  labels.
- Art-Phy/Devices_in_Wifi: Python, MIT, Scapy ARP + reverse DNS + tiny vendor
  map. Idea: bounded reverse DNS.
- sukigsx/dispositivos_conectados: Bash, no license, pings a fixed IP list:
  concept only, do not copy.
- topic wifi-analyzer: directory, mostly signal analyzers.
- IDUPI approach (A): interface + prefix from the phone, bounded ping sweep,
  merge `ip neigh` + `/proc/net/arp` (test under uid shell) with mDNS/SSDP and
  paired devices; locally administered MACs = "privada"; alerts say "equipo
  nuevo visto", never "intruso" for sure.
- OUI data: IEEE registry is authoritative; no verified permissively licensed
  bundled database -> download the IEEE public CSV on the phone at runtime
  and cache it (A: confirm IEEE terms), longest-prefix match.

## Rooms and names
- Google Home rooms + roomHint; Alexa groups + friendlyName; SmartThings
  location > room + label; Mi Home homes/rooms.
- IDUPI model: Room(id, name, aliases), Device(id, roomId, kind, displayName,
  aliases, capabilities), RoomDefault(roomId, kind, deviceId). Resolve
  explicit room first, then name/alias + capability, then room default; the
  phone is mobile so never assume the speaker's room; ask when ambiguous.
