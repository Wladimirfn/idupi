# Xiaomi account, devices and scales (consult-1 + consult-2, 2026-11-28; advisor rule)

For `odd/tasks/xiaomi-home.md`. V = verified in source/primary doc; A = unverified.

## Live facts (owner, 2026-11-28)

- S200 `xiaomi.scales.ms113`, PID 0x4DCB: 145 FE95 frames in 60 s, 25
  encrypted object frames while standing on it; the extractor's BLE KEY
  decoded the weight in the 2.01 card (owner: "se logró").
- Xiaomi Cloud Tokens Extractor v1.5.1 (MIT, sha256 43079f88...e7547b) on
  the PC found the owner's devices on server `us`: Smart Air Purifier 4
  (`zhimi.airp.mb5`, LAN IP + 32-hex token) and the scale (beaconkey + MAC +
  12-byte GATT token). Keys are never logged or stored outside Keystore.

## 1. Cloud login and keys (port of the extractor, MIT: keep its notice)

- Password flow (V): `GET account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_json=true`
  -> `_sign`; `POST /pass/serviceLoginAuth2` (query params `user`, `_sign`,
  `sid=xiaomiio`, callback, `hash=UPPER(MD5(password))`), strip
  `&&&START&&&`; keep `ssecurity`, `userId`, `location`; `GET location` ->
  `serviceToken` cookie.
- Challenges (V): `captchaUrl` -> show image, resubmit `captCode` (87001 =
  wrong captcha); `notificationUrl` -> email ticket flow
  (`/identity/list`, `/identity/auth/sendEmailTicket`,
  `/identity/auth/verifyEmail`, then STS redirects; `ssecurity` from the
  `extension-pragma` header). Unsupported challenge -> clear message + other
  setup routes, never automatic retries. Xiaomi limits verification codes to
  3-5 per day per region (V, README).
- QR flow (V in extractor, A for reliability): `/longPolling/loginUrl` ->
  `qr`, `loginUrl`, `lp`, `timeout`; poll `lp`; follow `location`. No password
  through IDUPI: preferred first choice.
- Regions (V): cn -> `https://api.io.mi.com/app`; de, us, ru, tw, sg, in, i2
  -> `https://<r>.api.io.mi.com/app`.
- Encrypted call (V):
  `nonce = b64(rand8 || u32be(unix_ms/60000))`;
  `signed_nonce = b64(SHA256(b64d(ssecurity) || b64d(nonce)))`;
  `rc4_hash__ = b64(SHA1("POST&<path>&<k=v plain, ordered>&<signed_nonce>"))`;
  RC4(key=b64d(signed_nonce), drop 1024) each param incl. rc4_hash__, b64;
  `signature = b64(SHA1("POST&<path>&<k=v encrypted>&<signed_nonce>"))`;
  add `ssecurity`, `_nonce`; headers `MIOT-ENCRYPT-ALGORITHM: ENCRYPT-RC4`,
  `x-xiaomi-protocal-flag-cli: PROTOCAL-HTTP2`; cookies userId, serviceToken,
  locale, timezone; response RC4-decrypted with the same key. Parameter order
  matters. Vector (V, computed): ssecurity `MDEyMzQ1Njc4OWFiY2RlZg==`, nonce
  `qrvM3e7/ABEiMw==` -> signed_nonce `iiqTfOb4R/ivcMiLTQKC4WpEE/llDMfRKFvuf9SXYlc=`.
- Endpoints (V): `/v2/homeroom/gethome` (`result.homelist`),
  `/v2/user/get_device_cnt` (`result.share.share_family`),
  `/v2/home/home_device_list` (`result.device_info`: did, name, model, mac,
  localip, token), `/v2/device/blt_get_beaconkey` `data={"did":..,"pdid":1}`
  -> `result.beaconkey` (only for `blt.` dids).
- Never persist password, hash, ssecurity, serviceToken, QR URL or raw
  responses (unless the owner opts into cloud control, T7). Official OAuth
  (XiaoMi/ha_xiaomi_home) may not expose beaconkeys (A): investigate later.

## 2. Local Wi-Fi control: miio UDP 54321 (V: OpenMiHome, python-miio GPL -> clean-room)

- Header 32 bytes BE: magic 0x2131, length, unknown (0, 0xFFFFFFFF in
  hello), did, stamp, 16-byte checksum; then AES-128-CBC JSON.
- Hello = `2131 0020` + 28 x `ff`; reply gives did + stamp (token only on
  unprovisioned devices).
- `key = MD5(token)`, `iv = MD5(key || token)`, PKCS#7; checksum =
  `MD5(header[0..16] || token || ciphertext)`.
- JSON-RPC: `miIO.info`; MiOT `get_properties [{did,siid,piid}]`,
  `set_properties [{did,siid,piid,value}]`, `action {did,siid,aiid,in}`;
  per-item `code` 0 = ok; `-32601` = non-MiOT firmware.
