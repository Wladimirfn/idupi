# Desk terminal dock

Branch: `feat/idupi-desk-terminal-dock`. Route: inline only, explicitly requested by the user. Delivery: conventional work-unit commits; never stage `.brief/**`.
Test runners: `go test ./...` in `idupi-server/desk-shell`; per-file `node --test` full server suite after web changes.

## Specs

- S1: "A layered, non-activating, topmost tool window for the tab (~22x64 logical px, rounded outer corners), positioned flush to the panel's outer edge, moving/hiding with the panel (show only while panel visible; follow drag/resize/re-anchor/maximize; hidden during the cell-division animation until the panel is sealed)."
- S2: "Terminal state: fetch GET /api/v1/pty with the token at panel open and consume the desk stream `snapshot.terminals` + `terminals` events (you already have the stream client for theme/settings). Log kinds/counts only."
- S3: "It shows the aggregate terminal light (crashed #EF4444 > working #F59E0B pulsing softly > finished #22C55E > idle #9CA3AF; hidden or grey dot when no terminals) on themed glass matching the bubble."
- S4: "Click on the tab toggles the drawer: grow the panel LEFTWARDS by 260 logical px (keep its right edge fixed when on the bubble's left side; mirror otherwise; clamp to the work area) and post {type:"drawer",open:true} to the WebView; click again (or web posts {type:"drawer",open:false}) → shrink back and post open:false. Tab stays glued to the new outer edge."
- S5: "Maximize: web posts {type:"maximize"} → toggle maximize to the monitor work area / restore previous rect; keep the tab glued (or hide it while maximized if it would fall off-screen — prefer drawing it inside the left edge in that case)."
- S6: "Tests: pure geometry (tab rect for left/right panels, drawer grow/shrink with clamping on both monitors incl. negative origin, maximize/restore), aggregate state precedence, stream frame parsing. go vet, go test, `CGO_ENABLED=0 go build -o idupi-desk-test.exe .` then delete it (do NOT launch it; the live shell is running)."
- S7: "Also, in idupi-server/web/desk/** remove the remaining filler eyebrows/headings "TU TELÉFONO / Lo que merece tu atención" and "A TU MANERA / Control y tranquilidad" (owner dislikes filler copy), and adjust tests; run the full server suite fail=0 if you touch web."
- S8: "Commit in work units (conventional, explicit paths, no AI attribution); never stage .brief/**. Do NOT delegate, do NOT open desktop apps. Report commits, files, observed results."

## Tasks

- T1 — S2, S3, S6 — inline — DONE — terminal parsing, aggregate precedence, tokenized GET; RED missing model, GREEN focused tests.
- T2 — S1, S4, S5, S6 — inline — DONE — pure tab/drawer/maximize geometry; RED missing geometry, GREEN focused tests.
- T3 — S1-S5 — inline — IN PROGRESS — layered native tab, panel/stream wiring, WebView protocol, documentation.
- T4 — S6-S8 — inline — PENDING — web copy cleanup, focused/full verification, work-unit commits and report.

## Log

- L1 (user request, verbatim): "Your R3 web round 2 is merged (8d2a610, suite 1553/0). Task R4 DESK SHELL (Go, idupi-server/desk-shell/**) in the NEW worktree C:/Users/elmas/AndroidStudioProjects/IDUPI-worktrees/desk-shell-dock (branch feat/idupi-desk-terminal-dock). Read README.md, panel.go, panel_glass.go, app.go, dock.go, dock_windows.go, sprite.go, theme.go, celldivision*.go first and follow their patterns (UpdateLayeredWindow needs a non-NULL pptSrc on this Win11 build; DPI-aware; gofmt on LF).
Owner wants a small tab glued OUTSIDE the panel window on its LEFT edge (the side away from the bubble; mirror when the panel is on the bubble's right), vertically at the chat area height (~upper third of the panel below the header/tabs), like a bookmark sticking out. It shows the aggregate terminal light (crashed #EF4444 > working #F59E0B pulsing softly > finished #22C55E > idle #9CA3AF; hidden or grey dot when no terminals) on themed glass matching the bubble. Implement:
1. A layered, non-activating, topmost tool window for the tab (~22x64 logical px, rounded outer corners), positioned flush to the panel's outer edge, moving/hiding with the panel (show only while panel visible; follow drag/resize/re-anchor/maximize; hidden during the cell-division animation until the panel is sealed).
2. Terminal state: fetch GET /api/v1/pty with the token at panel open and consume the desk stream `snapshot.terminals` + `terminals` events (you already have the stream client for theme/settings). Log kinds/counts only.
3. Click on the tab toggles the drawer: grow the panel LEFTWARDS by 260 logical px (keep its right edge fixed when on the bubble's left side; mirror otherwise; clamp to the work area) and post {type:"drawer",open:true} to the WebView; click again (or web posts {type:"drawer",open:false}) → shrink back and post open:false. Tab stays glued to the new outer edge.
4. Maximize: web posts {type:"maximize"} → toggle maximize to the monitor work area / restore previous rect; keep the tab glued (or hide it while maximized if it would fall off-screen — prefer drawing it inside the left edge in that case).
Tests: pure geometry (tab rect for left/right panels, drawer grow/shrink with clamping on both monitors incl. negative origin, maximize/restore), aggregate state precedence, stream frame parsing. go vet, go test, `CGO_ENABLED=0 go build -o idupi-desk-test.exe .` then delete it (do NOT launch it; the live shell is running). Also, in idupi-server/web/desk/** remove the remaining filler eyebrows/headings "TU TELÉFONO / Lo que merece tu atención" and "A TU MANERA / Control y tranquilidad" (owner dislikes filler copy), and adjust tests; run the full server suite fail=0 if you touch web. Commit in work units (conventional, explicit paths, no AI attribution); never stage .brief/**. Do NOT delegate, do NOT open desktop apps. Report commits, files, observed results."
- T1 started: map confirmed `GET /api/v1/pty` returns `{terminals:[...]}` and desk stream uses the same list in `snapshot` and `terminals` events. Web terminal-state fallback is mirrored where practical without logging content.
- T1+T2 evidence: focused test selection initially failed to compile on undefined terminal model/geometry (expected RED). After `terminal.go` and `terminal_geometry.go`, the same selection passed; `go test ./...` in `idupi-server/desk-shell` passed (`ok idupi-desk 1.135s`). Geometry covers left/right tabs, DPI, inside-edge maximized fallback, drawer clamps on primary and negative-origin monitors, and drawer changes while maximized.
