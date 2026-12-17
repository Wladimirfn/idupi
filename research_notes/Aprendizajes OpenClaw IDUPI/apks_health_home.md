# APK research: health & home-management ideas for IDUPI

Research date: 2026-12-17
Scope: three APKs in `C:\Users\elmas\Downloads\apk` (read-only analysis; nothing installed, phone not touched, no ADB/phone access used).
Output: this note only; extraction/scanning happened in a temporary directory outside the repository.

## TL;DR

| File in `Downloads\apk` | What it actually is | Size / SHA-256 (short) | Verdict |
|---|---|---|---|
| `huawei-health-17-0-10-300.apk` | **Huawei Health** — `com.huawei.health`, v17.0.10.300 (1700010300) | 289,300,035 B / `27e6c6db…c3119` | Real health app; primary research target |
| `xiaomi-home-11-10-703.apk` | **Xiaomi Home** (Mi Home/Mijia) — `com.xiaomi.smarthome`, v11.10.703 (111017031) | 241,658,411 B / `682541eb…becdd` | Real smart-home hub; device-management research target |
| `uptodown-com.hihonor.health.apk` | **Uptodown App Store** — `com.uptodown`, v7.48 (748), label "Uptodown App Store" | 15,773,190 B / `69bada7b…050d5` | **Not Honor Health.** The filename is misleading; this is the Uptodown store client. Honor Health (`com.hihonor.health`) was not analyzed because its APK is not in the folder. |

Headline answers:

1. **Why would the IDUPI agent ask the owner to measure their pulse when the watch is already connected?**
   Because "watch connected" only describes the watch ↔ vendor-companion-app link; it does not mean heart rate reaches IDUPI. IDUPI reads heart rate **only from Health Connect** (`READ_HEART_RATE`, `READ_RESTING_HEART_RATE`). The Huawei Health APK analyzed here declares Health Connect **write** permission for only **steps, active calories burned and sleep** — **not heart rate** — and declares **no `BODY_SENSORS`**. Huawei Health stores watch heart rate inside its own HiHealth store and exposes third-party access through its own Health Kit / Wear Engine, not through Health Connect. So IDUPI's `missing_heart_rate` nudge fires (after 2 consecutive days with no heart-rate value, `HealthNudgePolicy.kt`) and the fix it can offer is "check your health app / take a measurement and sync", not a live sensor read. Even for watches whose companion app exports HR to Health Connect, the value only exists after the companion app syncs and the export toggle + permission are granted; consumer watches do not expose live HR to arbitrary third-party Android apps.
2. **What do these apps rely on?** Huawei Health: 232 permissions centred on Bluetooth/BLE + companion-device watch profile + location + activity/health sensors; Xiaomi Home: 113+1 permissions centred on BLE, Wi-Fi multicast/LAN, Wi-Fi provisioning, location, NFC/IR, camera/mic, package install and push — zero health/body-sensor permissions. Full lists in §2.
3. **Ideas for IDUPI:** spec/trait-driven device capabilities and local-first discovery from Xiaomi Home; explicit source-route health model, connection-vs-data-freshness diagnostics, and Huawei Health Kit as the official heart-rate route from Huawei Health. Details in §7–§8.

## Method and tooling

- `aapt.exe` / `aapt2.exe` from `C:\Users\elmas\AppData\Local\Android\Sdk\build-tools\37.0.0` (`aapt dump badging`, `aapt dump permissions`, `aapt dump xmltree … AndroidManifest.xml`, `aapt2 dump resources`).
- Signature verification attempted with `apksigner.bat` (produced no useful console output in this environment; not relied on).
- Python 3.12 for read-only ZIP inspection, DEX string-table extraction (parsed `string_ids` of every `classes*.dex`), and manifest/resource text parsing.
- No APK was installed, no emulator/phone was touched, no network calls were made to any vendor service. Strings printed were filtered for secret-like content before showing (one Uptodown string was redacted by that filter).
- Raw counts: Huawei Health 49 dex files / ~2.34 M dex strings; Xiaomi Home 12 dex + `assets/A3AEECD8.dex` / ~715 k dex strings; Uptodown 4 dex / ~161 k dex strings.

---

## 1. App metadata

| Field | Huawei Health | Xiaomi Home | Uptodown App Store |
|---|---|---|---|
| Package | `com.huawei.health` | `com.xiaomi.smarthome` | `com.uptodown` |
| Label (default / Spanish) | "Huawei Health" / "Salud de Huawei" | "Xiaomi Home" (all locales) | "Uptodown App Store" |
| versionName / versionCode | 17.0.10.300 / 1700010300 | 11.10.703 / 111017031 | 7.48 / 748 |
| minSdk / targetSdk / compileSdk | 26 / 35 / 36 | 24 / 36 / 36 | 23 / 36 / 37 |
| Native ABIs | arm64-v8a, armeabi-v7a | arm64-v8a only | arm64-v8a, armeabi-v7a, x86, x86_64 |
| Launcher activity | `com.huawei.health.MainActivity` | `com.xiaomi.smarthome.SmartHomeMainActivity` (aapt also lists `com.mi.blockcanary.ui.DisplayActivity` with LAUNCHER category) | `com.uptodown.activities.MainActivity` |
| ZIP entries / dex files | 14,794 / 49 | 12,387 / 12 (+1 asset dex) | 2,203 / 4 |
| Notable bundled pieces | HMS/AGC services, ArkUI-X (`assets/arkui-x`, `libarkui_android.so`), map SDK (AMap), `assets/bundle_plugins/PluginHealthModel.zip`, sleep/stress/step/body-composition native libs, `assets/SportTypeConfig.json`, `assets/healthModel/*` | Unity IL2CPP + Unity runtime (`libil2cpp.so`, `libunity.so`, `assets/bin/Data`), OpenCV, ONNX Runtime, HiAR AR SDK, Mi Continuity SDK, RN plugin zips (`assets/rn_plugins/miot.switch.spec.zip`, `miot.clock.mijia.zip`, `xiaomi.router.rmo15.zip`), `assets/device_config/plugin_config_*`, `assets/server_config/servers.json`, `assets/ble_gateway_guide/*`, `assets/MijiaRootCert.der` | Firebase/analytics, store APIs `api.uptodown.app`, `dw.uptodown.com/dwn/`; no health code |

