# Desk cell-division transition (P5)

## Objective

Replace the instant panel show/hide with the phone's liquid cell division: the
bubble's water splits into the anchored panel on open and merges back on close,
drawn in a transient click-through layered window over the union of both rects.

Branch: `feat/idupi-desk-cell-division` (worktree
`C:/Users/elmas/AndroidStudioProjects/IDUPI-worktrees/desk-cell-division`).
Scope: `idupi-server/desk-shell` only; `idupi-server/web/**` is untouched.
Delivery: one local feature branch, work-unit commits, no push. Test runner:
`go test ./...` in `idupi-server/desk-shell`.

## Specs

- S1. Owner's words (verbatim): "la burbuja tiene agua, la pincho y la ventana
  con un efecto de que se separa de la burbuja, la ventana se crea con esa agua,
  como cuando una célula se divide; y lo mismo al contrario, como que se unen
  las 2 y queda la burbuja."
- S2. OPEN: the water bulges toward the panel's anchored rect; a neck forms and
  thins (metaball / smooth-union of the circle and a growing rounded-rect SDF,
  smooth-min k tuned); the neck pinches off with a small elastic wobble; the
  detached blob expands into the panel's rounded rect (Win11 corner radius
  ~8 px); the panel window appears exactly under the blob as it fades out. The
  bubble keeps a bit of water (calm -> drained like the phone's drainForOpen)
  and wobbles from the recoil.
- S3. CLOSE: reverse. The panel hides instantly behind a blob in its exact
  rect; the blob shrinks/rounds toward the bubble; a neck reconnects; the water
  merges back and the bubble level rises with a ripple.
- S4. Rendering: transient topmost, layered, click-through window
  (`WS_EX_TRANSPARENT | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW`), covering the
  union of bubble and panel rects on that monitor, updated with
  `UpdateLayeredWindow` (non-NULL `pptSrc`), premultiplied BGRA. Water in the
  theme accent (indigo `#6366F1` default, following the bubble's current state
  colour) with a glass rim highlight and a soft inner gradient like the bubble.
- S5. Timing: ~380 ms open, ~320 ms close, spring-ish ease, target >= 50 fps.
  Raster only the shape bounding box per frame; downscale-then-upscale if
  needed so each frame stays < 8 ms at 125% DPI (benchmarked).
- S6. Skip the animation when Windows client-area animations are off
  (`SPI_GETCLIENTAREAANIMATION`) or on any failure; fall back to today's
  show/hide. Never block the window thread; the panel accepts input as soon as
  it is shown. Works docked (undock first, as today) and on negative-origin
  monitors.
- S7. Pure and testable: shape/SDF maths, timeline/easing, neck-pinch timing,
  bounding-box computation, reduced-motion decision; a benchmark covers the
  per-frame cost.
- S8. Env-gated preview: a frame strip PNG (12 open + 12 close) in a git-ignored
  folder, reviewed critically and tuned until it reads as a cell dividing (not
  a rectangle fade).
- S9. Verification: `go vet ./... && go test ./... && CGO_ENABLED=0 go build -o
  idupi-desk-test.exe .` then delete the exe without launching it. gofmt on LF
  copies. Conventional commits with explicit paths, no AI attribution, README
  updated.

## Tasks

- [x] T1 Pure model: timeline, easing, pinch/merge landmarks, seed/bulb/panel
      interpolation, union bounds, texture scale, reduced-motion decision
      (S2, S3, S5, S7). `celldivision.go`; tests in `celldivision_test.go`.
- [x] T2 Rasterer: metaball SDF, accent water with rim/specular/inner gradient,
      downscale-then-upscale; tests for the neck, pinch gap, final rect, alpha
      fade; preview strip + per-frame benchmark (S2, S3, S4, S5, S8).
- [x] T3 Windows overlay: transient layered click-through window, cached DIB
      surface, ULW with real `pptSrc`, runner goroutine with frame posts,
      client-area-animation gate, failure fallback (S4, S5, S6).
  `celldivision_windows.go`; window tests in `celldivision_windows_test.go`.
- [x] T4 Integration: open/close paths in `app.go`, exact-rect panel reveal in
      `panel.go`, drain at pinch and absorb at merge, busy guard, startup and
      shutdown wiring (S2, S3, S6).
- [x] T5 Docs and checks: README, parity doc, vet/test/build, preview review,
      work-unit commits (S8, S9).

## Log

- L1 (owner request, verbatim): "Your parity work is merged (ea9e739) and
  verified on the real screen (60 px bubble with the mark, half-docked at the
  edge). Next task P5 CELL-DIVISION in the NEW worktree
  C:/Users/elmas/AndroidStudioProjects/IDUPI-worktrees/desk-cell-division
  (branch feat/idupi-desk-cell-division), Go only (idupi-server/desk-shell; do
  not touch idupi-server/web/**).

  Owner's words: "la burbuja tiene agua, la pincho y la ventana con un efecto de
  que se separa de la burbuja, la ventana se crea con esa agua, como cuando una
  célula se divide; y lo mismo al contrario, como que se unen las 2 y queda la
  burbuja."
  Build a liquid split/merge transition between the bubble and the anchored
  panel: OPEN [...] CLOSE [...] Render in a transient topmost, layered,
  click-through [...] window [...] Timing: ~380 ms open, ~320 ms close [...]
  Skip the animation when Windows client-area animations are off [...] Never
  block the window thread [...] Pure parts testable [...] Env-gated preview [...]
  Verify: `cd idupi-server/desk-shell && go vet ./... && go test ./... &&
  CGO_ENABLED=0 go build -o idupi-desk-test.exe .` then delete that exe (do not
  launch a second instance). gofmt on LF copies. Commit (conventional, explicit
  paths, no AI attribution, README updated). Do NOT delegate to other workers
  and do NOT open any desktop app (Android Studio etc.). Report commits, files,
  frame-strip path, benchmark numbers and observed results."
- L2 (exploration): panel and bubble are separate windows; the anchored panel
  rect always contains the bubble centre (bubble clings to the panel's side), so
  the animation bbox is the panel rect plus a margin. The overlay must be
  topmost and click-through; the bubble itself is topmost and interactive.
  `liquidPhysics` already has `drain()`/`absorb()`; the transition will fire
  them at the pinch and merge landmarks instead of at show/hide.
- L3 (implementation): open timeline 40 % pinch / 56 % droplet reaches the panel
  centre / 86 % reveal; the detached droplet travels as a round blob before it
  blooms, because inflating at the pinch point immediately swallowed the bubble
  and erased the split. Close is the reverse (44 % shrink / 60 % droplet back /
  74 % merge / 86 % fade). 16 ms runner, real-elapsed clock, one posted frame at
  a time; the window thread only copies into a cached DIB and calls ULW.
- L4 (defects found and fixed during the preview review):
  1. the frame buffer kept stale pixels outside the new shape (visible as
     stacked rectangles in the strip) — every frame now clears its raster;
  2. smooth-union bridge pixels are outside both individual SDFs, so the neck
     rendered as two loose discs — bridge pixels now take the union alpha;
  3. the separable upscaler indexed the destination wrong (only the first pixel
     of each row was written) — caught by the 2×2 white test;
  4. the liquid target bounced back to calm between the pinch and the reveal —
     a `sealed` flag holds the drained target until the panel is visible, and
     through a close until the merge.
- L5 (evidence): `go vet ./...` clean, `go test ./...` green (new tests cover
  timeline, easing, neck waist/pinch gap, exact panel rect, negative origin,
  bounds, texture budget, accent, premultiplied raster and downscale).
  `BenchmarkRenderCellTexture`: 125 % DPI (615×940) 5.6–6.3 ms/frame, 100 %
  (492×752) 3.4–3.9 ms/frame on the Ryzen 5 5600X, both under the 8 ms budget
  at the 16 ms cadence. Preview strip
  `idupi-server/desk-shell/.previews/cell-division-sheet.png` (12 open + 12
  close) was reviewed and tuned twice; it now reads as a droplet budding off
  the water disc with a thinning waist, a detached drop that blooms into the
  panel, and the exact reverse merge.
- L6 (verification): `CGO_ENABLED=0 go build -o idupi-desk-test.exe .` produced
  a 10,089,984-byte binary, deleted without launching (no second instance).