- Vector (V, computed): token `00112233445566778899aabbccddeeff`, did
  0x12345678, stamp 0x6553f100, JSON `{"id":1,"method":"miIO.info","params":[]}`
  + 0x00 -> key `6e8311168ee16d6aa1aa48c64145003c`, iv
  `6f434fa9acd75da73e5fb999f641cda2`. CORRECTION (work-1 T2, parent
  re-checked with Node): the packet below was computed with PKCS#7 applied
  twice (96 bytes); a real single-pass packet is 80 bytes, pinned in
  `MiioCodecTest`. Do not use this hex as a wire vector:
  `2131006000000000123456786553f100df680d8158c34b035a6aadbb6491e2d3a5516ec6151955dc2bb2d43e7c84c18352a39a7f22fd2903d282a5783c6d56acd8b5de0116c0ebf35983dd023f849c9798a6f05032338a3d1dd81a460d937cca`.
- Local vs cloud-only: no hello reply in ~2 s, all-zero token, or BLE/gateway
  subdevice -> cloud route. Yeelight bulbs may speak Yeelight LAN (TCP 55443).

## 3. Generic controls from the MiOT spec (V)

- `https://miot-spec.org/miot-spec-v2/instances?status=released` (model ->
  URN), `/instance?type=<urn>` (services/properties/actions with iid, format,
  access, value-list, value-range, unit).
- Map by URN slug, not text: `property:on` power, `mode` (value-list labels),
  `fan-level`, `brightness`, `target-temperature`, `temperature`,
  `relative-humidity`, `pm2.5-density`, `filter-life-level`,
  `action:reset-filter-life`; vendor URNs = optional extras. Cache spec JSON
  per URN (weeks), refetch on unknown siid/piid, bundled snapshot fallback.
- Prior art: al-one/hass-xiaomi-miot Apache-2.0 (reusable with attribution);
  squachen/micloud MIT (cloud signing); python-miio and OpenMiHome GPL-3.0
  (reference only).

## 4. Cloud control fallback (opt-in, A for token lifetime)

`/app/v2/miotspec/prop/get|prop/set|action`, same siid/piid payloads, same
signed RC4 call. Needs stored serviceToken/ssecurity (Keystore), region
scoped, 403 -> re-login. Only for cloud-only or gateway devices.

## 5. Scales ("any Xiaomi scale" is a goal, verify per model)

| Family | Advert | Format |
|---|---|---|
| Mi Smart Scale (XMTZC04HM) | 0x181D plaintext, 10 B | weight u16 LE bytes 1-2; byte 0: lb bit0, jin bit4, stabilized bit5, removed bit7; kg = raw/200 |
| Body Composition (XMTZC02HM/05HM) | 0x181B plaintext, 13 B | impedance u16 LE 9-10, weight u16 LE 11-12; byte1: impedance bit1, stabilized bit5, jin bit6, removed bit7; byte0 bit0 lb; kg = raw/200 |
| S200 MJTZC02YM (45C9, 4C04, 4DCB) | FE95 encrypted | object 0x4E16: profile u8, weight u32 LE /100 kg, timestamp u32 |
| S400 MJTZC01YM (30D9, 3BD5, 48CF, 4FC2), S400 Pro (4B05, 78BD) | FE95 encrypted | object 0x6E16: profile u8, timestamp u32, packed u32: bits 0-10 weight 0.1 kg (0x7FF = none), 11-17 HR+50, 18-31 impedance 0.1 ohm; split packets -> aggregate with timeout |
| S800 ms116 (51E2) | FE95 encrypted | 0x4E16 but different interpretation: do not dispatch on object id alone (A) |

Jin conversion differs between implementations: test before shipping.
Dispatch by service UUID + PID + object id. Match cloud keys to a scale by
MAC when the frame carries it; PID alone is not identity.

## 6. Other BLE MiBeacon objects (same beaconkey; xiaomi-ble Apache-2.0)

0x1004 temp i16/10, 0x1006 humidity u16/10, 0x100D temp+hum, 0x100A battery,
0x1007/0x4805 illuminance, 0x1008/0x1009 plant moisture/conductivity,
0x000F/0x1017/0x4818 motion, 0x1019/0x4804 door, 0x4806 water leak,
0x483C presence. LYWSD03MMC = encrypted v5.

## Ranked UX (recommended first)

1. In-app "Conectar cuenta Xiaomi": QR first, password + captcha/email as
   alternative; one fetch of devices + tokens + beaconkeys; session dropped.
2. Paste the extractor output (whole text) or a single key: no account
   access through IDUPI.
3. PC extractor (current route), always available.
4. Official OAuth if it ever exposes beaconkeys (investigate).