File hashes (SHA-256):

```
27e6c6dbaa96e09e1314a1b40d00db4e87e73e8c8c8cbb54bcd495cf386c3119  huawei-health-17-0-10-300.apk
69bada7b653cca924ad0f1539ba024f01430327bb0382f599073bddf533050d5  uptodown-com.hihonor.health.apk
682541eb1ac2addb477899bdd210021c2809af5bfeabe683f4c83899540becdd  xiaomi-home-11-10-703.apk
```

---

## 2. Permissions each app relies on

### Huawei Health — 232 `uses-permission` entries

Main groups (unique names per group; some names fall in more than one keyword bucket):

- **Bluetooth / local radio (13):** `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` (maxSdk 31), `BLUETOOTH_PRIVILEGED`, `NEARBY_WIFI_DEVICES`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NFC`, Wi-Fi Display casting permissions (Huawei + Honor).
- **Location (5):** `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `ACCESS_LOCATION_EXTRA_COMMANDS`, `FOREGROUND_SERVICE_LOCATION`.
- **Health / sensors (19 in bucket, health-relevant ones):**
  - `android.permission.health.WRITE_STEPS`
  - `android.permission.health.WRITE_ACTIVE_CALORIES_BURNED`
  - `android.permission.health.WRITE_SLEEP`
  - `android.permission.ACTIVITY_RECOGNITION`, `android.permission.HIGH_SAMPLING_RATE_SENSORS`
  - **No `BODY_SENSORS`. No `android.permission.health.READ_*`. No `WRITE_HEART_RATE` in the manifest.**
  - Huawei/Honor internal permissions (`com.huawei.health.permission.*`, `com.huawei.hihealth.DEFAULT_PERMISSION`, `com.hihonor.health.permission.START_SERVICE`, etc.)
- **Companion device / foreground / sync (22):**
  - `android.permission.REQUEST_COMPANION_PROFILE_WATCH`
  - `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`
  - `REQUEST_COMPANION_RUN_IN_BACKGROUND`, `REQUEST_COMPANION_USE_DATA_IN_BACKGROUND`, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`
  - `FOREGROUND_SERVICE_HEALTH`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_REMOTE_MESSAGING`, `FOREGROUND_SERVICE_SPECIAL_USE`
  - `WRITE_SYNC_SETTINGS`, `WAKE_LOCK`, `HANDOFF` permissions (Huawei/Honor), `DISTRIBUTED_DATASYNC`.
- **Network (3):** `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`.
- **Accounts/contacts/calendar/phone/SMS (19):** `READ_PHONE_STATE`, `READ_PHONE_NUMBERS`, `READ_CALL_LOG`, `READ_CONTACTS`, `READ_CALENDAR`, `WRITE_CALENDAR`, `SEND_SMS`, `READ_SMS`, `CALL_PHONE`, `ANSWER_PHONE_CALLS`, `PROCESS_OUTGOING_CALLS`, `MODIFY_PHONE_STATE`, `READ_PRIVILEGED_PHONE_STATE`, etc.
- **Camera/mic/media/storage (11):** `CAMERA`, `RECORD_AUDIO`, `READ_MEDIA_*`, `MANAGE_EXTERNAL_STORAGE`, `READ/WRITE_EXTERNAL_STORAGE` (legacy limits).
- **Install/packages/overlay (4):** `REQUEST_INSTALL_PACKAGES`, `QUERY_ALL_PACKAGES`, `GRANT_RUNTIME_PERMISSIONS`, `WRITE_SECURE_SETTINGS`.
- **Boot/alarm/notifications (8):** `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM`, `RECEIVE_SENSITIVE_NOTIFICATIONS`, `ACCESS_NOTIFICATION_POLICY`, `SET_ALARM`.
- Also declares many Huawei-system signature permissions (`com.huawei.*`, `com.hihonor.*`), i.e. it is heavily integrated with Huawei/Honor ROMs.

Manifest `<queries>` includes `com.google.android.apps.healthdata` (Health Connect), `com.huawei.hms`, `com.huawei.hwid`, `com.huawei.appmarket` and many wallet/bank packages (NFC/wallet features). `<uses-feature android.software.companion_device_setup>` is declared.

### Xiaomi Home — 113 `uses-permission` + 1 `uses-permission-sdk-23`

