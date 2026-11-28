# Phone guardian (phase 2 backlog F5)

Locator: `odd/tasks/phone-guardian.md` · Engram mirror: `odd/phone-guardian/tasks`
Branch: `feat/alert-actions` (published together with F1-F4)

## Objective

The phone stays light on its own: IDUPI sees which processes use RAM, frees it
for real (not only caches), and keeps a watch list of telemetry / ads /
resource-hog packages restricted on a schedule, like a daemon. It works on
the owner's Samsung and on Motorola, Honor and Xiaomi through OEM profiles.
Every guardian action is reversible (restrict, never disable or uninstall on
its own).

## Evidence

- 2026-11-27 17:45 bubble "puedes optimizar la ram": trim-caches + background
  limits, RAM 4.36 -> 4.34 GB free; Device Care's own action was not used.
- 2026-11-28 bridge `shell info memory`: "3.23 GB disponibles de 11.62 GB";
  no per-process view exists (status `apps: []`), so the agent cannot tell
  what to stop (owner mentioned an "efecto de video" process).
- Helper today: info storage|memory|battery|packages, trim-caches,
  force-stop, background allow|ignore (appops RUN_ANY_IN_BACKGROUND),
  disable/enable, uninstall, channels.

## Contract

- Helper 0.7 actions:
  - `info processes`: top 20 processes by PSS: `package<TAB>label<TAB>MB<TAB>state`
    (state: foreground|visible|service|cached), plus a first line with
    MemAvailable/MemTotal.
  - `free-ram`: `am kill-all` (cached/background only), then force-stop of the
    request's optional package list; reports MemAvailable before -> after.
  - `standby <pkg> <active|working_set|frequent|rare|restricted>`
    (`am set-standby-bucket`).
  - Protected packages (IDUPI, helper, launcher, keyboard, phone/dialer,
    SystemUI, settings, the foreground app) are refused for force-stop,
    standby and kill lists.
- Guardian (app): Ajustes card "Guardián del teléfono" (off by default):
  watch list persisted (package, level `background` = RUN_ANY_IN_BACKGROUND
  ignore, `strict` = background ignore + standby restricted, `stop` = strict +
  force-stop when the screen turns off); a periodic pass (every 6 h, plus a
  throttled pass at screen off) re-applies levels through the bridge and
  records a report (apps kept in check, RAM before/after, last pass). OEM
  profile suggestions (catalog per manufacturer, detected from Build) appear
  as "Sugeridas" that the owner adds with one tap; restore = level `none`
  (background allow + standby active).
- Server: `shell info processes`, `shell free-ram [pkg...]`, `shell standby
  <pkg> <bucket>`, and `guardian list|add <pkg> <level>|remove <pkg>|run`
  commands (validation, CLI, risk: optimization, auto-approved in owner
  turns); phone-agent playbook: RAM requests = `info processes` -> `free-ram`
  (+ heavy non-essential packages) -> report numbers; "vigila / mantén a raya
  X" = `guardian add`; never use the Device Care UI when the shell is up.
- OEM catalog: verified package names per OEM with reason and source; only
  restrict levels (never disable) are suggested automatically.

## Tasks

- [ ] T1 Research: OEM catalog (Samsung One UI, Motorola, Xiaomi HyperOS/MIUI,
      Honor MagicOS) of telemetry/ads/analytics and known resource hogs safe
      to restrict, with sources; what "efecto de video" is on One UI.
- [ ] T2 Helper 0.7 + app: `info processes`, `free-ram`, `standby`, guardian
      store/worker/Ajustes card/report, OEM catalog asset, phone commands
      `guardian ...`. Tests.
- [ ] T3 Server: command types, CLI, risk, docs, agent playbook. Tests.
- [ ] T4 Live: "libera la RAM" frees measurable RAM; guardian keeps a watch
      list restricted across a reboot; restore works.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease :shellhelper:assembleRelease`.
- Server: `node --test` on touched test files (not the full suite: known hang).

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
