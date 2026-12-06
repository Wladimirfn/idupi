# PC control R1 (desk agent fixes)

Branch `fix/idupi-pc-control` · delivery `single-pr` (one worktree) · server tests `node --test --test-timeout=120000 test/*.test.mjs` · Go tests `go test ./...` in `idupi-server/screen-helper`.

## Specs

S1. open-app catalog is the union of `Get-StartApps` and App Paths
(`HKLM`, `HKCU`, `WOW6432Node`). App Paths entries launch the validated
registered `.exe` via `Start-Process` with the path passed in the environment
(never a model-provided path); the visible name is the exe base name.

S2. `parseKeyCombo` accepts modifier-only taps (`win`, `windows`, `super`,
`meta`, `ctrl`, `alt`, `shift` alone) as one atomic `keyvk`; `ctrl+alt` stays
invalid.

S3. `bin/idupi-desk.mjs` surfaces the typed errors `INVALID_KEY`,
`INVALID_TEXT`, `INVALID_POINT`, `INVALID_APP`, `INVALID_BATCH`,
`INPUT_FAILED`, `APP_FAILED`, `APP_NOT_FOUND` with the server's fixed message
strings so the agent can self-correct.

S4. Screenshots default to the monitor containing the foreground window
(fallback primary); `--desktop` captures the whole virtual desktop;
`--monitor <n>` captures that monitor. Coordinate mapping stays correct,
including a negative monitor origin (Go helper + `desk-computer.mjs` + CLI +
desk-agent prompt hint). The screen helper rebuilds through
`ensureHelperBuilt` when any `.go` source is newer than the exe.

S5. Phone → PC forwarder: `idupi-phone desk ask "<text>"` creates a desk turn
(`POST /api/v1/desk/turns`), polls it with a bounded budget, answers
`Enviado. Sigue en el panel del escritorio.` on timeout, and refuses inside a
desk turn. The phone prompt gets the routing rule and the allowed subcommand;
the desk side marks forwarded turns (`origin: "phone"`) and wraps the text as
an owner request relayed from the phone. Quoted messages, notification and
screen text inside stay untrusted data. The phone bubble keeps its single Bash
prefix.

S6. Tests for every item (`node --test`); full server suite fail=0; `go vet`
and `go test` for the touched Go package. Logs carry kinds/counts only, never
app names, typed text or paths. Commits are conventional, with explicit paths
and no AI attribution; `.brief/**` is never staged.

## Tasks

- [x] T1 (S1, S4) App Paths catalog + monitor screenshots in
      `lib/desk-computer.mjs`, `index.mjs`, `screen-helper/computer_windows.go`,
      `screen-helper/coords.go` + tests.
- [x] T2 (S2) Modifier-only key taps + tests.
- [x] T3 (S3) Typed CLI screen errors + tests.
- [x] T4 (S4) CLI screenshot flags and desk-agent prompt hint + tests.
- [x] T5 (S5) `desk ask` forwarder, desk provenance wrapping, phone prompt and
      allowed subcommand + tests.
- [x] T6 (S6) Full suite, go vet/test, commits.

## Log

