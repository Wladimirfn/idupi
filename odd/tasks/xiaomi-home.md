# Xiaomi home (account link, devices, scales)

Locator: `odd/tasks/xiaomi-home.md` · Engram mirror: `odd/xiaomi-home/tasks`
Branch: `feat/xiaomi-home` (stacked on `feat/phase2-polish-security`, PR #38)
Research: `odd/research/xiaomi-account.md`

## Objective

Owner 2026-11-28 (after the S200 decoded with the extractor key): "que se
integre al 100% en IDUPI ... a través de eso podemos controlar todos los
dispositivos Xiaomi ... que al usuario se le haga fácil llegar y vincular sus
dispositivos Xiaomi, y en Salud la pesa u otros". Any user links a Xiaomi
account once from the phone, IDUPI imports their devices, Hogar controls the
Wi-Fi ones generically, Salud reads any supported Xiaomi scale, without the PC.

## Constraints

- Advisor, not gatekeeper: unofficial Xiaomi API is fine; show risk/revert.
- Generic first version (any user, any MiOT model), not owner-only.
- Never store the password, its hash, ssecurity, serviceToken or raw cloud
  responses (except T7 opt-in). Tokens and beaconkeys in Keystore-backed
  storage (`ScaleBindkeyStore` / `AdbKeyStore` pattern), noBackupFilesDir.
  Never log keys, tokens or full MACs.
- MIT notice for the extractor port; Apache-2.0 notices where used; GPL
  sources (python-miio, OpenMiHome, openScale, ESPHome) reference only.
- UI copy neutral Spanish (tú); code and docs English.

## Tasks

- [x] T1 App: `data/xiaomi/cloud/`: signed RC4 client (vectors from the
      research), QR login (primary), password login with captcha + email
      ticket (secondary), region scan, homes + shared homes + devices,
      beaconkeys for `blt.` dids; session discarded after import. Ajustes ->
      "Cuenta Xiaomi": connect, device list with checkboxes, import; also
      "Pegar resultado del extractor" (parses the extractor's text output)
      and manual key. Imported Wi-Fi devices -> encrypted Xiaomi device store
      (did, name, model, ip, token, room); BLE keys -> per-MAC key store
      (migrate the single S200 key). Tests: signing/RC4/nonce vectors,
      mocked login/challenge/device responses, extractor-text parser, no
      secrets in logs.
- [ ] T2 App: `data/xiaomi/miio/`: miio codec (byte-exact vector), UDP
      client (hello, stamp, retries, timeouts), MiOT spec fetch + cache +
      URN mapper (power, mode, fan level, brightness, target temp, sensors,
      filter life, actions), local/cloud-only detection. Hogar shows Xiaomi
      devices in their rooms with auto-built controls and sensor values.
      Tests: codec vector, mapper on a real spec fixture (zhimi purifier).
- [ ] T3 App: Salud "Pesa Xiaomi" generic: scanner for 0x181D, 0x181B and
      FE95; parsers for Mi Scale, Body Composition, S200, S400/S400 Pro (split
      packet aggregator, 0x7FF sentinel); model auto-detect, key picked by
      MAC from the imported keys; confirm-then-save to Health Connect
      (weight, plus body fat/impedance only where measured). Tests per family.
- [ ] T4 App: BLE MiBeacon sensors (temp/humidity, battery, door, motion,
      leak, plant) for imported BLE devices, shown in Hogar.
- [ ] T5 Server + agent: `devices` command extensions for Xiaomi devices
      (power, mode, fan_level, brightness, get <sensor>, action), CLI, risk
      labels, phone-agent prompt rules (one command per request, mode values
      from the device's value-list). Targeted tests only.
- [ ] T6 Live: owner links the account from the phone, purifier controlled
      from Hogar and by voice, scale read from Salud; device matrix run.
- [ ] T7 (optional, owner decision later) Cloud control for cloud-only and
      gateway devices: opt-in stored session in Keystore, re-login on 403.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files (never the full suite).
- Before release: `scripts/device-matrix.ps1`.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | c66c5ce, f49eebe, 571c1c5, ce06b92 | Stores: AES-256-GCM Keystore blobs in `noBackupFilesDir`; device list `(did, name, model, mac, ip, token, home, room=null)`; per-MAC BLE keys; the single S200 bindkey migrates as the default key and the S200 card now reads it. Cloud: signed RC4 client with the research nonce vector, `rc4_hash__`/`signature` order, drop-1024 RC4 and response decryption; gethome, `get_device_cnt` shared homes, `home_device_list`, `blt_get_beaconkey`; all 8 regions with progress. Login: QR primary (in-app image plus browser link, server timeout) and password/captcha/87001/email-ticket secondary; session dropped after the scan, never persisted or logged. Ajustes > Cuenta Xiaomi: checkboxes (name, model, Wi-Fi/Bluetooth, key/token), extractor-text parser, manual key, Quitar; MIT notice at `app/src/main/assets/third_party_notices.txt`. 33 new unit tests (vectors, mocked login, parser, migration, no-secrets log capture). `:app:testDebugUnitTest` 2019 ok, 0 failures; `:app:assembleRelease` ok. |
