# Google Play and Android Auto rules for IDUPI

Read 2026-12-09 from the official pages linked below. Policies change: re-read
the source before every production submission.

## Decision

One codebase, two editions (Gradle flavor dimension `edition`):

| Edition | Who gets it | What it contains |
|---|---|---|
| `play` | Google Play | Only what Play policy allows. No IDUCar. |
| `personal` | Owner, sideloaded | Everything, IDUCar included. Never uploaded. |

The car surface of `play` is an **IoT templated app** (Car App Library) that
shows and switches the owner's home devices. Nothing else of IDUPI fits a
category that Google accepts.

## Android for Cars

### Categories that can be published

Source: [Supported app categories](https://developer.android.com/training/cars#supported-app-categories).

| Category | Android Auto production | Fits IDUPI? |
|---|---|---|
| IoT | Yes | **Yes**: Hogar devices |
| Navigation | Yes | No: needs its own turn-by-turn engine, test drive mode, cluster data (NF-1..NF-7). Handing a route to Waze does not qualify |
| POI | Yes | Not today: needs parking, charging or fuel discovery (PF-1) |
| Weather | Yes | No |
| Media (audio) | Yes | No: an assistant menu is not audio content (PC-1) |
| Messaging notifications | Yes | No: see MF-5 below |
| Templated messaging, calling, templated media | Testing tracks only | No |
| Games | Yes, parked only | No: the **only** parked category Android Auto supports |
| Video, browsers | Android Automotive OS only | No |

### What the old car module broke

| Old component | Rule | Status in `play` |
|---|---|---|
| `IduCarProjectionService` (unpublished `aauto.aar`) | Car UI must use the Car App Library, a media service or messaging notifications | Removed |
| `IduCarAutoParkedAlias` (`CAR_LAUNCHER`) plus `appCategory="game"` | Parked apps on Android Auto are games only; declaring a non-game as a game is deceptive (PC-1) | Removed |
| `IduCarLauncherAlias` (HOME launcher) | Owner decision: gone | Removed from **both** editions |
| `IdupiCarMediaService` (assistant behind a media browser) | PC-1 | Removed |
| Car cards for other apps' notifications (`CarMessagingBridge`) | MF-5: the app must be a peer-to-peer messaging service, not a notification service | Disabled |
| In-car WebView (YouTube, Maps) | SA-1, PC-1 | Removed |
| Google sign-in inside a WebView | Google blocks OAuth in embedded WebViews | Removed |

### Checklist for the IoT app

Source: [Car app quality](https://developer.android.com/docs/quality-guidelines/car-app-quality).

| ID | Rule | How IDUPI meets it |
|---|---|---|
| PC-1 | No features outside the category | Only home devices |
| EP-1 | Works as described | Needs a live check, see "Open risks" |
| EP-2 | Relaunch restores state | Opens on the device list, re-read on every start |
| SA-1 / ST-1 | No animation, no scrolling text | Templates only |
| IU-1 | No images besides icons | Vector icons only |
| VI-1 | If the phone is needed, say to look only when it is safe | Empty-state and pairing copy |
| AC-1 | At most 5 screens per task | 2 screens (list, device) |
| DR-1 | Button feedback within 2 s | The tile shows a loading state at once |
| DR-2 / DR-3 | Launch and content within 10 s | Stored list first, network after |
| VD-1 / TH-1 | Contrast, light and dark | Host colors, tinted icons |
| NA-1 / AD-1 | No ads | None |
| IN-1 | Only driver-relevant notifications | None posted to the car |
| IT-1 | See below | Enforced by `CarHomePolicy` and its tests |

IT-1 while driving:

- **Allowed**: read the state; one-touch on/off or open/close; run an existing scene.
- **Forbidden**: setup, pairing or device selection; create, edit or reorder;
  fine control (temperature, brightness, volume level).

Template limits: the host caps list size (`ConstraintManager`, usually 6) and
the number of template steps. Never hardcode a larger grid.

## Phone app policies

| Feature | Rule | `play` |
|---|---|---|
| AI agent that drives the phone through Accessibility | [Accessibility API](https://support.google.com/googleplay/android-developer/answer/10964491): an app that can "autonomously initiate, plan, and execute actions or decisions is strictly prohibited" | Removed, together with the floating bubble that lives in that service |
| Installing APKs pushed from the PC | [REQUEST_INSTALL_PACKAGES](https://support.google.com/googleplay/android-developer/answer/12085295): installing must be the core purpose | Removed; an APK can only be saved or shared |
| Updating IDUPI outside Play | [Device and Network Abuse](https://support.google.com/googleplay/android-developer/answer/16559646) | Impossible without the installer |
| Embedded helper APK, in-app adb, `WRITE_SECURE_SETTINGS` | Same policy: no installing other apps, no bypassing system protections | Removed, helper asset not packaged |
| adb against the owner's Google TV (Hogar > Cuidar) | Our own line, not a Play quote: it changes packages on another device, so it follows the row above | Removed; only the guided options stay |
| `READ_MEDIA_IMAGES` | Photo picker must be insufficient | Removed |
| `READ_CONTACTS` | Contact picker required from 2027-01-27 | Removed |
| `RECORD_AUDIO`, phone state | Only served the bubble, the phone agent or IDUCar | Removed |
| Fine location | Only the Android 10-11 BLE scan needs it | Capped at API 30 |
| Battery optimization exemption | Only for eligible apps | Removed |
| Notification access (Alertas) | User Data policy: prominent disclosure and consent | Kept; disclosure pending |
| Usage access | Same | Kept; disclosure pending |
| Health Connect | [Health apps declaration](https://support.google.com/googleplay/android-developer/answer/16679511) and one justification per data type | Kept; declaration pending |
| Finance | Financial features declaration | Kept; declaration pending |
| Foreground service `dataSync` | Declaration with a demo video | Kept; declaration pending |

## There is no useful legal gap

Reviewers inspect the uploaded bundle, not the intention. Hidden switches,
remote flags or a server message that re-enables a removed feature count as
deceptive behavior and can end the developer account, not only the release.

The legitimate room is this: **a different app that is never uploaded to Play
is not subject to Play policy.** That is what the `personal` edition is for.
Private distribution has its own rule to watch: Android developer verification
applies to sideloaded apps on certified devices as it reaches each country.

Never publish the `personal` edition on a testing track "just for me" either:
closed and open testing are reviewed.

## Open risks

1. **Home reach from the car.** The drivers talk to devices over the home
   Wi-Fi. Away from home the car screen can only say so. EP-1 needs a relay
   (the owner's PC over Tailscale, or Home Assistant) before production.
2. **Reviewer access.** Play must be able to test the app. IDUPI needs a demo
   mode or a reachable test server plus simulated home devices.
3. **Personal developer accounts** created after 2023-11-13 need a closed test
   with 12 testers for 14 continuous days before production.
4. **Data safety form** must match `PRIVACY.md` for the `play` edition.