L1. Task R1 PC-CONTROL. Implement YOUR diagnosis fixes (run rpa6) in the NEW worktree C:/Users/elmas/AndroidStudioProjects/IDUPI-worktrees/pc-control (branch fix/idupi-pc-control). Scope (server only; do NOT touch idupi-server/web/**, lib/pty-*, lib/inbox-*, lib/app-settings-*, app/**; other workers own those):
1. open-app: union catalog Get-StartApps + App Paths (HKLM, HKCU, WOW6432Node); App Paths entries launch the validated registered .exe via Start-Process with env-passed path (never a model-provided path); name from exe base name. Optional running-window fallback only if cheap.
2. parseKeyCombo: modifier-only taps (win/windows/super/meta/ctrl/alt/shift alone) as one atomic keyvk; `ctrl+alt` stays invalid.
3. bin/idupi-desk.mjs: surface typed errors (INVALID_KEY, INVALID_TEXT, INVALID_POINT, INVALID_APP, INVALID_BATCH, INPUT_FAILED, APP_FAILED, APP_NOT_FOUND) with the server's fixed message strings so the agent can self-correct.
4. Screenshots: default to the monitor containing the foreground window (fallback primary); `--desktop` for the whole virtual desktop; `--monitor <n>`; keep coordinate mapping correct incl. negative origin (screen-helper Go + desk-computer.mjs + CLI + desk-agent prompt hint). Rebuild the screen helper exe only if the repo tracks a build step for it; say how it gets rebuilt.
5. Phone→PC forwarder: `idupi-phone desk ask "<text>"` (POST /api/v1/desk/turns, bounded poll, honest "enviado, sigue en el panel" on timeout, refuse inside a desk turn), phone-agent prompt routing rule + allowed subcommand, desk side marks forwarded turns and wraps the text as owner request relayed from the phone; quoted messages/notification/screen text inside stay untrusted data. Keep the phone bubble's single Bash prefix.
Tests for each (node --test). Before committing run the FULL server suite `cd idupi-server && node --test --test-timeout=120000 test/*.test.mjs` and require fail=0 (screen-stream timing tests can flake under load — rerun that file alone to confirm, report both). go vet/test for any Go touched. Privacy: logs kinds/counts only, never app names, typed text, paths. Commit in 2+ work units (conventional, explicit paths, no AI attribution); never stage .brief/**. Do NOT delegate, do NOT open desktop apps, do NOT perform real computer-use actions on the PC, do NOT restart the live server. Report commits, files, test counts.

L2. Implementation (2026-12-06).

- S1: `createDefaultAppCatalog` now runs one PowerShell pass that unions
  `Get-StartApps` with App Paths from HKLM, HKLM\WOW6432Node and HKCU.
  `parseAppCatalogJson` validates absolute `.exe` paths, dedupes App Paths by
  name and keeps the source kind. `launch(entry)` sends Start entries through
  `shell:AppsFolder` and App Paths entries through
  `Start-Process -FilePath $env:IDUPI_APP_EXE`: the catalog path is the only
  path, model text never reaches the script. A real read-only catalog call on
  this PC returned total=227, start=171, appPaths=56, braveFound=true,
  allLaunchable=true (counts/boolean only, no names logged). The optional
  running-window fallback was skipped: it needs a window/process enumeration
  that is not cheap.
- S2: a lone modifier returns `vk=<modifier>` with empty `modifiers`, so the
  service sends exactly one atomic `keyvk` (Go `executeKeyInput` already does
  down+up in one SendInput). Two modifiers stay invalid.
- S3: `screenErrorText` maps the eight typed codes to `CODE: server message`,
  with fixed Spanish fallbacks; `screenFailure` prints them before its old
  switch.
- S4: `takeScreenshot` defaults to the monitor with the largest overlap with
  the foreground window (primary fallback), accepts `desktop`/`monitor`/`window`
  and rejects conflicts. The Go helper gained screenshot mode `monitor` with a
  pure `SelectBounds` (negative origins included), and `index.mjs` forwards the
  monitor index. The CLI parses `--desktop`/`--monitor <n>`, and the desk prompt
  teaches the new default. The exe rebuild is not a tracked repo step:
  `ensureHelperBuilt` in `lib/screen-helper.mjs` rebuilds with
  `go build -ldflags=-s -w -o idupi-screen.exe .` when any `.go` is newer than
  the exe; `go build` was verified locally.
- S5: `idupi-phone desk ask "<text>"` POSTs `/api/v1/desk/turns` with
  `relayedFrom: "phone"`, long-polls `/turns/{id}?wait=20` for 90 s, prints the
  desk answer, or exactly `Enviado. Sigue en el panel del escritorio.` on
  timeout. It refuses when `IDUPI_DESK_TURN_ID` is set. The desk turn store
  records `origin: "phone"`, `runDeskTurn` passes `relayedFrom`, and
  `buildDeskPrompt` adds the provenance paragraph plus a
  `(relayed from the owner's phone)` line inside `<owner_request>`, while
  quoted notification/message/screen text stays data. The phone prompt lists
  `desk [ask]` and the PC routing rule; the single `Bash(...)` allowlist is
  unchanged.

L3. Verification.

- Commits: 911a248 (PC control core), 0dfe1ff (phone → desk forwarder),
  the docs commit that carries this document.
- Full server suite: `node --test --test-timeout=120000 test/*.test.mjs` ->
  tests 1544, pass 1543, fail 0, skipped 1, duration 14.8 s (log:
  `%TEMP%\opencode\r1-full-suite.log`).
- `test/screen-stream.test.mjs` alone: tests 14, pass 14, fail 0.
- `go test ./...` in `screen-helper`: ok. `go vet ./...` still reports only the
  pre-existing `unsafe.Pointer` warnings in `audio_windows.go` and
  `clipboard_windows.go`; the touched files add none.
- `gofmt` check (LF-normalised copies): clean for the three touched Go files.
