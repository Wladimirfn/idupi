# DESK-PARITY — desk bubble matches the phone IDUPI bubble

Branch: `feat/idupi-desk-bubble-phone-parity`. Delivery: local work-unit commits; push/PR is the owner's decision.
Test runner: `go test ./...` in `idupi-server/desk-shell` (Windows, pure-Go rasteriser tests + env-gated previews).

## Specs

S1 — Half size. `bubbleLogicalSize` goes from 120 to 60 (DPI-scaled, `scaleFor`). The sprite
renderer is re-tuned for 60 px (rim width, wave amplitude, micro-bubbles, badge size/position,
hover) so it stays crisp and liquid. State colours are unchanged: indigo ready, amber needs-you,
sky controlling, grey/muted unavailable, fast waves working.

S2 — Logo. Embed a copy of `app/src/main/res/drawable-nodpi/idupi_mark.png` at
`idupi-server/desk-shell/assets/idupi_mark.png` with `go:embed`; decode once; scale with good
filtering (box average for downscale) to the bubble; composite centred over the liquid with
proper premultiplied alpha; mark alpha 0.85 like the phone (`BubbleGlassStyle.MARK_ALPHA`);
readable at 60 px.

S3 — Edge dock. On drag release snap to the nearest vertical edge of the monitor work area.
After 2.5 s idle (no hover, no drag, panel closed) slide 250 ms so only HALF the circle stays
visible (`peekFraction` 0.5): left edge → negative x, right edge → past the work area. Hovering
or clicking undocks (slides back fully visible on the same edge). A pending approval/badge does
not prevent docking, but the badge (and the other corner decorations) must stay on the visible
half. Multi-monitor: use the work area of the monitor containing the bubble (negative X, e.g.
secondary at X=-1920).

S4 — Anchored panel. Port `anchoredPanel`: cling horizontally to the bubble's side, interpolate
vertically so the bubble stays enclosed/adjacent, clamp to the work area with a 12 dp margin.
Place it every time the panel is shown and re-anchor when the bubble moves while the panel is
open. The persisted panel position no longer overrides the anchoring (size may still be reused).

S5 — Keep intact: panel glass/in-shell, panic hotkey, tray, SSE signals, the
UpdateLayeredWindow `ptSrc` fix. Pure logic (dock/undock/snap/anchor/idle decision) lives in
testable functions with Go tests mirroring the Kotlin tests. Renderer tests for 60 px (alpha
coverage, logo pixels present). Regenerate preview PNGs through the env-gated preview test into
`idupi-server/desk-shell/.previews/` (git-excluded) and inspect them. Verify with
`go vet ./... && go test ./... && CGO_ENABLED=0 go build -o idupi-desk-test.exe .`, then delete
that exe. gofmt, conventional commits with explicit paths, no AI attribution, README updated.

## Tasks

T1 [S3,S4] Pure model in `dock.go` (snap, dock/undock x, idle decision, slide easing, anchored
   panel, decoration side) + `dock_test.go` mirroring `BubbleOverlayModelTest.kt`. — done (0e7e677)
T2 [S1,S2] `logo.go` (embed/decode/box-filter mask) + `assets/idupi_mark.png`; renderer re-tune
   and logo compositing in `sprite.go`; 60 px renderer tests; previews. — done (0cc1f9b)
T3 [S1,S3] Windows integration: idle timer, dock/undock animation, snap on release, hover/click
   undock, mirrored decorations, DPI/reflow handling, persisted rect stays undocked. — done (e502971)
T4 [S4] Panel anchoring in `panel.go`/`app.go`; place on every show, re-anchor on bubble move,
   persisted position ignored. — done (e502971)
T5 [S5] Preview regeneration + critical review, README, vet/test/build, commits. — done

## Log

