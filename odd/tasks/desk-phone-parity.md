# Desk ↔ phone parity (bubble, panel, shared settings)

## Objective

Make IDUPI Desk (Windows bubble + panel) look, move and behave like the phone
IDUPI bubble, and share one source of truth for agent selection and theme.

## Problem

Owner feedback 2026-12-05 after the glass panel landed:
- the bubble is too big, has no IDUPI logo, never tucks into the edge;
- the panel opens centered instead of being born from the bubble;
- no "cell division" animation between bubble and panel (water splits into the
  window, and merges back on close);
- the header banner is too large and carries unnecessary copy;
- model / provider / terminal / effort are not visible nor changeable, and are
  not shared with the phone;
- the dark tint made the panel opaque; theme must be the phone's theme;
- the title bar logo is not IDUPI's and sits too low; − and ✕ too;
- animations (including the header waves) look bad.

## Scope

Desk shell (idupi-server/desk-shell, Go), desk web panel
(idupi-server/web/desk), server settings routes (idupi-server/lib), phone app
settings sync (app/, Kotlin) where shared settings require it.

## Constraints

- English artifacts; UI copy neutral Spanish (tú).
- Logs carry outcome kinds and counts only (no names, texts, model prompts).
- Conventional commits, no AI attribution, explicit-path staging, no push.
- Full server suite (`--test-timeout=120000`) fail=0 before merging server code.
- Real-screen verification (BitBlt with CAPTUREBLT) before reporting UI done.

## Tasks

- [ ] P1 Bubble parity: 60 px, IDUPI logo, edge snap + half-tuck after 2.5 s idle,
      panel anchored to the bubble (port `anchoredPanel`). (work-1, running)
- [ ] P2 Shared settings map: phone theme + agent selection storage, server
      endpoints, sync events (read-only mapping, work-3, running).
- [ ] P3 Shared settings: one server-side source of truth for model / provider /
      terminal / effort and theme; GET/PUT + SSE; phone and desk read/write it.
- [ ] P4 Panel visual pass: compact header without the "Tu asistente personal"
      copy, real IDUPI logo centered in the title bar with − / ✕ centered,
      orb with logo, phone theme, translucent glass (replace the opaque tint),
      smooth waves (rAF sine paths, no jumpy CSS loops), agent picker UI.
- [x] P5 Cell-division transition: liquid metaball animation in a transient
      layered window from the bubble to the panel rect on open, and reverse
      merge on close; panel fades in/out in sync. (see
      `odd/tasks/desk-cell-division.md`)
- [ ] P6 Owner bug pass (2.42/2.43 list) and release.

## Acceptance criteria

- Bubble 60 px with logo, tucks half off the edge when idle, undocks on hover.
- Panel always opens adjacent to the bubble and follows it.
- Open/close plays a smooth split/merge liquid animation (≥ 50 fps, ≤ 450 ms).
- Changing model/provider/terminal/effort or theme on phone or desk shows on the
  other within seconds.
- Panel is translucent glass in the phone theme; header compact; title bar
  centered with the IDUPI logo.

## Checks

- `cd idupi-server/desk-shell && go vet ./... && go test ./...`
- `cd idupi-server && node --test --test-timeout=120000 test/*.test.mjs`
- Android unit tests for touched Kotlin (`gradlew testReleaseUnitTest` via the
  build lock) when P3 changes the phone.
- Real screen captures of bubble and panel.

## TDD

Mode: off (no project/session TDD configuration). Ordinary functional checks.

## Progress

- 2026-12-05: document created; P1 and P2 dispatched.
- 2026-12-05: P1 (bubble parity) and P4 (panel visual pass) merged in ea9e739
  and verified on the real screen.
- 2026-12-05: P5 implemented in the `desk-cell-division` worktree: pure
  metaball timeline/raster, transient layered overlay, open/close integration,
  frame strip and benchmark (see `desk-cell-division.md`).

## Next step

Merge P5; P3/P6 remain.
