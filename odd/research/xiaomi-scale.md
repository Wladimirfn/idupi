# Xiaomi scale options (consult-1, 2026-11-28; advisor rule)

For `odd/tasks/polish-round.md` T3. V = verified source; A = unverified.

## Which app, which sync
- S400 (Xiaomi Body Composition Scale S400): pairs with Xiaomi Home only;
  measurements do not sync to Mi Fitness (V, Xiaomi FAQ KA-107891); no
  documented Xiaomi Home -> Health Connect path (A).
- Mi Body Composition Scale 2 / Mi Smart Scale 2: Zepp Life (V); Zepp Life ->
  Google Fit -> Health Connect bridge plausible for weight (A; Fit APIs are
  being deprecated).

## Direct BLE
- Scale 2 family, plaintext adverts (ESPHome xiaomi_miscale decoder):
  0x181D 10 bytes (weight bytes 1..2 LE /200 kg); 0x181B 13 bytes (flags
  byte 1: stabilized bit 5, load removed bit 7, impedance bit 1; impedance
  9..10, weight 11..12 LE /200 kg). Respect the unit flag.
- S400: MiBeacon 0xFE95, product id e.g. 0x3BD5 (xiaomi-ble devices table),
  AES-CCM with a 16-byte bindkey (Xiaomi Cloud Tokens Extractor or Home
  Assistant xiaomi_ble account flow); payload: profile slot, weight (0.1 kg),
  heart rate, impedance (0.1 ohm), sometimes split packets
  (lswiderski/MiScaleBodyComposition S400Scale.cs). Store the key encrypted.
- Body fat = estimate from weight + impedance + profile (openScale formulas
  are GPL-3.0: reimplement from the published formula, do not copy code).

## Ranked menu
1. Existing Health Connect sync (lowest effort; unproven for S400).
2. Direct plaintext BLE for the Scale 2 family (medium, low risk).
3. Direct S400 MiBeacon with bindkey (medium/high; key extraction needs the
   owner's Xiaomi account).
4. Home Assistant intermediary (not phone-only).
5. Experimental S400 GATT (high, firmware-dependent).
6. Manual entry.
Health Connect writes: WeightRecord (+ BodyFatRecord when computed) with
clientRecordId for idempotence; show source and "estimado".

## Identify the model
Label under the scale / Xiaomi Home device details; or an explicit scan
while the owner steps on it: 0x181D weight-only, 0x181B composition (old),
0xFE95 + product id S400.

## Owner's scale: Xiaomi Smart Scale S200 (MJTZC02YM), follow-up 2026-11-28

- Weight-only (no impedance/body fat), Xiaomi Home only, no documented
  Health Connect path (V/A).
- xiaomi-ble device table: product ids 0x45C9, 0x4C04, 0x4DCB; MiBeacon
  0xFE95; encrypted object 0x4E16 = profile byte + uint32 LE weight / 100 kg
  + timestamp; needs the 16-byte bindkey (Xiaomi Cloud Tokens Extractor).
  ESPHome xiaomi_body_scale and openScale (XiaomiS800Lib, GPL) handle S200.
- Conflict: a `xiaomi.scales.ms113` / 0x4DCB report saw only idle FE95
  adverts; an authenticated GATT route exists (Scuner/xiaomiS200_reversing_connection,
  12-byte login token, not the bindkey). Passive decoding may not work on
  every revision.
- Ranked: 1) passive BLE + bindkey (medium); 2) authenticated GATT
  (experimental, high); 3) Home Assistant; 4) manual entry.
- First step: consented live capture of FE95 frames while the owner steps on
  the scale (product id, frame control, counter, raw hex; never log the key
  or the full MAC), confirm against the display before writing WeightRecord.