L1 (owner, 2026-12-05, verbatim):
"Task DESK-PARITY (Go, idupi-server/desk-shell). The owner wants the desktop bubble to behave exactly like the phone IDUPI bubble. Reference implementation (read it): app/src/main/java/com/idupi/app/data/phone/bubble/BubbleOverlayModel.kt — `docked(x,size,screenWidth,peekFraction)`, `undocked`, `snapsLeft`, `BubbleDock` (IDLE_BEFORE_DOCK_MILLIS=2500, ANIMATION_MILLIS=250, shouldDock = !dragging && !expanded && idle ≥ 2.5 s) and `anchoredPanel(...)`; the logo is app/src/main/res/drawable-nodpi/idupi_mark.png (drawn on the phone bubble; see PhoneBubbleOverlay.kt usages of R.drawable.idupi_mark), and the glass/liquid look in BubbleGlassStyle.kt / BubbleLiquidFill.kt.
Owner requests (verbatim intent):
1. The bubble is too big: make it HALF the current size (bubbleLogicalSize 120 → 60, DPI-scaled). Re-tune the renderer (rim width, wave amplitude, micro-bubbles, badge size/position, hover) so it still looks crisp and liquid at 60 px; keep the state colours (indigo ready, amber needs-you, sky controlling, grey unavailable, fast waves working).
2. Add the IDUPI logo inside the bubble like the phone: embed idupi_mark.png (go:embed a copy placed in desk-shell, e.g. assets/idupi_mark.png), decode once, scale with good filtering to the bubble, composite centered over the liquid with proper premultiplied alpha; keep it readable at 60 px.
3. Edge dock like the phone: on drag release snap to the nearest vertical edge of the monitor work area; after 2.5 s idle (no hover, no drag, panel closed) slide 250 ms so only HALF of the circle stays visible (peekFraction 0.5) — left edge → negative x, right edge → past the work area; hovering or clicking undocks (slides back fully visible on the same edge); a pending approval/badge does not prevent docking but the badge must stay on the visible half. Multi-monitor: use the work area of the monitor containing the bubble (monitors may have negative X, e.g. secondary at X=-1920).
4. The panel window must open FROM the bubble and follow it, never centered: port `anchoredPanel` (cling horizontally to the bubble's side, interpolate vertically so the bubble stays enclosed/adjacent, clamp to the work area with a margin), place it every time the panel is shown and re-anchor when the bubble is moved while the panel is open. The panel's persisted position should no longer override this anchoring.
Keep everything else intact (panel glass/in-shell, panic hotkey, tray, SSE signals, the UpdateLayeredWindow ptSrc fix). Pure logic (dock/undock/snap/anchor/idle decision) must live in testable functions with Go tests mirroring the Kotlin tests' cases; renderer tests for 60 px (alpha coverage, logo pixels present). Regenerate preview PNGs (env-gated preview test) into a folder inside this worktree, e.g. .previews/ (git-excluded), and look at them critically.
Verify: `cd idupi-server/desk-shell && go vet ./... && go test ./... && CGO_ENABLED=0 go build -o idupi-desk-test.exe .` then delete that exe (do not run a second instance; the owner's is running). gofmt on LF copies. Commit (conventional, explicit paths, no AI attribution; README updated). Report commits, files, decisions, preview paths and observed results."

L2: phone facts extracted for parity: rim dp(1); mark box `size - 2*13dp` inside the 56dp pill, tinted
`markTint` (white at 0.85 on dark); badge 20dp at TOP|END; decorations flip to the visible side
when docked (`badgeGravity`, `suggestionDotGravity`); dock anim 250 ms decelerate, undock spring
overshoot 1.4; expand undocks first; release snaps instantly + snapImpact + scheduleDock.

L3: decisions. No dock fade on the desk: parity with the pixel list was requested, the fade was not
(and a dimmed half-circle would hurt badge visibility). `Logo` is a renderer option so the tiny
tray/panel icon stays clean. Docked decorations mirror by x-fraction (`DockRight`), not by
mirroring the water. Persisted panel rect: X/Y ignored, W/H still seed the panel size.

L4 (verification, 2026-12-05): `go vet ./...` clean; `go test ./...` ok (all package tests,
including the new dock/logo/60 px cases); `CGO_ENABLED=0 go build -o idupi-desk-test.exe .` ok
(exit 0, 9,989,120 bytes) and the exe was deleted without launching a second instance. gofmt run
on the touched files (stored LF; git normalises the worktree CRLF on commit). Benchmarks at the
75 px (125% DPI) sprite: RenderFrame 68 µs/op, 0 allocs. Previews generated with
`IDUPI_SPRITE_PREVIEW=idupi-server/desk-shell/.previews` (git-ignored): 56 PNGs, 60 px and 90 px
frames for every state, `dock-sheet-60px.png`, plus the temporary 5x QA enlargements used for the
visual check. Reviewed: the mark reads at 60 px inside the rim, the water surface/meniscus and
micro-bubbles survive the downscale, the badge keeps its white ring and its digits, and the dock
sheet shows exactly half a circle with the badge on the visible half at both edges. The badge
halo and micro-bubbles were then tightened and the previews regenerated and re-inspected.

L5: commit map. 0e7e677 pure model + tests; 0cc1f9b 60 px sprite + embedded mark + renderer tests
and previews; e502971 Windows snap/dock timer, badge side, panel anchoring; f5d6a59 docs;
b10eaa4 serialize the dock/undock/snap window writes under dock.mu (the panel/instance thread
could otherwise lose an undock to an in-flight slide frame); 4a6c2f1 thinner badge halo and
micro-bubble radius floor for 60 px; 230377a task map update; 50499a2 audit fixes.

L6 (independent audit + recheck): the `subagent` tool was permission-denied, so the verifier ran
through the idu-pi fleet (audit-4, pi/hy4, read-only). It statically PASSed S1–S5 and reported
B1 HIGH (a slide frame could fight a drag), B2 MEDIUM (concurrent panel placement) and B3 LOW
(plain bubbleHWND/bubbleSize on a DPI change), with no deadlock. One correction batch (50499a2)
landed an in-flight undock on press and re-captured the drag origin, added `placeMu` around
`placePanel`, and made bubbleHWND/bubbleSize atomic. The resumed recheck marked B1/B2/B3 RESOLVED
and "no new blockers". Its session had no shell tool, so its probes were static only; my own
final run after 50499a2 was `go vet` clean, `go test -count=1 ./...` ok, and
`CGO_ENABLED=0 go build -o idupi-desk-test.exe .` ok (9,996,288 bytes), exe deleted without
launching it. RDD is clone-local OFF, so no native review was started.
