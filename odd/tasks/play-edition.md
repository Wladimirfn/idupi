# play-edition

Objective: make IDUPI publishable on Google Play; keep IDUCar private. Branch `feat/play-edition` (from `feat/updates-inbox` b4d8fe5).
Delivery: `ask-on-risk`; nothing is pushed without the owner. Runner: `gradlew :app:testPersonalDebugUnitTest :app:testPlayDebugUnitTest`.
Rules and sources: `docs/ANDROID_AUTO_RULES.md`.

## Specs

- S1: "idupi tanto enci la apps con el modo iducar cumplan las leyes de google para publicarlo".
- S2: the car interface uses "exclusivamente las plantillas aprobadas por Google"; validate with the "Desktop Head Unit (DHU)".
- S3: write `ANDROID_AUTO_RULES.md`.
- S4: "debemos elimiinar ese laucher que tiene idupi integrado en el modulo de auto ese fuera".
- S5: "si iducar puede vivir sin idupi lo dejamos y no lo publico . y solo idupi". IDUCar is never published; only IDUPI is.
- S6: "si es posible mantener algunas cosas que queden en vacio legal". Only legitimate room counts: what Play forbids lives in an edition that is never uploaded.
- S7: "cerremos todo lo que quedo pendiente por ahora": no new work on the older open tasks.

Assumptions: A1 the personal edition keeps `com.idupi.app`, its signature and every current feature except the HOME launcher. A2 the play edition uses the same application id.

## Tasks

- [x] T1 (S3) Rules document. Inline. 9790f0d
- [x] T2 (S1, S5, S6) `edition` flavors, play manifest, personal-only dependencies and helper asset, manifest allowlist gate. Inline. 6d0348f
- [x] T3 (S1) Hide the removed features in the play UI and startup. Inline. 6d0348f, 3a554ee, 83293dc
- [x] T4 (S4) Remove the HOME launcher from both editions. Inline. 3a554ee
- [x] T5 (S2) IoT `CarAppService` with templates. Inline. c2f576d
- [x] T6 (S2) Live check on the emulator and on the DHU with the owner's S24 (see L11).
- [ ] T7 (S1) Physical split: move IDUCar, adb, accessibility and installer code to `src/personal` so the play bundle does not carry it.
- [ ] T8 (S1) Prominent disclosures: notification access, usage access, Health Connect.
- [ ] T9 (S1, S2) Home reach from the car through the PC.
- [ ] T10 (S1) Reviewer demo mode, privacy policy for play, Data safety, declarations, store listing, signed AAB.

## Log

- L1 (2026-12-09, owner, verbatim): "ya mira cerremos todo lo que quedo pendiente por ahora que ya esta medianamente estable y probado necesito que idupi tanto enci la apps con el modo iducar cumplan las leyes de google para publicarlo para ello necesitamos estudar y recombertir la apps sobre todo iducar reconvertir [pasted Android for Cars guidance] ANDROID_AUTO_RULES.md y si es posible mantener algunas cosas que queden en vacio legal la idea es poder instalar idupi ojo debemos elimiinar ese laucher que tiene idupi integrado en el modulo de auto ese fuera , si iducar puede vivir sin idupi lo dejamos y no lo publico . y solo idupi"
- L2 (2026-12-09) Can IDUCar live without IDUPI? Not as its own APK today: its code imports about 50 IDUPI types (inbox notices, offline AI, PC client, LAN drivers, accessibility, phone memory). It does live in an unpublished `personal` edition of the same code, which costs nothing and breaks nothing.
- L3 (2026-12-09) Biggest blocker is not IDUCar: Play bans an AI agent that acts through the Accessibility API. No declaration fixes it, so phone control and the bubble exist only in `personal`.
- L4 (2026-12-09) T6 of `iducar-projection.md` (official NAVIGATION fallback) is superseded: NF-1 requires our own turn-by-turn engine.
- L5 (2026-12-09) Evidence. Unit suites pass in both editions (personal 3459 tests, play 3465, 0 failures). `CarHomeTemplatesTest` 4/4 on the Pixel 8 emulator. `assemblePersonalRelease` and `bundlePlayRelease` pass one at a time (together they exhaust the 2 GB Gradle heap).
- L6 (2026-12-09) `verifyPlayReleaseManifest` fails when an approved line is removed (negative control). It was added because a library had merged `WRITE_EXTERNAL_STORAGE` into the play manifest.
- L7 (2026-12-09) The play AAB has no helper APK, no `aauto` classes and no projection activity. It still carries IDUCar and accessibility classes as undeclared dead code: T7 removes them and must be done before the first upload.
- L8 (2026-12-09, owner, verbatim): "y si me buemo de sistema operativo y uso https://github.com/grapheneos". Answered in chat; no scope change.
- L9 (2026-12-09) Emulator walk of the play edition: Vehicle, Deliveries, Dashboard, Settings and Alerts offer no IDUCar, bubble, phone agent or APK install. Personal edition: IDUCar opens and IDUPI is no longer a HOME candidate.
- L10 (2026-12-09) Independent audit (audit-5) of b4d8fe5..d056208: S1 failed, S2-S5 passed. One blocker: the play edition still offered and ran adb care actions on a Google TV. Three minor: the manifest gate compared names only, saved phone agent screens could reopen, and guardian work kept running after switching editions. All four fixed in 83293dc. Unit suites: personal 3461, play 3470, 0 failures. The gate fails when the location cap or a library component is not approved (negative control). Both release artifacts rebuilt; the play debug build starts on the emulator without a crash. The Google TV menu was checked by unit tests only: the emulator has no TV to open it with. The recheck confirmed the four fixes and found no regression in the personal edition.
- L11 (2026-12-09) DHU 2.0 with the owner's S24 Ultra (Android Auto 18.1): `IDUPI Hogar` appears in the launcher and opens. Checked: empty state, grid, device screen, state read, off button (the request reached the device), no-connection message, and the same screens under `restrict all`. The devices were samples served from the PC and stored only in the test app; no real device was switched. Found and fixed: the empty-state text was cut off by the host, which hid the parked-car advice. The test build is now called "IDUPI Play". Not checked: the light theme (the host stayed dark after `day`), rotary input and a real car.
- L12 (2026-12-09) Owner decisions: the repo stays public and people use the GitHub releases link; IDUPI goes to Play in the `play` edition. The public v2.47 APK was replaced by a build without the unlicensed `aauto` classes. Next proposal, not started: a home screen widget with important alerts and the next agenda item, for both editions (Google announced phone widgets in Android Auto for 2026; availability not confirmed). Work stopped here for the day.
