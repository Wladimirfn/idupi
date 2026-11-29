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

- [x] T1 Research: OEM catalog (Samsung One UI, Motorola, Xiaomi HyperOS/MIUI,
      Honor MagicOS) of telemetry/ads/analytics and known resource hogs safe
      to restrict, with sources; what "efecto de video" is on One UI.
- [x] T2 Helper 0.7 + app: `info processes`, `free-ram`, `standby`, guardian
      store/worker/Ajustes card/report, OEM catalog asset, phone commands
      `guardian ...`. Tests.
- [x] T3 Server: command types, CLI, risk, docs, agent playbook. Tests.
- [ ] T4 Live: "libera la RAM" frees measurable RAM (done 10:19: 3.30 -> 5.64 GB, 2 commands); guardian keeps a watch
      list restricted across a reboot; restore works.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease :shellhelper:assembleRelease`.
- Server: `node --test` on touched test files (not the full suite: known hang).

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | (research) | consult-1 (sources: UAD-NG uad_lists.json, sysapps.bayton.org, technastic, XDA): 5 Samsung, 6 Motorola, 6 Xiaomi, 6 Honor, 4 common candidates, all reversible levels; never gms/gsf/xmsf. "Efecto de video" = Samsung Video call effects `com.samsung.android.vtcamerasettings` (runs during calls; restriction untested, prefer its own toggle); Video enhancer package unverified. Rule adopted: record each package's original appop + standby bucket and restore those. |
| T3 | cc95a26 | work-2: info processes, free-ram, standby, guardian list/add/remove/run; risk optimization; CLI; docs; RAM/guardian playbook. Touched tests 149 ok. |
| T2 | 34359e9, d4fc488 | work-1: helper 0.7 (processes, free-ram, standby, protected set), guardian store/plan/worker (6 h + screen-off 30 min throttle), Ajustes card, `guardian` command. App 1783 ok, helper 19 ok. Follow-up e546e0d + eb5dd86: helper 0.8 `app-state`, originals persisted before the first restriction and restored exactly (exempted/never left alone), 27-entry OEM catalog in `<queries>`, test that gms/gsf/xmsf are absent. App 1797 ok, helper 20 ok. 1.91-guardian (versionCode 92) via Entregas `dlv-bc2ba33f9ed8` (adb off); server restarted 10:08. Helper upgrade to 0.8 relies on 267ae72 (MY_PACKAGE_REPLACED recovery). |
| Live 1 | 9a7ec14 | 10:14 owner: bubble red, nothing ran. Turn `pat-79fae1d1f6ac` failed on `EPERM rename phone-agent-turns.json.tmp` (Windows transient lock), `pat-11a2ef1e6695` on PHONE_TURN_EXIT (headless claude CLI; owner ran /login right after, CLI answers again: likely an expired login, not proven). 9a7ec14: shared `renameWithRetry` (EPERM/EBUSY/EACCES, 5 back-offs) in all 11 JSON stores; 452 store tests ok; server restarted. Helper auto-upgraded to 0.8 after the 1.91 install (267ae72 proven live): `shell info processes` lists Facebook 488 MB cached, Instagram 340, WhatsApp 328, Huawei Health 305... MemAvailable 3107/11084 MB. |
| Live 2 + fix | d694415 | 10:19 turn `pat-...` "liberando un poco de ram": `shell info processes` -> `shell free-ram facebook, instagram, youtube, x`: MemAvailable 3.30 -> 5.64 GB (+2.35 GB); 0.02 GB before via Device Care. Flaw: free-ram used `force-stop`, which leaves the stopped state (no push until opened) on followed chat apps (Instagram). Fix: listed packages use `am kill` (same RAM, notifications keep working); prompt says so; helper 0.9, app 1.92-ram-sin-silenciar (versionCode 93) via Entregas `dlv-adc78e6cc92c`; server restarted. App 1797 ok, helper ok, prompt tests 33 ok. |
