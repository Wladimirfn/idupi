# Desk panel redesign

## Objective
Make the IDUPI Desk panel look and behave well at every size (420×640, ~900×720, maximized), with the bar of quality set by Gentleman-Programming/gentle-dot's panel, while keeping IDUPI's own identity (hedgehog mark, indigo palette, Spanish copy).

## Problem (owner report 2026-12-06, screenshots in .brief/redesign/)
- Small panel: the four-tab nav wraps to two rows ("Ajustes" orphaned); the hero wave band, "En vivo" chip and big avatar take ~110 px; the floating nav covers the first visible message. Chrome eats ~45% of a 640 px panel.
- Terminal tab: three overlapping implementations of one feature. A native Win32 window (IDUPIDeskTerminalTab) hangs outside the panel edge over other apps; opening it widens the panel window by 260 px for a "Terminales" drawer; in a browser an in-page tab overlaps the messages.
- Maximized: stale ghost frames (old window rects and grid lines) stay painted over the panel; the content floats in an unframed column; the drawer pins to the screen's left edge.

## Reference: what gentle-dot does (cloned and run locally with its fake agent)
- Fixed 420×640 panel plus a full-screen toggle; no side windows.
- One 52 px header: status dot, name, three icon buttons. No hero band, no tab bar.
- Chat is always the main surface; the model chip sits right above the composer.
- Maximized: one centered column (~780 px) with full-height hairline borders.
- We take the principles, not the look: no rose, no pink palette, no copied wording.

## Scope
- Web: idupi-server/web/desk/{index.html,app.css,app.js,ui-state.mjs,icons.mjs} and their tests.
- Shell: idupi-server/desk-shell (terminal tab window, drawer dock geometry, maximize repaint).
- Out of scope: phone app, server APIs, chat behavior.

## Tasks
- [x] D1 (web, design-2; 4851a44, merged a110709) Compact header with icon buttons (Avisos with badge, Proyectos, Terminales, Ajustes) and window controls; sections open as in-panel views with a back control; chat stays the default surface; terminals become an in-panel view; responsive at 420/900/1920 widths; maximized = centered framed column.
- [x] D2 (shell, work-1; ed02c22 + d773535, merged fb9c923; ghost cause: preserved GDI client surface under the translucent page, fixed with WM_ERASEBKGND fill + full RedrawWindow on WM_WINDOWPOSCHANGED) Remove the native terminal tab window and the panel-widening drawer dock; keep maximize/restore; fix the ghost paint after maximize/restore/resize.
- [x] D3 (parent; full suite 1636/0 fail, go test ok, desk rebuilt; live: normal, maximized, terminals view, restore all clean, no window outside the panel; empty terminals card fix in the follow-up commit) Merge, full server suite, Go tests, rebuild desk, verify live at small and maximized sizes with screenshots, commit, report.

- [x] D4 (parent; a71df5c) Owner correction 2026-12-06: they liked the previous design; only the terminal tab implementation was wrong. Web redesign reverted; shell changes kept.
- [ ] D5 (web, design-2, run IDU-20261206214305-design-2-bfm0) Terminal entry point inside the existing layout (pill next to "En vivo"), drawer as an in-panel overlay sheet, edge pill removed, always a way back to chat.
- [ ] D6 (server, work-3, run IDU-20261206214308-work-3-nsu2) Catalog adapters for gemini, qwen and cmdc so desk and phone pickers show their providers and models.
- [ ] D7 (parent) Merge D5+D6, full suite, live check, new APK only if the phone needs a change.

## Acceptance
- At 420×640: one-row header ≤ 56 px, no wrapped nav, no element covering messages, composer + model chip fully visible.
- Maximized: no ghost frames; centered column; nothing pinned to screen edges.
- No window outside the panel rect except the bubble.
- Existing desk tests green; new tests for the view switching and for the shell no longer creating the tab window.

## Checks
- `cd idupi-server && node --test --test-timeout=120000 test/*.test.mjs` (fail=0; screen-* timing flakes rerun alone).
- `cd idupi-server/desk-shell && go test ./...`
- Live screenshots at 420×640 equivalent and maximized.

TDD: off (no project TDD setting); functional checks above. Runner: node --test, go test.

## Progress
- 2026-12-06: diagnosis and reference captured; worktrees feat/desk-redesign-web and feat/desk-redesign-shell created from 9fb57eb.
- 2026-12-06 18:25: D1-D3 done and verified live.