- **Bluetooth / local radio (11):** `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, legacy `BLUETOOTH`/`BLUETOOTH_ADMIN`, `NEARBY_WIFI_DEVICES`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NFC`, `TRANSMIT_IR`.
- **Location (5):** `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` (also sdk-23), `ACCESS_BACKGROUND_LOCATION`, `ACCESS_FIND_LOCATION`, `ACCESS_LOCATION_EXTRA_COMMANDS`.
- **Health/sensors: 0.** No `BODY_SENSORS`, no `android.permission.health.*`, no `ACTIVITY_RECOGNITION`.
- **Foreground/connected/network (7):** `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`, `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`.
- **Media/camera/mic (8):** `CAMERA`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `READ_MEDIA_AUDIO/IMAGES/VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE`.
- **Install/packages/overlay (3):** `QUERY_ALL_PACKAGES`, `REQUEST_INSTALL_PACKAGES`, `SYSTEM_ALERT_WINDOW`.
- **Accounts/phone (6):** `GET_ACCOUNTS`, `MANAGE_ACCOUNTS`, `AUTHENTICATE_ACCOUNTS` (legacy), `READ_PHONE_STATE`.
- **Alarm/notifications/push (5+):** `POST_NOTIFICATIONS`, `SCHEDULE_EXACT_ALARM`, `SET_ALARM`, plus many vendor push permissions (Xiaomi MiPush, Huawei HMS Push, Honor, OPPO/Heystap, Vivo, Meizu, JPush, Getui, Google C2DM) and `com.xiaomi.smarthome.permission.*` / `com.xiaomi.permission.AUTH_SERVICE` / `com.xiaomi.mi_connect_service.permission.RECEIVE_ENDPOINT`.
- `<queries>` includes `com.xiaomi.mi_connect_service`, `com.xiaomi.mihomemanager`, `com.xiaomi.wearable`, `com.mi.health`, `com.xiaomi.hm.health`, `com.xiaomi.bluetooth`, `com.xiaomi.account`, `com.xiaomi.shop`, `com.xiaomi.router`, `com.xiaomi.mico`, etc. — package visibility for its ecosystem, not health-data access.

### Uptodown — 33 `uses-permission`

Store-client profile: `INSTALL_PACKAGES`, `DELETE_PACKAGES`, `REQUEST_INSTALL_PACKAGES`, `REQUEST_DELETE_PACKAGES`, `QUERY_ALL_PACKAGES`, `MANAGE_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, accounts, `RECORD_AUDIO`, `PACKAGE_USAGE_STATS`, `FOREGROUND_SERVICE(_DATA_SYNC)`, `POST_NOTIFICATIONS`, Firebase/ADS permissions. No health, Bluetooth, location, camera or body-sensor permissions.

---

## 3. Huawei Health: health data sources and what is actually readable

### 3.1 The app's own health platform: HiHealth + Health Kit

- Local health store / service: `com.huawei.hihealthservice.HiHealthService`, `com.huawei.hihealth.HiHealthData`, `com.huawei.hihealth.data.constant.HiHealthDataKey$HeartRate` (also `$Sleep`, `$Stat`, `$WeightSet`, `$BloodPressureSet`, `$BloodOxygenSaturation`, `$StressAndRelaxationKeys`, `$StatPpgIrregularHeartBeat`, etc.), `com.huawei.hihealth.data.type.HiHealthDataType`.
- Health Kit SDK present in the APK: `com.huawei.hihealthkit...` classes (`HiHealthKitClient`, `HiHealthKitBinder`, `HiHealthDataType`), plus `com.huawei.hihealthservice.hihealthkit.BridgeServiceActivity`.
- Third-party access screens: `com.huawei.ui.thirdpartservice.activity.healthkit.HealthKitActivity`, `...ThirdPartySyncActivity`, `...me.activity.thirdparty.HealthKitThirdPartyAuthActivity`, `HealthKitThirdPartyAccountAuthActivity`, `WearKitAuthActivity`, and scheme `hihealth://` / host `huaweihealth.app`.
- Third-party sync hub list includes QQ Health, WeChat, Strava, Runtastic, Komoot, Device Share and Health Connect.
- Local database is encrypted (`libsqlcipher.so` present; strings `hihealth_003.db`, `HiHealthDataStore`). Access from other apps is through the HiHealth/Health Kit permission model (Huawei ID + app authorization), not a public Android provider.

**Takeaway:** watch/band heart rate, sleep, SpO2, stress, weight, blood pressure, ECG, blood sugar, etc. live in Huawei's own HiHealth platform. Huawei Health handles many data types (heart rate, resting HR, SpO2, TruSleep/CoreSleep stages, stress, body composition/weight, BP, ECG/arrhythmia, blood sugar), but third-party reads are gated by Huawei's Health Kit / Wear Engine ecosystem.

### 3.2 Health Connect: this version exports only 3 record types

Manifest-declared Health Connect permissions (the complete set — verified directly in the manifest):

- `android.permission.health.WRITE_STEPS`
- `android.permission.health.WRITE_ACTIVE_CALORIES_BURNED`
- `android.permission.health.WRITE_SLEEP`

Corroborating code strings found in DEX:

- `toSdkStepsRecord`, `writeSteps stepsRecord`, `PlatformStepsRecord`
- `toSdkActiveCaloriesBurnedRecord`, `writeCalories activeCaloriesBurnedRecords`
- `toSdkSleepSessionRecord`, `writeSleep sleepSessionRecords`, `PlatformSleepSessionRecord`
- `HealthConnectClientImpl`, `androidx.health.connect.client.records.*`, `android.health.connect.datatypes.*`
- UI/activity: `com.huawei.ui.thirdpartservice.activity.healthconnect.HealthConnectActivity`, `.PrivacyLaunchActivity` handling `androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE` + `VIEW_PERMISSION_USAGE` (HEALTH_PERMISSIONS), resource strings such as `IDS_health_connect_sleep_title` = "Sleep record" and `IDS_health_connect_sleep_note` = "Sleep states".

