# Phase 2 security audit (owner 2026-11-28, before publishing)

Locator: `odd/tasks/phase2-security-audit.md` · Engram mirror: `odd/phase2-security-audit/tasks`
Branch: `feat/alert-actions`

## Objective

Owner: "cerremos acá y subamos la fase 2, pasa los PR por el agente de
seguridad de IDUPI". Audit the phase 2 diff (`main...feat/alert-actions`,
105 commits) with the idu-pi audit fleet (hunter + independent verifier),
fix confirmed findings, then push and open the stacked PRs.

## Audit runs

- Pre-scan `idu-pi security-scan --full`: 1 lead (`scratch/test-provider-models.mjs:13`),
  refuted (unchanged since the first commit, hardcoded literals, not imported).
- Hunters: audit-3 (server + shell helper), audit-5 (app). audit-2 failed
  (Antigravity third-party quota).
- Verifier: audit-4 (pi hy4): 3 confirmed, 1 needs_validation, 2 rejected.

## Verdicts

| ID | Verdict | Disposition |
|----|---------|-------------|
| F1 money tap classification (`idupi-server/lib/phone-risk.mjs:238`) | confirmed | Fix T1 |
| A01 phone trusts server category | rejected | Hardening (phone-side money package mirror), folded into F1 |
| A02 reply grant not bound to recipient/body | rejected | Approval binds an immutable command snapshot; grant keyed by approvalId |
| A03 calendar auto-accept of alert-derived proposals | confirmed | By design: the owner asked for this mode (opt-in, off by default, notice + 5 min undo). Accepted risk, documented; see T3 |
| A04 duplicate calendar insert after restart (`CalendarReporter.kt:84`) | confirmed | Fix T2 |
| A05 cleartext transport | needs_validation -> pre-existing | `network_security_config.xml` unchanged on this branch; hardening note for a later round |

Hardening notes (not blocking): LG SSAP trust-all TLS + plaintext fallback;
SSDP LOCATION fetched without a private-address policy; `SseFrameParser`
logs malformed frame payloads; TV `adb-shell` free-form after device
approval; stale comment `phone-risk.mjs:382-385` (shell batch is
auto-approved in owner turns).

## Tasks

- [x] T1 Server: in a money foreground app, every tap/long_press (text, id
      or coordinates, including neutral labels) and `type --submit` is
      category `money`; money verbs gain send-money synonyms (enviar dinero,
      transferir, giro, remesa, recargar, abonar, donar). Fix the stale
      shell-batch comment. Regression tests in `phone-risk.test.mjs` and an
      owner-turn test in `phone-store.test.mjs`.
- [x] T2 App: calendar auto-accept is idempotent across restarts: a durable
      proposal-id -> event-id marker written right after insert; a pending
      marker is settled (re-post the decision) instead of inserting again;
      undo removes the marker. Tests.
- [x] T3 Docs: record A03 as accepted owner-requested behavior in the PR.
- [x] T4 Push the 5 stacked PRs (alerts, notify + direct actions,
      deliveries + guardian, home, polish + scale).

## Checks

- Server: `node --test test/phone-risk.test.mjs test/phone-store.test.mjs test/phone-routes.test.mjs`.
- App: `./gradlew :app:testDebugUnitTest`.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | 7a9a83c | work-2: money foreground wins for every tap/long_press and `type --submit`; send-money phrases; stale comment fixed; docs/phone.md. `node --test` phone-risk/store/routes/agent 147 ok; parent re-run phone-risk+store 88 ok. Live after the next server restart (a live PTY was open, restart deferred). |
| T2 | b38d39b | work-1: `CalendarAutoAcceptMarkers` (SharedPreferences in production), re-post instead of re-insert, UNDONE marker for failed reject. RED 4/4 then green; `:app:testDebugUnitTest :app:assembleRelease` 1986 ok. |
| T3 | - | A03 recorded as accepted owner-requested behavior (table above + PR body). |
| T4 | - | Pushed to Wladimirfn/idupi; stacked PRs #34 (alerts, base main) -> #35 (notify + direct) -> #36 (deliveries + guardian) -> #37 (home) -> #38 (polish + security). Merge in order; idubox migration still pending with the owner. |
