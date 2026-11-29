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
- [x] T2 App: `data/xiaomi/miio/`: miio codec (byte-exact vector), UDP
      client (hello, stamp, retries, timeouts), MiOT spec fetch + cache +
      URN mapper (power, mode, fan level, brightness, target temp, sensors,
      filter life, actions), local/cloud-only detection. Hogar shows Xiaomi
      devices in their rooms with auto-built controls and sensor values.
      Tests: codec vector, mapper on a real spec fixture (zhimi purifier).
- [x] T3 App: Salud "Pesa Xiaomi" generic: scanner for 0x181D, 0x181B and
      FE95; parsers for Mi Scale, Body Composition, S200, S400/S400 Pro (split
      packet aggregator, 0x7FF sentinel); model auto-detect, key picked by
      MAC from the imported keys; confirm-then-save to Health Connect
      (weight, plus body fat/impedance only where measured). Tests per family.
- [ ] T4 App: BLE MiBeacon sensors (temp/humidity, battery, door, motion,
      leak, plant) for imported BLE devices, shown in Hogar.
      Deferred in this pass: T3 shipped alone, so the sensor object decoders
      and the short Hogar scan are still pending.
- [x] T5 Server + agent: `devices` command extensions for Xiaomi devices
      (power, mode, fan_level, brightness, get <sensor>, action), CLI, risk
      labels, phone-agent prompt rules (one command per request, mode values
      from the device's value-list). Targeted tests only.
- [x] T8 App (owner 2026-11-28 21:20, live 2.03): "mejora las cosas más
      que decir Cuenta Xiaomi, que sea Cuentas y que dentro irán todas las
      cuentas que tenga para conectar"; the owner signs in to Xiaomi with
      Google, and 2.03 says Xiaomi asks for a verification IDUPI cannot
      complete; "que el sistema lo haga solito". (a) Ajustes -> "Cuentas" hub
      (Xiaomi now, room for Google/others later, each row with status,
      linked devices count, Quitar). (b) Xiaomi sign-in that works for
      Google-created accounts and any verification: primary = "Iniciar
      sesión" opens Xiaomi's own login page in an in-app WebView
      (`account.xiaomi.com/pass/serviceLogin?sid=xiaomiio`), the user
      completes whatever Xiaomi asks (Google, SMS/email code, captcha); on
      success read the `passToken` + `userId` cookies, call
      `serviceLogin?sid=xiaomiio&_json=true` with them to get `ssecurity` +
      `location`, follow `location` for `serviceToken`, run the device scan,
      then clear the WebView cookies. Google refuses sign-in inside WebViews
      (`disallowed_useragent`): when the Google button is used, hand that
      step to a Custom Tab / browser via the QR-session `loginUrl` and keep
      polling `lp` (the QR long-poll is server-side, so a browser login
      completes it), or offer the WebView with a browser user agent as a
      labeled alternative (advisor rule: risk = Google may block it).
      `notificationUrl` / identity challenges open in the same WebView
      instead of failing. (c) Non-secret step diagnostics (step name, HTTP
      status, Xiaomi `code`, challenge type) in logcat tag `IdupiXiaomi` so
      the next failure is visible. Tests: cookie extraction, passToken ->
      ssecurity flow with mocked responses, challenge routing, hub UI state.
- [ ] T9 Server + app, PC-assisted link (owner 2026-11-28 21:50, live 2.04:
      the in-app Xiaomi page loaded `account.xiaomi.com/fe/service/login`
      but rendered black; owner: "la idea era que el agente haga el trabajo
      acá en la PC ... cuando salga el link ese link llegue al teléfono para
      que se abra ahí ... y lo capture la terminal del PC y el agente las tome
      y las guarde"). The PC runs the extractor's QR flow natively (Node port,
      MIT notice; same flow that worked for the owner on the PC): start the
      QR session, send `loginUrl` to the phone, the owner opens it on the
      phone (browser / Xiaomi Home, Google works there), the server long-polls
      `lp`, scans regions, fetches devices + tokens + beaconkeys, keeps them
      only in memory (TTL 10 min), and the phone claims them once over the
      authenticated API and imports them into its encrypted stores; then the
      server wipes them. Started from Cuentas ("Vincular con ayuda del PC",
      recommended) or by the agent ("vincula mi cuenta Xiaomi").
      Contract:
      `POST /api/v1/xiaomi/link` -> `{linkId, loginUrl, expiresAt}` (one
      active link; a new one cancels the old);
      `GET /api/v1/xiaomi/link/active` -> the active link or 404;
      `GET /api/v1/xiaomi/link/:id` -> `{linkId, state:
      waiting|scanning|ready|failed|expired|claimed, regionsDone, regionsTotal,
      deviceCount, error?}`;
      `POST /api/v1/xiaomi/link/:id/claim` -> `{devices:[{did, name, model,
      mac, ip, token, beaconkey, home, region}]}` once, then wiped (second
      claim 410);
      `DELETE /api/v1/xiaomi/link/:id` cancels. All behind the bearer auth.
      Never write tokens/keys/ssecurity/serviceToken to disk or logs on the PC.
      Also fix the black in-app page if cheap (or hide that button and keep
      the browser + PC routes).
      REVISION (owner 2026-11-28 22:00): "yo no he escaneado QR ... tú
      levantaste la terminal, yo seguí esto: escribe tu usuario de Xiaomi y tu
      clave ... luego Select server ... estos son los mismos pasos que
      deberían suceder". Verified in `token_extractor.py` v1.5.1: `main()`
      asks `p/q`; the owner chose `p` (password), typed username + password,
      left the server empty (all regions). So the PRIMARY PC route is the
      password route, driven exactly like that run:
      - Engine A (primary): the server runs the official extractor (Windows:
        `token_extractor.exe` v1.5.1 downloaded once into the IDUPI data dir
        with sha256 `43079f88f7a7ad4937ae52b8bd234c93bfb256e4a777208f92df6c9048e7547b`
        verified; elsewhere `python token_extractor.py` if Python is present)
        in a private pseudo-terminal (not the Terminales PTY list, no
        scrollback kept), answers `p`, username, password, the 2FA email code
        or captcha when asked, and an empty server; parses its output with
        the same block format as the app's extractor-text parser.
      - Engine B (fallback): the native Node port (password + email ticket +
        captcha, and QR) behind the same contract.
      Contract additions: `POST /api/v1/xiaomi/link` body `{method:
      "password"|"qr"}` (default password); states add `needs_credentials`,
      `needs_code` (email 2FA), `needs_captcha` (`captchaImage` base64);
      `POST /api/v1/xiaomi/link/:id/credentials {username, password}`,
      `POST /api/v1/xiaomi/link/:id/code {code}`,
      `POST /api/v1/xiaomi/link/:id/captcha {code}`. Username/password/code
      live only in memory for that login, go straight to the engine's stdin,
      and are never logged, echoed or persisted; the PTY output is parsed in
      memory and discarded.
      Phone: "Vincular con ayuda del PC" asks usuario (correo, teléfono o
      ID) + clave in the app (masked), then the code or captcha if the PC
      asks, shows "buscando en las regiones", then the checkbox list.
      Agent-started link ("vincula mi cuenta Xiaomi"): the phone shows a
      notification that opens that form; the agent never sees the password.
- [ ] T6 Live: owner links the account from the phone, purifier controlled
      from Hogar and by voice, scale read from Salud; device matrix run.
- [ ] T7 (optional, owner decision later) Cloud control for cloud-only and
      gateway devices: opt-in stored session in Keystore, re-login on 403.

## Server contract for T5 (`devices` with Xiaomi rows)

T2 already parses and executes these forms on the phone; the server must
normalize and forward exactly them, and nothing else.

- `devices list` text is now **10 tab columns**:
  `id, name, kind, ip, driver, paired, room, nickname, model, controls`.
  Xiaomi rows: `kind=xiaomi`, `driver=xiaomi-miio`, `paired=0` when the
  device has no local key, and `controls` like
  `power=on|off;mode=0:Automático,1:Dormir,2:Favorito,3:Manual;fan_level=1:Nivel 1,...;sensors=temperature,relative-humidity,pm2.5-density,filter-life-level;actions=toggle,reset-filter-life`.
  `-` means empty. `lib/phone-agent.mjs:406` still documents 8 columns.
- New action `get`: `{action:"get", id, sensor?}`.
  - `sensor` is optional, `^[A-Za-z0-9._-]{2,40}$`; omit it to read every
    sensor. Any other action carrying `sensor` is refused.
  - Read-only: no approval, like `list`.
- `do` gains six actions inside the existing nested object:
  - `power` with required value `on|off`;
  - `mode` with a required value-list number (`^\d{1,3}$`);
  - `fan_level` with a required integer;
  - `brightness` with a required integer (`^\d{1,3}$`, 1..100 on a lamp);
  - `target_temperature` with a required integer (`^\d{1,2}$`, 16..32 °C);
  - `action` with a required spec slug (`^[a-z0-9.-]{3,60}$`).
  `power_on`/`power_off` stay valid for Xiaomi rows too. Every `do` keeps
  the existing `device` approval category.
- `bin/idupi-phone.mjs`: add `devices get <id> [sensor]`, add `get` to
  `DEVICE_ACTIONS`, the six value actions with their validators to
  `DEVICE_DO_VALUE_ACTIONS`, and update the help text.
- `lib/phone-agent.mjs`: document the 10 columns; say that `kind=xiaomi`
  rows are controlled with these `do` actions; mode/fan values are the
  numbers in `controls` (the labels are only for speaking).

## Findings

- Research §2 vector: the documented 96-byte packet has PKCS#7 applied
  **twice**. Its ciphertext decrypts with the documented key/iv to the JSON,
  the 0x00 and six 0x06 bytes, then one full 0x10 block; python-miio and the
  devices use one pass (80-byte packet for the same inputs). T2 pins key, iv,
  header and the MD5 checksum formula against the document, and pins the
  corrected packet plus the double padding so it cannot come back silently.
  `MiioCodecTest` is the reference.
- S400 layout (T3): the research matrix had the last two fields of object
  0x6E16 swapped. xiaomi-ble reads it with `struct.unpack("<BII", ...)`
  (profile, packed, timestamp) and the ESPHome S400 docs list data[1-4] as
  the packed metrics and data[5-8] as the timestamp; the parser follows the
  verified order and `S400ScaleTest` pins it. The packed word holds weight in
  0.1 kg (bits 0-10; 0 or 0x7FF = no weight), heart rate minus 50 in bits
  11-17 (decoded back with +50) and impedance in 0.1 ohm (bits 18-31).
- S400 "split" (T3): the documented split is two complete objects of one
  weigh-in, with different frame counters: weight + heart rate + 50 kHz
  impedance, then a no-weight final packet with the 250 kHz impedance. The
  per-device assembler waits for the final packet (3 s window), delivers a
  weight-only packet immediately (socks) and flushes the buffered weight when
  the final packet is lost. A fragmented object payload is also appended
  before decoding.
- Scale units and saves (T3): jin is never converted (the research says
  implementations disagree) and the card labels it; pounds convert with the
  0.45359237 factor. Health Connect 1.1.0 has no impedance record type, so
  impedance is card-only; a measured S400 heart rate is written as a
  single-sample `HeartRateRecord` with its own permission; body fat is not
  computed ("grasa corporal: próximamente"). S800 (51E2) is detected and
  captured only.

T8 (accounts hub and WebView sign-in):

- Google is the whole problem: Xiaomi's password form can end in an identity
  verification, and Google refuses OAuth inside WebViews
  (`disallowed_useragent`). The primary route is therefore Xiaomi's own login
  page in an in-app WebView: whatever Xiaomi asks (password, Google, SMS/email
  code, captcha) is completed there, and IDUPI only reads the `passToken` and
  `userId` cookies for `account.xiaomi.com`. Google navigations are intercepted
  before they load; "Continuar en el navegador" starts the QR session and opens
  its `loginUrl` in a Custom Tab while the app keeps polling `lp` (that long poll
  is server-side, so the browser login completes it). "Intentar aquí de todos
  modos" reloads with a desktop UA and is labeled as risky because Google may
  still block it.
- The passToken chain needs no password: `serviceLogin?sid=xiaomiio&_json=true`
  with the WebView cookies (plus `deviceId` when set) returns `ssecurity` and
  `location`; following `location` sets `serviceToken`; the existing eight-region
  scan and import run unchanged. The WebView's cookies and storage are cleared
  when the sheet closes, and the session is dropped after the scan.
- The old email-ticket chain was removed. Any `notificationUrl` or unmodelled
  challenge now opens in the WebView (identity list URLs included), and the
  passToken route finishes afterwards; the identity page is seeded with the
  `ick` cookie from the password attempt and the whole WebView jar is cleared
  with the rest. No route ends with "IDUPI no puede completar". Password +
  captcha remain a secondary form.
- Diagnostics use tag `IdupiXiaomi`: step names, WebView host+path without the
  query string (it can carry challenge contexts), cookie presence yes/no,
  serviceLogin status + Xiaomi code, location followed, per-region device
  count, QR poll state and challenge type. The sanitizer and a log-capture test
  pin that cookies, tokens, ssecurity, emails and query strings never print.
- Ajustes > Cuentas is a provider-row hub (Xiaomi today; the row model and
  actions take the provider kind so Google/Microsoft is one row later). A row is
  "Conectada" when it has imported devices or keys, shows the device/key counts
  and the last import date from a non-secret SharedPreferences store; Quitar
  clears the device store, the key store and that date. The last import is
  recorded on a successful cloud/extractor import and on a manual key save.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files (never the full suite).
- Before release: `scripts/device-matrix.ps1`.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | c66c5ce, f49eebe, 571c1c5, ce06b92 | Stores: AES-256-GCM Keystore blobs in `noBackupFilesDir`; device list `(did, name, model, mac, ip, token, home, room=null)`; per-MAC BLE keys; the single S200 bindkey migrates as the default key and the S200 card now reads it. Cloud: signed RC4 client with the research nonce vector, `rc4_hash__`/`signature` order, drop-1024 RC4 and response decryption; gethome, `get_device_cnt` shared homes, `home_device_list`, `blt_get_beaconkey`; all 8 regions with progress. Login: QR primary (in-app image plus browser link, server timeout) and password/captcha/87001/email-ticket secondary; session dropped after the scan, never persisted or logged. Ajustes > Cuenta Xiaomi: checkboxes (name, model, Wi-Fi/Bluetooth, key/token), extractor-text parser, manual key, Quitar; MIT notice at `app/src/main/assets/third_party_notices.txt`. 33 new unit tests (vectors, mocked login, parser, migration, no-secrets log capture). `:app:testDebugUnitTest` 2019 ok, 0 failures; `:app:assembleRelease` ok. |
| T2 | d4056b8, 3d693da, 7c1ee98, a092763, a0a3d8d | miIO: codec pinned to the research vector (key `6e83…`, iv `6f43…`, header, MD5 checksum; the document's 96-byte packet is double-padded — see Findings), hello, stamp + elapsed, 2 retries, 2 s timeout, typed failures (unreachable, token rejected, -32601, device code), rediscovery by hello broadcast, token never logged. Spec: released URN list + per-URN instance cached in `filesDir` for 30 days, refetch on an unknown siid/piid, offline cache; mapper by URN slug (power, mode, fan level, brightness, target/color temperature, six sensors, reset-filter/toggle) with vendor namespaces as extras. Fixtures: released mb5, lamp4, cuco cp1 and za2 AC. Hogar: Wi-Fi devices as `kind=xiaomi` rows with the same room/nickname labels, a spec-built card (switch, chips, sliders, sensors with units, actions), read-back after every set, "Solo por la nube (próximamente)" when hello does not answer (zero key included). Phone: `devices list` 10 columns (kind xiaomi, model, room, controls with mode values), `devices do` power/mode/fan_level/brightness/target_temperature/action, `devices get <id> [sensor]`, parser wired to the server's current args. 67 new unit tests (codec, client, spec cache, mapper, commands, parser, home rows, no-secrets). `:app:testDebugUnitTest` 2086 ok, 0 failures; `:app:assembleRelease` ok. |
| T3 | c322890 | Salud "Pesa Xiaomi": one 60 s low-latency scan for 0x181D, 0x181B and FE95 that stops on a stable reading. Parsers: Mi Smart Scale (kg/lb/jin flags, stabilized, removed), Body Composition (impedance, lb/jin), S200 0x4E16, S400/S400 Pro 0x6E16 with the 3 s two-packet assembler and the 0/0x7FF no-weight sentinels, S800 51E2 captured only (see Findings for the verified field order). Model auto-detect; per-MAC key first, default key second; missing/wrong key matched against imported `blt.` devices by MAC with a name-only message. Card shows the detected model, weight, lb note, impedance (card-only, Health Connect has no type), heart rate and "grasa corporal: próximamente", with confirm-then-save to `WeightRecord` and the optional single-sample `HeartRateRecord`. Keys and full MACs never logged; the capture shows only the MAC suffix. 32 new unit tests (per-family fixtures, stable/removed/lb/jin, impedance, S400 packets + timeout + sentinels, model detection, key selection, imported match). `:app:testDebugUnitTest` 2118 ok, 0 failures; `:app:assembleRelease` ok. T4 stays open. |
| T5 | f447e78 | Server: `devices` normalizer accepts `get {id, sensor?}` (sensor `^[A-Za-z0-9._-]{2,40}$`, refused on any other action) and the six `do` values — `power on|off`, `mode`/`fan_level` `^\d{1,3}$`, `brightness` 1..100, `target_temperature` 16..32, `action` `^[a-z0-9_-]{2,40}$` — rejecting unknown keys/values like the rest of the surface. Risk: `get` is free; every new `do` keeps the `device` category (`device_control`), auto-approved in an owner turn, money untouched. CLI: `devices get <id> [sensor]`, the six `do` forms with help text, and `formatDeviceList` pads an older 8-column phone to the 10 columns. Prompt: documents the 10 columns and `kind=xiaomi`, resolves "el purificador"/room/nickname, sends the NUMBER from `controls` for mode, one `devices do` per request, `devices get` before state questions, neutral Spanish with the exact label; TV rules intact. Docs updated. `node --test test/phone-store.test.mjs test/phone-risk.test.mjs test/idupi-phone-cli.test.mjs test/phone-agent.test.mjs test/phone-routes.test.mjs`: 194 pass, 0 fail. |
| T8 | 04564b6, 140f0b9, fe75a5b, b5fdf95, d63fbeb | Ajustes > Cuentas: provider-row hub (Xiaomi today) with Conectada/No conectada, device + BLE key counts, last import date (`XiaomiAccountMetaStore`, SharedPreferences, non-secret), Conectar / Volver a importar / Quitar; Quitar clears both encrypted stores and the date. Xiaomi detail: primary "Iniciar sesión en Xiaomi" opens `account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_locale=es_ES` in an in-app WebView (JS + cookies on, file/content access off), polls `passToken`/`userId` on page finish and while open, then calls `serviceLogin?_json=true` with the cookies (+`deviceId`), strips `&&&START&&&`, follows `location` for `serviceToken`, runs the existing region scan and import; cookies, web storage and form data are cleared when the sheet closes. Google is intercepted before it loads (`disallowed_useragent`): "Continuar en el navegador" starts the QR session and opens its `loginUrl` in a Custom Tab while `lp` keeps polling; "Intentar aquí de todos modos" retries with a desktop UA. `notificationUrl`/unmodelled challenges open in the same WebView (the old email-ticket chain was removed; the identity page is seeded with the attempt's `ick` cookie) so no route ends with "IDUPI no puede completar". Extractor text and manual key sit under "Otras formas de vincular". Diagnostics tag `IdupiXiaomi`: host+path only, cookie presence, serviceLogin status/code, location followed, per-region counts, QR poll state, challenge type; the sanitizer test pins that queries and cookie values never log. Tests: 16 new (cookie parsing, passToken success/code/missing ssecurity, Google decision, challenge routing, hub state, redaction) + updated login tests. `:app:testDebugUnitTest` 2134 ok, 0 failures; `:app:assembleRelease` ok. Installed on the phone: versionCode 105 / `2.04-cuentas` (`adb install -r` Success). |
| T9 app | 6527c7d, 0a92264, 76d939b, 28ff9da, 29e9f8b | App half of the PC-assisted link, against the binding contract and the owner's 22:00 revision. `data/xiaomi/pclink/`: the five base paths (`POST /link`, `GET /link/active`, `GET /link/:id`, `POST /link/:id/claim`, `DELETE /link/:id`), DTOs for start/status/claim, typed 404 `NotFound`, 410 `Gone`, `Rejected`/`Malformed`, and a Ktor bearer transport from the saved connection profile (30 s timeouts). Revision: `POST /link {method:password|qr}`, `needs_credentials`, `needs_code` and `needs_captcha` with `captchaImage`, and `POST /link/:id/credentials|code|captcha`. The account, code and captcha values live only in the form/coroutine (`remember`, never saved), go straight to the PC and never reach a log. The claim DTO maps `beaconkey`/`region` into `XiaomiDeviceCandidate`, ignores a blank `did`, and its `toString` (like the start DTO's) never prints a token, key or login URL. `XiaomiImporter` is now the single import path for cloud, extractor and PC claims (encrypted per-did device store + per-MAC BLE keys). Cuentas > Xiaomi: "Vincular con ayuda del PC" is the primary button when a PC profile is saved; it asks usuario + clave (masked), sends the code or captcha when the PC asks, shows waiting -> "Buscando equipos en X/8 regiones…" -> "Listo: N equipos.", claims once (sticky CLAIMED phase + claimed link id), shows the existing checkbox list, imports and clears the card; Cancelar sends DELETE. Opening Cuentas or the Xiaomi screen resumes `link/active` with its state, the account form or "Abrir inicio de sesión"; agent-started links never auto-open the browser. The landed server (ec6ee1f) is still QR-only, so a 404/405 on `/credentials` falls back to its `loginUrl` in the browser instead of failing; the password endpoints are ready for the server's revision. Agent-link notifications are server-side and absent from the landed server; active-link resume covers the form until they land. T8's in-app WebView moved under "Otras formas de vincular" as experimental with the cheap rendering fixes (opaque background, hardware layer, DOM storage on, forced/algorithmic dark off, mixed content never, desktop UA only on the Google fallback); a black screen cannot be verified without the owner's device. Diagnostics `IdupiXiaomi`: state, region and device counts only. 52 new tests (21 client DTO/errors/bodies, 24 state machine including resume/captcha/legacy fallback, 1 no-secrets flow, 6 import mapping); RED observed before the base and the revision implementations. `:app:testDebugUnitTest` 2186 ok, 0 failures; `:app:assembleRelease` ok. Installed: versionCode 106 / `2.05-xiaomi-pc`; the installed APK's sha256 matches the built one.
| T9 server | 0e6d1ba | Server half of the PC-assisted link. Engine A (`lib/xiaomi-extractor.mjs`) drives the official extractor v1.5.1 through a private PTY (`ringBytes: 0`, never listed): the `p` route, username, password, empty server, then the device blocks parsed into the claim payload; the pinned exe sha256 is re-verified before every run. Engine B (`lib/xiaomi-link-engine.mjs`) is the native password engine on the cloud port, and the chain hands over only on `UNAVAILABLE` (no binary, no Python, a captcha it cannot show), replaying the credentials, code and captcha so the owner never types twice. Routes: `POST /link {method:password|qr}`, status with `needs_credentials`/`needs_code`/`needs_captcha` + `captchaImage`, `POST /link/:id/credentials|code|captcha`, claim once, DELETE; link state is memory-only and the log carries states and counts only. Scrubbing masks only the exact secret with `***` and ignores values under 3 characters, so a one-letter password no longer chews a prompt apart; the captcha prompt is matched at its LAST occurrence (the banner matched too). `node --test test/xiaomi-cloud.test.mjs test/xiaomi-link-routes.test.mjs test/xiaomi-extractor.test.mjs test/idupi-phone-cli.test.mjs test/phone-agent.test.mjs`: 123 pass, 0 fail. |

## Security audit (PR #39, 2026-11-29)

Hunters audit-3 (server) and audit-5 (app); verifier audit-4. Fixed:
server c3eb86c (C1 pin `token_extractor.py` sha256 e4eb8220...192a30,
parent cross-checked with an independent download; C2 https + Xiaomi host
allowlist on every response-derived fetch/redirect; C3 spawn a fresh
verified copy of the exe; QR poll honours abort; CLI starts a password
link), app 4c4f90e / 443dd7f / 389c2e6 / ebea02e (XH-01 miio DID/id
binding + exact length; XH-02/06 WebView limited to Xiaomi https hosts, no
third-party cookies, challenge URLs not saved; XH-03 log only the phase
enum; XH-05 secrets in `remember` and cleared; XH-07 redacted toString;
XH-04 keyed scales need authenticated frames, no default-key fallback).
XH-V01 cleartext transport: pre-existing (network config unchanged), same
hardening follow-up as phase 2. Checks: app 2205 tests 0 failures; server
xiaomi/CLI/agent 134 pass; device matrix 6/6 PASSED (fresh debug APK
2026-11-29 10:19). Release 2.06 (versionCode 107, 5bbd04d), same signing
certificate as v1.76.