The DEX contains the generic Health Connect client permission-name constants (READ_*/WRITE_* taxonomy comes with the library/bridge), **but the manifest only requests the three WRITE permissions above**. In particular there is **no `health.WRITE_HEART_RATE` and no `health.READ_HEART_RATE`**, and **no `BODY_SENSORS`**.

**Implication (important, and newer than IDUPI's 2026-11-24 note):** on this Huawei Health version, steps, active calories and sleep can be exported to Health Connect (if the owner enables the Huawei Health → Health Connect connection), but **heart rate is not exported to Health Connect**. So IDUPI's Health Connect reader can never see Huawei Health heart rate from this build. `odd/tasks/phone-health.md` says "Huawei Health does NOT write to Health Connect" — that statement needs re-verification on the owner's phone/version: at least steps/calories/sleep appear to be supported now; heart rate is still not.

### 3.3 Watch connection story (Huawei Health)

- Android companion-device flow: `REQUEST_COMPANION_PROFILE_WATCH`, `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`, `CompanionDeviceService`, `CompanionDeviceDaemonService`, `CompanionDeviceManager` usage.
- BLE: `BluetoothGatt`, `BluetoothLeScanner`, `BluetoothAdapter`, `BluetoothDevice` strings; plus Wear Engine (`com.huawei.wearengine`, WearEngineClient/Service/DeviceIdMap) and Wear Kit (`WearKitAuthActivity`, `IWearKit`, HiWear) — Huawei's SDKs for phone↔wearable integration.
- Pairing/sync code: `pairDevice`, `bindDevice`, `btDevicePair`, `WiFiBindDevice`, `onDevicePaired`, `PAIRING_PASSED`, `getConnectWatchDeviceInfo`, `watch device connected`, `getLastConnectedWatchfaceInfo`, `DeviceMonitorReceiver`, account sync services (`AccountSyncService`, `AccountAuthenticatorService`), cloud model classes (`HeartRateBasic`, `HeartRateTotal`, `HeartRateRiseAlarmBasic`).
- Honor compatibility is built into the same APK: manifest permissions/services for `com.hihonor.health.permission.START_SERVICE`, `com.hihonor.*`, `com.hihonor.synergy.*`.

**Pattern:** vendor app owns the watch connection and sensor data; it syncs to its own cloud/local store. Third-party apps get data through the vendor's own SDK/authorization (Health Kit OAuth/Health Kit on-device, Wear Engine) or through the limited Health Connect export. There is no "read the watch's live heart rate" public API used here.

---

## 4. Xiaomi Home: device-management patterns

### 4.1 Protocol/model stack

- **MIoT spec-driven device model:** DEX strings `miot-spec-v2`, `urn:miot-spec-v2:…` (e.g. `urn:miot-spec-v2:device:phone:0000A0FE:miot-t3:1`), `MIOTSpec`, `miot-spec`, `MIOTDevice`, `MiotController`, `MiotScenes`.
- **Per-device plugins / capability definitions shipped as assets:** `assets/rn_plugins/miot.switch.spec.zip` (20.6 MB), `miot.clock.mijia.zip`, `xiaomi.router.rmo15.zip`; regional plugin configs `assets/device_config/plugin_config_cn-zh_cn`, `de-en`, `i2-in`, `ru-ru`, `sg-en`, `us-en`; RN SDK bundle `assets/plugin_rn_sdk/sdk.bundle`.
- **Local miIO protocol:** `_miio._udp.local.` via JmDNS/NsdManager (`JmDNS`, `NsdManager`, `mdnsStartDiscover`), `MiioLocalAPI`, `miio-localapi`, RPC method strings `miIO.info`, `miIO.xset`, `miIO.xdel`, `miIO.event`, `miIO.ota_install`, `miIO.config_router`, `miIO.ir_learn`, `miIO.ir_read`, `miIO.get_powermode`, `miIO.stop_diag_mode`, `miIO.handshake`.
- **Cloud HTTP API paths seen as strings:** `/home/rpc/`, `/home/rpcv2/`, `/home/device_list`, `/home/binddevice`, `/home/check_binded`, `/home/checkversion`, `/home/devupgrade`, `/home/device_new`, `/device/bltbind`, `/device/lapbind`, `/device/blelockbind`, `/device/deviceinfo`, `/device/devicepass`, `/device/set_props`, `/v2/blemesh/auth`, `/v2/blemesh/bind`, `/v2/blemesh/ctl_info`, `/v2/blemesh/dev_info`, `/v2/blemesh/query_dev`, `/scene/start`, `/scene/list`, `/scene/edit`, `/scene/editv2`, `/scene/delete`, `/scene/history`, `/scene/idfy_start`, `/v1/home/share`, etc.
- **Regional cloud config:** `assets/server_config/servers.json` (~450 KB JSON; data keyed by region codes such as `de`, `el_gr`, `ru`, `es_US`, `fr`, …), plus region JSONs and `international.SelectServerActivity` / `ServerLocationIncompatibleActivity`.

### 4.2 Discovery, provisioning and pairing flows (from manifest components + strings)

- QR/code onboarding: `ScanQRCodeDeviceActivity`, `ScanBarcodeActivity`, `ScanBarcodeConnectActivity`, `ResetDevicePage`.
- BLE scan/provisioning: `ScanBleDeviceActivity`, `ScanChooseBluetoothDevice`, `bluetooth` manager/`BluetoothGatt` classes, `MIOTBluetooth`, `miioBleEncrypt`/`miioBleDecrypt`.
- Wi-Fi provisioning: `SmartConfigMainActivity`, `SmartConfigProcessManager`, `wifiSmartConfigAsync`, `wifiSmartConfigMacAsync`, `retryNewSmartConfig`, step state classes `com.xiaomi.smarthome.smartconfig.step.*`.
- Gateway / sub-device: `ChooseUdpDeviceActivity`, `ChooseGatewayDevice`, `GatewayAddDeviceListActivity`, `PlcGatewayListActivity`, `MeshSubDeviceConnectActivity`, `BLEMeshBatchBindActivity`/`SetRoomActivity`, `InitPlcSubDeviceActivity`, `BindSubDeviceActivity`, `ChooseDeviceActivity`, `ble_gateway_guide` assets.
- Home/room/scene management: `SmartHomeMainActivity`, `AllDeviceActivity`, `HouseMainActivity`, `CreateHouseActivity`, `HomeCategoryAssembleActivity`, `HomeEnvSubChartActivity`, `HomeEnergySubPageActivity`, `ScenarioLightEditPage`, `scene/*` endpoints, `MIOTScene`/`MiotScenes`.
- Integrations: `MijiaStateProvider`, `MijiaStateService`, `ControlViewHostService`, `TinyWidgetContentProvider` (home-screen widgets), `MiJiaControlService`, `SmartAssistantActivity` (voice), IR (`TRANSMIT_IR`), NFC, `libmicontinuity_sdk.so` (Mi Continuity), Unity 3D house (`House3dActivity`, `libil2cpp/libunity`), AR (`libhiar*`), ONNX/OpenCV (camera AI).
- Package queries for `com.mi.health`, `com.xiaomi.wearable`, `com.xiaomi.hm.health` (Mi Fitness / Zepp Life / Mi Health) indicate ecosystem awareness/automation hooks, but **Xiaomi Home has no health/body-sensor permissions and is not a health data source**.

### 4.3 Device-management ideas worth copying

- **Capability/spec-driven UI and control:** devices are described by a spec (`urn:miot-spec-v2`) and rules/plugins; IDUPI's existing "ficha MiOT" per model follows the same idea — keep the model/trait mapping data-driven and reusable for local + cloud transports.
- **Layered transport:** local UDP/mDNS first (`_miio._udp.local.`), cloud API fallback, BLE/gateway for sleepy or mesh devices. IDUPI already controls Wi-Fi Xiaomi devices directly over the LAN (miio); the Xiaomi Home strings confirm the local RPC vocabulary (`miIO.info`, `miIO.xset`, `miIO.xdel`, `miIO.event`, `miIO.ota_install`, `miIO.config_router`).
- **Provisioning as an explicit state machine:** QR/BLE/Wi-Fi smartconfig/gateway paths with reset/re-bind/verify steps (`/home/check_binded`, `/device/verify_qrcode`, `/device/bltbind`, `/v2/blemesh/bind`). For IDUPI, model "find → identify → bind → name/room → verify" instead of a single pairing call.
- **Structure:** homes → rooms → devices → scenes → sub-devices/gateways; scenes have start/list/edit/history/idfy endpoints.
- **Regional configuration:** servers/config per region rather than one global host.
- **Caution:** no health/body sensors; Xiaomi Home is cloud-account-centric and huge (Unity/AR/ONNX). IDUPI should keep its local-first, zero-extra-app approach and take only the data-model and discovery patterns.

---

## 5. Uptodown file — why Honor Health cannot be reported

- `aapt dump badging` → `package: name='com.uptodown' versionCode='748' versionName='7.48'`; label `Uptodown App Store`; launcher `com.uptodown.activities.MainActivity`.
- DEX string scan: 189 unique matches for `uptodown` (`api.uptodown.app`, `dw.uptodown.com`, `com.uptodown.*`, `Uptodown.db`, `_nsduptodown._tcp.`); only 2 strings matched `hihonor|honor` and they are unrelated (`honorRequest`, `LAYOUT_HONOR_REQUEST`); no `com.hihonor.health` package code or health permissions.
- Conclusion: this is a valid, self-contained Uptodown App Store client, not a wrapper/placeholder for Honor Health. Honor Health (`com.hihonor.health`) should be fetched again if its manifest/behavior is needed.
- For IDUPI context: Honor Health is already catalogued in `HealthSources.kt` with route `HIDDEN_DISPLAY` (same hidden-display reader as Huawei Health); Huawei Health's own APK includes Honor compatibility permissions/services, so the two apps likely share lineage/UX patterns. But that is inference from IDUPI code + Huawei Health strings, not from an Honor Health APK.

---

## 6. Why does IDUPI ask the owner to measure their pulse when the watch is already connected?

### 6.1 What IDUPI actually asks, and when

- `app/src/main/java/com/idupi/app/data/health/nudge/HealthNudgePolicy.kt`:
  - `MISSING_HEART_RATE("missing_heart_rate")`, title `"Falta tu pulso"`, phrase `"tu pulso"`, action label `"Actualizar ahora"`.
  - `OTHER_MISSING_DAYS = 2`; `LOOKBACK_DAYS = 14`. The missing-data nudge fires only if some day in the 14-day window had a heart-rate value, today does not, and today + prior consecutive day(s) have no value for at least 2 days; it is rate-limited to once per 24 h per kind.
  - Body copy: `"Hace N días que no registras tu pulso. "` + `"¿Revisas tu app de salud un momento?"` (generic tail for non-weight metrics).
  - The day builder reads `HealthDaySummary.metrics.heartRateBpm ?: restingHeartRateBpm`.
- The same card/nudge is shown on the "Salud" screen and delivered through the scheduler/notifier (`HealthNudgeScheduler`, `HealthSaludViewModel.nudgeFor`).
- The AI daily digest (`idupi-server/lib/health-digest.mjs`) only receives the merged daily metric lines (`heartRateBpm`, `restingHeartRateBpm`, `heartRateMin`, `heartRateMax` when present); its prompt demands non-medical recommendations ("move more, regular bedtime, screen break") and the generated text may phrase the missing heart-rate gap as "measure your pulse". It has no live sensor access.

### 6.2 Where IDUPI's health data can come from

- `app/src/main/AndroidManifest.xml`:
  - Health Connect read: `READ_STEPS`, `READ_DISTANCE`, `READ_TOTAL_CALORIES_BURNED`, `READ_ACTIVE_CALORIES_BURNED`, `READ_HEART_RATE`, `READ_RESTING_HEART_RATE`, `READ_SLEEP`, `READ_EXERCISE`, `READ_WEIGHT`, `READ_OXYGEN_SATURATION`, plus `READ_HEALTH_DATA_IN_BACKGROUND`.
  - Health Connect write (from the Xiaomi scale feature): `WRITE_WEIGHT`, `WRITE_HEART_RATE`.
  - No `BODY_SENSORS`; no BLE watch client — Bluetooth permissions are for the Xiaomi BLE scale (MiBeacon).
- `app/src/main/java/com/idupi/app/data/health/HealthSources.kt`:
  - `com.mi.health` / `com.xiaomi.wearable` (Mi Fitness), `com.xiaomi.hm.health` (Zepp Life), Samsung Health, Google Fit, Fitbit, Garmin, Withings, Polar, Oura, Strava → route `HEALTH_CONNECT`.
  - `com.huawei.health` (Huawei Health), `com.hihonor.health` (Honor Health) → route `HIDDEN_DISPLAY` ("Lectura desde el PC"), i.e. IDUPI PC scrapes the app screen over ADB/scrcpy; it is not reading Huawei Health's database.
- `idupi-server/docs/huawei-health-kit.md`: Huawei Health Kit connector is prepared but **not registered and not enabled** (`lib/huawei-health-kit.mjs` only reports config status; no network/OAuth calls).
- `odd/tasks/phone-health.md`: Health Connect is the standard store; Mi Fitness/Samsung Health write steps/heart rate/sleep/calories; Huawei Health does not publish to Health Connect (note: see §3.2 — newer Huawei Health declares HC export for steps/calories/sleep only); Huawei Health's active route is the hidden-display "Hoy" screen parse, whose fields are steps/exercise/stress/water/sleep/weight etc., not a continuous heart-rate feed.

### 6.3 The physical/API reason

A watch being "connected" (paired with its vendor app over BLE) does not make its heart-rate sensor readable by IDUPI:

1. **No standard live HR channel for third-party apps.** Consumer watches use vendor-proprietary BLE services. The Bluetooth SIG Heart Rate Measurement service (`0x180D`) is only usable if the watch exposes it as an open peripheral, which paired consumer watches normally do not. Neither Huawei Health nor IDUPI requests `BODY_SENSORS` (and that permission is for on-device sensors / wearable sensor APIs, not arbitrary paired watches).
2. **Huawei Health specifically:** watch HR is collected by Huawei Health into HiHealth (local encrypted store + Huawei cloud) and exported to third parties through Health Kit/Wear Engine. Its manifest for v17.0.10.300 declares Health Connect writes only for steps, active calories and sleep. So even if the watch is connected and synced in Huawei Health, **heart rate never appears in Health Connect**, and IDUPI's Health Connect reader sees no HR. The hidden-display route only reads what is on the "Hoy" screen, not a new HR sample.
3. **Other vendors (Mi Fitness, Samsung Health, etc.):** HR reaches Health Connect only after the watch syncs to its companion app and the companion app's Health Connect export is enabled, with IDUPI's `READ_HEART_RATE` granted. Sync is periodic/historical, not a live stream; a just-connected watch or a paused/failed sync leaves a gap.
4. **Heart rate is an on-demand optical measurement.** A watch only records a fresh HR when worn, still, and the sensor is active (periodic background sampling or opening the HR app/measuring). For a current value, the watch must be asked to measure; IDUPI has no control channel to trigger the watch's sensor.
5. So the agent's request is really a **missing-data nudge**: its only inputs are daily summaries (Health Connect or scraped screen). When `heartRateBpm` is null for 2+ days, the policy says "Falta tu pulso … ¿Revisas tu app de salud un momento?" with "Actualizar ahora" (and the digest may translate that into "mídete el pulso"). It is not evidence that the watch connection is broken; it is evidence that the data path watch → vendor app → Health Connect → IDUPI is absent for HR.

### 6.4 What would resolve it (ideas; no code changes made)

- **Show connection vs data-flow separately:** "Reloj conectado a Huawei Health" and "Salud (Health Connect) recibió pulso por última vez: nunca / hace X" — use Health Connect data origins + metric source map; IDUPI already tracks per-metric sources in the summary. Then the UI/copy can say what is actually missing.
- **For Health Connect-exporting vendors:** grant IDUPI `READ_HEART_RATE`/`READ_RESTING_HEART_RATE`, enable the vendor's "Health Connect" toggle, trigger a watch ↔ app sync, then "Actualizar ahora". If the vendor doesn't export HR (e.g. Mi Fitness notes say it does export HR but not stress/HRV — verified by IDUPI), check the source's export ability.
- **For Huawei/Honor Health:** the official programmatic route is **Huawei Health Kit** (developer registration + OAuth + Health Kit scopes + review, already documented in `idupi-server/docs/huawei-health-kit.md`); it is currently disabled. Unless that is enabled, heart rate is only visible inside Huawei Health; asking the owner to open/read there (or measure on the watch and open Huawei Health to sync) is the only path. The hidden-display reader could be extended only if a Huawei Health screen exposes a numeric HR value (the current "Hoy" parse gets steps/exercise/stress/water/sleep/weight).
- **Copy:** change the ask from "measure your pulse" to "open <vendor app> / sync your watch and check Health Connect" when the known cause is no HR export; keep "measure" only when the vendor export supports HR but the watch has not measured/synced.
- **Do not** expect a BLE watch client to solve this generically: vendor protocols are proprietary and need per-vendor SDKs (Huawei Wear Engine, etc.).

---

## 7. Comparison: data types / permissions relied on

| Capability | Huawei Health (com.huawei.health) | Xiaomi Home (com.xiaomi.smarthome) | Uptodown (com.uptodown) | IDUPI (current) |
|---|---|---|---|---|
| Health Connect access | WRITE steps, active calories burned, sleep only | none | none | READ steps/distance/calories/HR/resting HR/sleep/exercise/weight/SpO2 + background read; WRITE weight/HR (scale) |
| `BODY_SENSORS` | no | no | no | no |
| Heart rate source | HiHealth/Huawei Health store; watch HR not exported to Health Connect | none | none | Health Connect only; Huawei/Honor via hidden display (no HR number) |
| Health Kit / vendor health SDK | HiHealthKit, Health Kit OAuth activities, Wear Engine/WearKit | no | no | connector prepared, disabled |
| Watch/companion pairing | CompanionDeviceManager watch profile, BLE GATT/LE, WearEngine | no (BLE for IoT devices) | no | BLE only for Xiaomi scale; no watch client |
| IoT/local device control | no (Huawei ecosystem device sharing only) | miIO UDP/mDNS, Wi-Fi smartconfig, BLE/Bluetooth Mesh, gateways, scenes/rooms, IR/NFC | no | Xiaomi Wi-Fi devices via local miio; BLE Xiaomi scales |
| Key risky permissions | Bluetooth/nearby, background location, companion/watch, activity, exact alarms, sensitive notifications, Huawei system perms | Bluetooth/nearby, background location, Wi-Fi multicast, NFC/IR, camera/mic, QUERY_ALL_PACKAGES, install packages, overlays, push | install/delete packages, QUERY_ALL_PACKAGES, MANAGE_EXTERNAL_STORAGE, accounts, mic | Bluetooth scan/connect, location (BLE scan), Health Connect read/write, overlay, accessibility-ish features |

---

## 8. Concrete ideas for IDUPI (derived from the APKs)

1. **"Why is the pulse missing?" diagnostic**: for each HR gap, show (a) last Health Connect HR sample + data origin, (b) whether any installed source is a Health Connect writer (IDUPI already collects `installedApps` + origins), (c) whether the source is a hidden-display source (Huawei/Honor), (d) whether vendor export to Health Connect is known to include HR. Then choose nudge text accordingly.
2. **Huawei Health Kit** remains the only clean live/official Huawei HR route; the APK confirms Huawei Health is the gatekeeper (HiHealth + HealthKit auth activities). While disabled, show "Huawei Health no comparte pulso con Health Connect; se lee solo la pantalla Hoy" rather than implying the watch is disconnected.
3. **Nudge wording**: `missing_heart_rate` → "Abre tu app de salud y sincroniza" vs "mide tu pulso en el reloj" depending on whether the source actually exports HR.
4. **Watch presence**: Huawei uses `REQUEST_COMPANION_PROFILE_WATCH` + Bluetooth; an Android companion-device association check could be a future "connected?" indicator but not a data source (and would require new permissions).
5. **Health Connect export check**: because Huawei Health now writes steps/active calories/sleep (manifest v17.0.10.300), revisit `phone-health.md`'s statement and test on the owner's phone whether Huawei steps/sleep/calories now arrive via Health Connect; if yes, IDUPI could prefer Health Connect over screen-scraping for those metrics and reserve the hidden-display reader for what HC lacks (Huawei's HR, stress, SpO2, etc., if visible).
6. **Xiaomi Home ideas**: carry over the spec-driven capability model (`urn:miot-spec-v2`-like local ficha), mDNS (`_miio._udp.local.`) + cloud fallback ordering, explicit provisioning state machine (QR → BLE/Wi-Fi → bind → verify), home/room/scene hierarchy, and per-region server configuration. Avoid its cloud-account/plugin-heavy footprint.

---

## 9. Evidence index (for follow-up)

- APK metadata: `aapt dump badging` on the three files; manifest XML trees dumped and parsed (permission counts 232 / 114 / 33).
- Huawei Health:
  - Manifest: only `android.permission.health.WRITE_STEPS`, `WRITE_ACTIVE_CALORIES_BURNED`, `WRITE_SLEEP`; no `BODY_SENSORS`; no health reads; `<uses-feature android.software.companion_device_setup>`; `<queries>` contains `com.google.android.apps.healthdata`.
  - DEX strings: `toSdkStepsRecord`, `toSdkSleepSessionRecord`, `toSdkActiveCaloriesBurnedRecord`, `writeSteps`, `writeSleep`, `writeCalories`; `HiHealthDataKey$HeartRate`, `HiHealthKitClient`, `HealthKitThirdPartyAuthActivity`, `WearEngineClient`, `pairDevice`; `REQUEST_COMPANION_*` in manifest.
  - Assets/native: `assets/bundle_plugins/PluginHealthModel.zip`, `assets/AutoScript_heart_rate_commands.xml`, `assets/sleep/*`, `libDetailSleepJni.so`, `libStressAdvice.so`, `libshlsleepmgmt.so`, `libbodycomposition.so`, `libhichain_sdk_jni.so`, `libsqlcipher.so`.
- Xiaomi Home:
  - DEX strings: `_miio._udp.local.`, `MiioLocalAPI`, `miIO.info`, `miIO.xset`, `miIO.xdel`, `miIO.event`, `miIO.ota_install`, `miIO.config_router`, `miot-spec-v2`, `/v2/blemesh/auth`, `/v2/blemesh/bind`, `/home/device_list`, `/home/binddevice`, `/scene/start`; manifest components `ScanBleDeviceActivity`, `SmartConfigMainActivity`, `BLEMeshBatchBindActivity`, `ChooseGatewayDevice`, `SmartHomeMainActivity`; permission bucket health/sensors = 0.
  - Assets: `assets/rn_plugins/*.zip`, `assets/device_config/plugin_config_*`, `assets/server_config/servers.json`, `assets/ble_gateway_guide/*`.
- Uptodown: package `com.uptodown`, label "Uptodown App Store", 0 health permissions, 2 incidental "honor" strings, 189 uptodown API strings.
- IDUPI references: `app/src/main/java/com/idupi/app/data/health/nudge/HealthNudgePolicy.kt`; `app/src/main/java/com/idupi/app/data/health/HealthSources.kt`; `app/src/main/AndroidManifest.xml` (Health Connect permissions); `idupi-server/lib/health-digest.mjs`; `idupi-server/docs/huawei-health-kit.md`; `odd/tasks/phone-health.md`; `idupi-server/docs/phone.md` (health routes/metrics).

---

```json
{"memory_candidates":[
  {"title":"Uptodown APK mislabeled as Honor Health","type":"discovery","content":"What: C:/Users/elmas/Downloads/apk/uptodown-com.hihonor.health.apk is actually Uptodown App Store (com.uptodown, v7.48, versionCode 748), not com.hihonor.health. Why: aapt badging shows com.uptodown/Uptodown App Store; DEX has 189 uptodown strings and no health/Honor Health code or health permissions. Where: Downloads\\apk; research_notes/Aprendizajes OpenClaw IDUPI/apks_health_home.md. Learned: Honor Health itself was not analyzed; obtain the real com.hihonor.health APK before drawing Honor conclusions."},
  {"title":"Huawei Health 17.0.10.300 Health Connect export is steps/calories/sleep only; no heart rate, no BODY_SENSORS","type":"discovery","content":"What: Huawei Health v17.0.10.300 (com.huawei.health) manifest declares only android.permission.health.WRITE_STEPS, WRITE_ACTIVE_CALORIES_BURNED and WRITE_SLEEP for Health Connect; no READ_HEART_RATE/WRITE_HEART_RATE and no BODY_SENSORS. DEX shows toSdkStepsRecord/toSdkSleepSessionRecord/toSdkActiveCaloriesBurnedRecord and HealthConnectActivity. Why: explains why IDUPI's Health Connect reader never sees heart rate from a connected Huawei/Honor watch. Where: APK research; updates odd/tasks/phone-health.md line that said Huawei Health does NOT write to Health Connect (steps/calories/sleep appear exportable now; HR is not). Learned: verify on owner's phone; heart rate needs Huawei Health Kit (registered/OAuth, still disabled) or hidden-display reading, and Wear Engine/HiHealth handle the watch link."},
  {"title":"Xiaomi Home device-management patterns from 11.10.703 APK","type":"discovery","content":"What: Xiaomi Home (com.xiaomi.smarthome v11.10.703) is an IoT hub with MIoT spec-v2 capability model (urn:miot-spec-v2), RN/spec plugin zips, local miIO UDP discovery via JmDNS/NsdManager on _miio._udp.local. with RPC methods miIO.info/xset/xdel/event/ota_install/config_router, cloud /home/rpc, /home/device_list, /home/binddevice, /device/bltbind, /v2/blemesh/auth+bind, /scene endpoints; QR/BLE/Wi-Fi smartconfig/gateway/BLE-mesh provisioning activities; regional server_config/servers.json. Why: ideas for IDUPI home-management patterns. Where: APK research notes. Learned: Xiaomi Home has zero health/BODY_SENSORS permissions and is not a heart-rate source; its only wearables touchpoint is package visibility queries."},
  {"title":"Why IDUPI asks to measure pulse with watch connected","type":"discovery","content":"What: IDUPI reads heart rate only from Health Connect (READ_HEART_RATE/READ_RESTING_HEART_RATE); no BODY_SENSORS, no BLE watch client. HealthNudgePolicy 'missing_heart_rate' triggers after 2 consecutive days with no HR value (24h cooldown) with title 'Falta tu pulso' and body 'Hace N días que no registras tu pulso. ¿Revisas tu app de salud un momento?' / 'Actualizar ahora'; the AI digest only sees daily metrics. Why: a connected watch links to its vendor app, not to IDUPI; Huawei Health does not write HR to Health Connect (only steps/active calories/sleep), HR stays in HiHealth/Health Kit; other vendors export HR to HC only after app sync + export toggle + permission, and watches don't expose live HR to third-party apps. Where: IDUPI HealthNudgePolicy.kt, HealthSources.kt, AndroidManifest.xml, idupi-server/lib/health-digest.mjs, docs/huawei-health-kit.md. Learned: fix is source-route diagnostics and copy ('sync your health app') rather than implying watch disconnect; Huawei Health Kit is the real Huawei HR route but remains disabled."}
]}
```
