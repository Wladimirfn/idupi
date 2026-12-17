# Voice Replies on PC, Region-Capture "Ask about this" Button, and Live Assistant Mode — Research Notes

- **Date:** 2026-12-17
- **Mode:** read-only research. Nothing was installed, synced, built, or modified outside this note. The four public repos were cloned **only for inspection** into a scratch folder outside the repository (`C:\Users\elmas\AppData\Local\Temp\opencode\vcl-repos\`) and nothing was pushed, forked, or edited there.
- **IDUPI snapshot inspected:** `c939dce` (2026-12-17 07:51:58 -0300) plus the uncommitted working-tree edits that existed at inspection time (`idupi-server/docs/phone.md`, `lib/desk-agent.mjs`, `lib/opencode-turn.mjs`, `lib/phone-agent.mjs`, and three tests). Line numbers below refer to that working tree.
- **Repos inspected (pinned commits):**
  - `AKS-Labs/CircleToSearch` @ `e78ef73028bcd4f9a53abe74df87c832fcde1beb` (2026-12-03)
  - `muhammadhaseebiqbal-dev/CircleToSearch` @ `a9b2c0c434954f6e27ae31068d20d900ba291a65` (2026-12-05)
  - `jaslrobinson/circle-to-search` @ `a0f543c4df7e46896a6df097163d2bf82fe7dd11` (2025-12-28)
  - `walidboulanouar/freefall` @ `8fc22dd0255aebf05d1aa777dd2920ebdcdd472a` (2026-12-17)

This is engineering research, not legal advice. Licenses were read from each repo's `LICENSE` file and cross-checked against the GitHub API license field on 2026-12-17.

---

## 0. Executive Summary

1. **Phone voice is a self-contained Android-client feature.** IDUPI's phone bubble dictates with `SpeechRecognizer`, speaks answers with `TextToSpeech`, exposes a per-message speaker button, runs a spoken approval loop (`sí` / `no` / `léemelo` / add-something), and re-opens the mic after a question answer. All logic is pure Kotlin reducers in `app/.../data/phone/bubble/`. **The server has no voice stack** — voice is client-side only.
2. **The PC desk has no voice at all.** `idupi-server/web/desk/*` and `idupi-server/desk-shell/*.go` contain zero speech/TTS/mic/audio code (greps returned nothing). "Voice replies on PC like the phone" is therefore a **client feature to build** (TTS + per-message speaker + speech sanitizer + playback policy + a "dictated" origin), not a server feature. Desk turns already cap answers at 1200 chars (prompt asks 600), which is speech-length friendly.
3. **Capture-and-ask is 80% present on PC.** IDUPI already has the desk screenshot endpoint (full screen or window, downscaled PNG, password-manager/UAC/banking blocklist), the attachment upload pipeline with `attachmentIds` on desk turns, and shell auto-retract while the agent is reading the screen. What is missing is only: a **trigger button**, a **frozen-screen region selector/crop**, and a dedicated capture path (the existing screenshot route requires an active desk turn — `409 NO_ACTIVE_TURN` otherwise).
4. **Live mode has a strong reference architecture in `freefall` (MIT):** continuous voice + change-gated screen frames (~1 fps while talking, throttled when idle), a fast decision model for bounded judgments, act/answer while the user is still speaking, spoken replies **off by default** with local TTS, barge-in + spoken "stop" + Esc-twice, and a **Guide mode that never acts**. For League of Legends picks/runes advice, IDUPI should copy the **Guide / advice-only** semantics (screen + voice/text in, short spoken + on-screen advice out, never inject input), not the action-taking parts.
5. **Licenses:** two repos are **GPL-3.0** (`AKS-Labs/CircleToSearch`, `muhammadhaseebiqbal-dev/CircleToSearch`) → **ideas only, do not copy code/assets/strings** into IDUPI (Apache-2.0). Two are **MIT** (`jaslrobinson/circle-to-search`, `walidboulanouar/freefall`) → reuse possible only with the MIT copyright + permission notice, and still no logos/branding/assets or third-party proprietary material.

---

## 1. Part A — IDUPI Today

### 1.1 How the phone voice works (sources and behaviour)

| Piece | Where (phone app) | What it does |
|---|---|---|
| Dictation reducer | `app/src/main/java/com/idupi/app/data/phone/bubble/BubbleVoice.kt` (12–233) | States `Idle / RequestingPermission / Listening(level, partial) / Error`; events `MicTapped(permissionGranted, recognizerAvailable)`, `Level(rmsDb)` (-2…+10 dB mapped to 0..1 bars), `Partial` (streams into the field only, never sends), `Final`, `NoSpeech`, `NetworkError`, `Busy/OtherError`; actions `RequestMicrophonePermission`, `StartRecognizer`, `StopRecognizer`, `LaunchSystemDictation`, `PutText`. Copy: "Escuchando…", "No te escuché, intenta de nuevo", "Sin conexión para el dictado". |
| Fallback dictation sheet | `.../bubble/VoiceInputActivity.kt` (12–79), `VoiceInputContract.kt` (14–76) | Only when RECORD_AUDIO denied or no in-process recognizer: `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` trampoline, prompt "Habla tu pedido"; language `es-CL` online, `es-US` on-device for non-Spain Spanish; result is placed in the field, never sent automatically. |
| Recognizer recovery | `.../bubble/BubbleRecognizerRecovery.kt` | Pure table: on-device locale failures → `RETRY_STANDARD` (destroy on-device recognizer, keep disabled, retry standard recognizer); impossible recognizer → `SYSTEM_SHEET` (or stop loop, leave unsent); otherwise `REPORT`. |
| TTS playback policy | `.../bubble/BubbleVoicePlaybackPolicy.kt` (20–125) | `BubbleTtsMode {IDLE, CONFIRM, ANSWER}`. `sanitizeForSpeech`: markdown link → label, raw URL → "enlace", strips code fences, headings/bullets, `*_~` emphasis, blank lines → ". ", appends final period, caps at 1200 chars at a sentence/space boundary (`MAX_SPOKEN_CHARS`). `planTurnSpeech`: auto-speak **only** when `origin == DICTATED`, **suppressed** while a confirm loop or voice approval is active, only on a phase transition into `DONE` (last message role `ANSWER`) or `FAILED` (`ERROR`). `followUpAfterTts` = DONE && `BubbleVoiceFollowUp.shouldListen`. `toggleMessagePlayback`: tapping the speaker of the message being spoken → `Stop`; any other message → `Speak` its sanitized text. |
| Follow-up mic | `.../bubble/BubbleVoiceFollowUp.kt` (21–37) | `DICTATED` + `DONE` + answer looks like a question (trimmed ends with `?` or contains `¿`) → reopen the microphone after TTS ends so IDUPI never records itself. Typed asks never auto-speak and never reopen the mic. |
| Spoken answer wiring | `app/.../bubble/PhoneBubbleOverlay.kt` (fields 360–391; prompt view 2625–2669; input row 2680–2760; speech 3632–3945; turn output 3947–3999) | One `TextToSpeech` engine, `ttsMode`, `speakingMessageIndex`, `pendingFollowUpAfterTts`, transient ducking audio focus, `speakingMessageButtons` map. `speakPrompt` (approval loop) vs `speakAnswer` (auto after dictation or manual speaker button); `speakAnswer` bails out if a confirm loop or voice approval owns TTS. Voice selection `es-CL` then plain Spanish; `AudioAttributes` = `USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH`; audio focus = `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`; `UtteranceProgressListener.onDone/onError` drives next state; TTS failure falls back immediately (`TtsUnavailable`). Speaker button icons `ic_bubble_speak` / `ic_bubble_stop`, descriptions "Escuchar esta respuesta" / "Detener lectura de la respuesta". |
| Spoken answer/approval classifier | `.../bubble/BubbleVoiceConfirm.kt` | `ConfirmReply = Affirmative / Read / AddWithContent / AddOnly / Cancel / Other`. Accent/case/punctuation-folded **whole-answer** matching ("Sí, envíalo." ≡ "si envialo"); `Cancel` includes "para" only when alone; `Read` includes "léemelo", "qué dice", "repítelo"; `ADD_PREFIXES` extract content after an add verb. Since T23 a final transcript outside a loop is sent straight to the agent (no request read-back); the loop is the approval loop. States: `Idle → Speaking → AwaitingAnswer → (Speaking / Reading / Writing / Idle)`, `AwaitingAnswerRetry`, `AwaitingAddition`. Actions include `ShowPrompt`, `Speak`, `StartRecognizer`, `Send`, `HidePrompt`, `StopTts`, `Approve`, `Reject`, `ReadScreen`, `AppendToCompose`, `PostFallbackNotification`. |
| Approval voice routing | `app/.../data/phone/approval/ApprovalVoiceRouting.kt` | Categories `MESSAGING, MONEY, DESTRUCTIVE, CACHE_CLEAR, UNINSTALL, DATA_WIPE, UNKNOWN`. Voice route only when: an owner turn started on this phone is active, bubble attached, approval pending and unexpired, and the step is messaging (phone-detected), a destructive family from an owner-turn reason, or a shell plan/disable/uninstall. **Money is never voiced** (notification only). Fails closed to the normal notification otherwise. `voiceKind()` picks the spoken sentence kind; `destructiveAction()` picks the verb. |
| Approval voice copy | `.../bubble/BubbleVoiceApproval.kt` | Neutral Latin American Spanish prompts, e.g. `PROMPT_APPENDED` "Listo, agregué eso. ¿Está bien?", "No lo envié.", "No borré nada.", re-ask "No te entendí. Di sí para enviar o no para cancelar."; one unclear answer retries once then falls back to the notification; screen text read aloud is data only and never changes the decision. |
| Server-side turn model | `idupi-server/docs/phone.md` §"Bubble agent turns" (583–868) | `POST /api/v1/phone/agent/turns {text, conversationId?, compactedSummary?, memoryContext?, systemInstruction?}` → `202 {turn}`; `status` queued/running/done/failed/cancelled; answer stored up to 1200 chars (prompt asks 600); `systemInstruction` ≤1200 chars, memory-only; liveness `lastActivityAt`/`activity`; serialized single turn (new one cancels the old); client cancels via `POST …/{id}/cancel`; while a turn runs the panel collapses to its circle and reopens on answer/error/approval/dictated-question; owner-turn approvals are asked in the bubble by voice answer **or** Aprobar/Rechazar buttons. **No TTS/STT fields or endpoints — voice lives entirely on the phone.** |

### 1.2 Phone voice flow, end to end

1. Owner taps **Dictar** → in-bubble `SpeechRecognizer` (asks RECORD_AUDIO once; falls back to the system sheet) streams partials into the field; bars follow RMS.
2. Final transcript outside a loop is **sent straight** as the agent request (T23; no read-back). `requestOrigin = DICTATED` (typed edits flip it to `TYPED`). The panel collapses to the circle while the agent works.
3. Server runs one serialized turn through the phone agent profile.
4. On `DONE`/`FAILED`: if dictated, the answer (or error) is sanitized and **spoken aloud** (≤1200 chars) with a Spanish voice, USAGE_ASSISTANT audio attributes and transient ducking focus; the speaking message shows a **stop square** on its speaker button.
5. Typed requests never auto-speak; **every** assistant answer still has a manual speaker button that plays/stops that exact message (and stops any active dictation first so TTS and mic never overlap).
6. If the answer is a **question back**, the microphone reopens **after TTS finishes** (never during) — hands-free follow-up; the dictated reply is sent straight as the next request.
7. If an approval is voice-eligible during the owner's turn: the bubble shows **and speaks** the prompt, then listens; classifier accepts yes/no/"léemelo"/add-content; **Aprobar/Rechazar buttons always coexist**; one unclear answer is re-asked once, then the normal notification takes over; typing or tapping send cancels the loop; expired/decided-elsewhere events end it; money never enters this path.

### 1.3 The PC desk today — panel, shell, server

| Layer | What exists | Voice? |
|---|---|---|
| Desk web page (`idupi-server/web/desk/index.html`, `app.js`, `app.css`) | Tabs Chat / Avisos / Actualizaciones / Proyectos / Ajustes; composer `<form id="composer">` with project chip, attachment chips, agent chip, `<textarea id="input" placeholder="¿Qué necesitas?">`, send button; "Control del PC" strip with **Detener**; approvals, notifications, terminal drawer, settings. Attachment upload by drag/paste to `POST /api/v1/desk/attachments`. | **None.** No `speechSynthesis`, `SpeechRecognition`, `getUserMedia`, `MediaRecorder`, `Audio(`, mic button, speaker button, or voice vocabulary (grep empty). |
| Desk shell (`idupi-server/desk-shell/`, Go, Win32 layered window + WebView2) | 60 logical-px glass bubble (port of the phone liquid), snap-to-edge, edge-dock (peek 0.5 after 2.5 s), unread badge, status dot, trust bolt; states `bubbleReady / bubbleWorking / bubbleNeedsYou / bubbleControlling / bubbleUnavailable` (+ `Trust`) in `sprite.go` 67–76; hotkeys **Ctrl+Alt+Space** toggle panel and **Ctrl+Alt+Esc** panic stop; tray; file drop uploads; hosts `/desk` in a panel that opens beside the bubble and **auto-retracts during computer sessions** (`retract.go`, `computerActive`), waits 600 ms so the first screenshot excludes the panel. | **None.** No speech/TTS/audio/mic code or listening/speaking state in any `.go` file (grep empty). |
| Desk server (`idupi-server/lib/desk-routes.mjs`, `lib/desk-computer.mjs`, `lib/desk-workspace.mjs`; `docs/desk.md`) | `POST /desk/turns {text, attachmentIds?, projectId?}`, `GET /desk/turns…`, cancel, SSE (`snapshot`, `turn`, `turn_delta`, `turn_finished`, `approval`, `approval_resolved`, `notification`, `notification_removed`, `trust`, `computer`, `settings`, `terminals`), approvals, trust mode, projects, attachments (raw ≤50 MB → `data/desk/attachments/<att-id>-<name>`), computer use. Answers stored with phone caps (1200 chars; prompt asks 600). **No voice endpoints.** | **None.** |

**What the PC lacks for "speaking answers like the phone" (gap list):**

| # | Capability on phone | PC desk today | Needed on PC |
|---|---|---|---|
| 1 | Shared `TextToSpeech` engine, Spanish voice (`es-CL` → Spanish), init/failure fallback | No TTS anywhere | Add TTS in the client: Web Speech `speechSynthesis` in the desk page (works in a browser; **must runtime-probe in WebView2** — voice list and availability are runtime facts), or native Windows TTS (WinRT `SpeechSynthesizer`/SAPI) in the Go shell so it works with the panel closed. Degrade silently to text when unavailable. |
| 2 | `sanitizeForSpeech` (markdown → natural prose, URLs → "enlace", 1200-char cap) | Nothing | Port the same pure policy; test it. |
| 3 | `requestOrigin` (TYPED vs DICTATED) gates auto-speak; typed never auto-speaks | Turn payload has no origin; page cannot tell how text was entered | Add a client-side "dictated" flag; only auto-speak turns whose origin is dictated; all other answers get the manual speaker button. |
| 4 | Per-message speaker button with play/stop state ("Escuchar esta respuesta" / "Detener lectura de la respuesta") | No message-level controls | Add a speaker toggle on each assistant answer; one active utterance; stop on new turn / typing / approval / **Detener** / panic stop. |
| 5 | Audio focus: `USAGE_ASSISTANT`, `CONTENT_TYPE_SPEECH`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, abandoned on done/stop | None | Duck/attenuate on PC TTS start, release on end/cancel; single utterance id so stale callbacks are ignored; never overlap TTS with dictation. |
| 6 | Collision rules: answer speech suppressed while confirm loop or voice approval active; manual playback stops dictation first | None | Same priority: approval speech > answer speech; opening the mic stops TTS; a new answer stops the previous one. |
| 7 | Hands-free follow-up: after TTS ends, reopen mic if answer was a question | None | Optional; only if dictation is available and the panel is focused. |
| 8 | Dictation in bubble (partials, bars, fallback sheet, recovery table, `es-CL`/`es-US`) | No microphone path | Desk page dictation button via Web Speech recognition when available (runtime probe; may need network/OS support), plus a Go-shell **push-to-talk** hotkey later; always keep typing as fallback. |
| 9 | Voice approval loop ("sí/no/léemelo/add", one retry, buttons coexist, money never voiced) | Approval cards are click-only | Later/optional. Do not voice-approve on PC without the phone's routing rules (owner-turn scoping, money never voiced). A confirmation countdown pill (freefall pattern) is a safer intermediate. |
| 10 | Bubble shows listening/speaking state | `bubbleReady/Working/NeedsYou/Controlling/Unavailable` only | Add a visual voice state (listening/speaking ring) if audio lives in the Go shell; if audio lives in the page, at least reflect it in the panel and tray. |

### 1.4 Existing PC building blocks for capture-and-ask

- **Screenshot endpoint:** `POST /api/v1/desk/computer/screenshot { window?, desktop?, monitor? }` — saves a PNG capped at 1280 px on its longest side under `data/desk/computer/`, answers the path, size, screen size and scale; coordinates are **screenshot pixels**. Blocked windows (password managers, Windows Security/UAC, credential dialogs, banking) are refused **before** capture (`docs/desk.md` "Screenshots and privacy"; `desk-computer.mjs` `classifyBlockedWindow`). Screenshots are deleted at turn end unless **Conservar capturas**. **It is a computer action: it requires an active desk turn (`activeTurnContext`; otherwise `409 NO_ACTIVE_TURN`) and the first computer action of a turn parks the "IDUPI quiere usar tu PC" approval unless trust mode is on** (`desk-routes.mjs` ~1598–1685). A standalone capture button therefore needs a dedicated route/capture path that reuses the screen helper and the same blocklist, not this turn-gated route.
- **Attachments:** `POST /api/v1/desk/attachments?name=<file>` (raw body ≤50 MB) → `201 {attachment}`; stored as `data/desk/attachments/<att-id>-<sanitized-name>`; a turn's prompt lists each attachment's absolute path and images are files the model can `Read`; panel uploads dragged/pasted files (50 MB cap; names sanitized; contents/names never logged). Turn requests already accept `attachmentIds`.
- **UI retract:** desk shell retracts the panel when a computer session starts and waits 600 ms before the first screenshot; the bubble is small and at the screen edge (dockable to half-hidden). The phone collapses its panel to the circle while the agent reads the screen.
- **Answer caps:** stored answer 1200 chars (prompt asks 600) — same as phone — so spoken answers already fit the 1200-char speech cap.

---

## 2. Part B — Public Repo Research (read-only)

### 2.0 Overview

| Repo | Snapshot | License | Stack | What it is | Relevance to IDUPI |
|---|---|---|---|---|---|
| `AKS-Labs/CircleToSearch` | `e78ef73` (2026-12-03), ~821★ | **GPL-3.0** (`LICENSE`, 35,823 B) | Android, Kotlin, Jetpack Compose, minSdk 29; vendored `OCR-translation` module & `translator-rs` | Full "Circle to Search" app: circle/loop screen selection, Multi-Search engines + Duck.ai/Brave Leo with custom prompts, offline PP-OCRv5/v6 OCR, offline translation, QR, save/copy/share; many triggers (bubble, status bar, notch, QS tiles, assistant role, accessibility overlay) | UX patterns for capture/selection/privacy confirmation; **ideas only — GPL** |
| `muhammadhaseebiqbal-dev/CircleToSearch` | `a9b2c0c` (2026-12-05) | **GPL-3.0** (`LICENSE`, 35,821 B) | Android, Kotlin, 5 small files; `HiddenApiBypass 4.3` (Apache-2.0) | "Circle to Search Helper": triggers **Google's own** Circle to Search / Lens / Gemini via hidden `IVoiceInteractionManagerService.showSessionFromSession` and deep links; invisible bottom gesture strip, accessibility button, shortcut | Trigger/haptic/settings UX patterns; **ideas only — GPL**, hidden-API trick not portable |
| `jaslrobinson/circle-to-search` | `a0f543c` (2025-12-28), ~22★ | **MIT** (1,077 B, © 2024) | Python 3 + GTK3/Pillow/pytesseract/curl, Linux **Wayland** only; single ~3,247-line script; PKGBUILD + AppImage script | Wayland "Circle to Search": static frozen-screenshot overlay or live layer-shell overlay; freehand/rect/ellipse selection with control points, magnifier, edge-snap; Lens search (imgur upload), Tesseract OCR, live translation via Ollama | Best reference for **region selection UX** (keyboard, control points, magnifier, edge-snap, preview); MIT reuse with notice; avoid its imgur upload |
| `walidboulanouar/freefall` | `8fc22dd` (2026-12-17), ~22.5k★ / ~4k forks | **MIT** (1,099 B, © 2026 Freefall contributors) | Python brain (`src/freefall`), Swift macOS app (`app/`), Rust clients (`clients/`), JSON-Schema protocol (`protocol/`), Windows/Linux preview | Voice + screen agent: push-to-talk, change-gated screen stream, planner + fast decision model, safety gate, Dry-run/Background/Drive/**Guide** modes, **Live mode** (realtime model hears continuously, watches ~1 fps, tools `act/find/check/say/draw/task`) | Best reference for **live assistant mode, voice pipeline, barge-in, local TTS/STT, privacy & safety**; MIT reuse with notice |

GitHub API observations (2026-12-17): `AKS-Labs/CircleToSearch` GPL-3.0; `muhammadhaseebiqbal-dev/CircleToSearch` GPL-3.0; `jaslrobinson/circle-to-search` MIT; `walidboulanouar/freefall` MIT; `parallelcc/MiCTS` (Haseeb's stated inspiration) GPL-3.0; `DavidVentura/offline-translator` GPL-3.0; `sameerasw/essentials` MIT; `LSPosed/AndroidHiddenApiBypass` Apache-2.0.

### 2.1 AKS-Labs/CircleToSearch — GPL-3.0

**What it is.** Full-featured Android Circle-to-Search replacement (`com.akslabs.circletosearch`). README promises: search with Google/Bing/Yandex/TinEye + AI chat (Duck.ai, Brave Leo with custom prompts), **local offline OCR** (PP-OCRv5/PP-OCRv6, 15 scripts, multi-language detection, word-level selection by long-press or line-drawing), offline translation, QR scanning, save/copy/share, "only what you circle gets processed".

**How capture + ask works (UX patterns worth taking):**
- **Trigger diversity:** floating bubble, status-bar overlay (custom segments with gesture → action mapping: double-tap, long-press, swipe up/down/left/right; actions include Circle to Search, Lens, screenshot, flashlight, home/back/recents, split screen, open app, scroll to top/bottom, screen off, auto-rotate, media keys), notch gestures (double-tap / long-press / triple-tap), Quick Settings tiles (Circle to Search, Translate, Screen Translate…), accessibility button, launcher assistant role (`ACTION_ASSIST` + `ASSIST` category, `VOICE_COMMAND`, `VOICE_ASSIST`, `LAUNCH_CONTEXTUAL_SEARCH` via `AssistEntryActivity`), contextual search launcher hook, and a `VoiceInteractionService` to appear in assistant selection.
- **Capture:** `CircleToSearchAccessibilityService` adds a `TYPE_ACCESSIBILITY_OVERLAY` and takes the screen with `AccessibilityService.takeScreenshot(..., TakeScreenshotCallback)` → `ScreenshotResult.hardwareBuffer` → Bitmap (API 30+). The QS tile first collapses the shade through a transparent `TileTriggerActivity`, then triggers the capture.
- **Selection:** full-screen Compose overlay (`CircleToSearchScreen`) over the current app; the owner draws a loop around the target; the app crops (`ImageUtils.cropBitmap(bmp, fitCrop(selectionRect, …))`), shows the result with an action dock (Search / Copy / Share / Save / Translate per strings), OCR word/line regions with smart entities (phone, email, UPI, URL) and QR results with bounds. It also supports camera and gallery as sources via a bottom sheet that deliberately avoids a photo grid so it needs no media permission (system picker + `ACTION_IMAGE_CAPTURE`).
- **Search output:** opens results in an in-app WebView/engine tabs ("Open in browser", copy/share URL); AI chat engines (Duck.ai, Brave Leo) are driven by an injected one-shot script that uses the real site's own UI (hidden file input + composer + send button) so the site uploads with its own tokens — **fail-open**, console-log feedback only (`AIPOST[...]`), never sends the prompt without the image, idempotent stage guard to prevent duplicate uploads; per-engine **custom prompt** ("Sent with the circled image to Duck.ai and Brave Leo").
- **Privacy controls (excellent pattern for IDUPI):** `SearchMethodSelector` offers "Multi-Search | Google Lens" plus two mutually exclusive modes: **"Ask every time"** — a confirm dock before anything is uploaded ("Are you sure you want to search the circled area?" Yes/No) and **"Off"** — visual search disabled, "crop stays on-device and nothing leaves the phone". Search engine switch avoids Google Play Services requirements; onboarding/disclosure dialogs for accessibility; OCR language settings with an honest note that auto-detect can fail.
- **OCR/translation module:** vendored `dev.davidv.translator` sources (package kept, `namespace = "dev.davidv.translator"`, "vendored sources stay frozen") plus a vendored `translator-rs` workspace (its `Cargo.toml` says `license = "MIT"`, with a `LICENSE` file inside).
- **Bubble/trigger config:** `OverlayConfig` stores segments (`width/height/xOffset/yOffset/gestures`), bottom-edge and status-bar configs, and `GestureType`/`ActionType` enums.

**License facts.** Root `LICENSE` is GPL-3.0; 140 source files carry the GPL header "Copyright (C) 2025 AKS-Labs (original author)"; README Credits: [Offline Translator](https://github.com/DavidVentura/offline-translator) (GPL-3.0 per GitHub API) for the integrated module (OCR/translation), [Essentials](https://github.com/sameerasw/essentials) (MIT) for animation utilities, [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) (Apache-2.0) for OCR technology, Material Icons (Apache-2.0).

**What cannot be copied:**
- Any Kotlin/Compose/Rust code, resource XML, strings, drawables, screenshots/icon, docs, or test assets from this repo — GPL-3.0 is strong copyleft; copying it into IDUPI (Apache-2.0) would make the combined work subject to GPL-3.0 obligations (source disclosure/copyleft). Treat the module as GPL-3.0 as a whole.
- The vendored Offline Translator sources and PaddleOCR model assets (check model/weight licenses separately before any reuse).
- Material Icons are Apache-2.0 — reusable only with their license/attribution, not because of this repo.
- **Allowed:** independently re-implement the *ideas* (trigger mapping, "ask every time" confirmation dock, search-method selector, on-device OCR first, crop-only upload, custom prompt per engine, per-message actions). Ideas/behaviour are not copyrightable; expression is.

### 2.2 muhammadhaseebiqbal-dev/CircleToSearch — GPL-3.0

**What it is.** "Circle to Search Helper" (`com.haseeb.circletosearch`): a tiny accessibility-service utility that **summons Google's own Circle to Search** (or Lens / Gemini) instead of implementing a capture overlay itself. Five Kotlin files (`CtsAccessibilityService.kt` ~14.7 KB, `MainActivity.kt` ~14.4 KB, `SearchAction.kt`, `Prefs.kt`, `SearchShortcutActivity.kt`). README acknowledges inspiration from [MiCTS](https://github.com/parallelcc/MiCTS) (GPL-3.0).

**How it triggers (UX patterns worth taking):**
- **Invisible bottom gesture strip:** a `TYPE_ACCESSIBILITY_OVERLAY` view at `Gravity.BOTTOM | CENTER_HORIZONTAL` over the navigation pill; user-selectable touch area (Small 100×20 / Medium 140×24 / Large 180×30 / XL 220×40 dp); default long-press 500 ms (seekbar 300/500/700 ms); slop 14 dp; haptics on activation and trigger with intensity levels (None/Light/Medium/Strong); rebuilds itself when power-saving ends; power-save broadcast receiver.
- **Accessibility button** for 3-button navigation via `AccessibilityButtonController.registerAccessibilityButtonCallback`.
- **Shortcut activity** (`CREATE_SHORTCUT`, "Trigger search") — usable from launchers/Tap, Tap back-tap, etc.
- **Search action chooser:** Circle to Search / Google Lens (Google App `googleapp://lens` or `com.google.ar.lens`), plus Gemini preference.
- **Clear status/instructions:** status card strings ("Active", "Inactive", "Permission required", "Long-press the nav area to trigger", instructions for the Accessibility settings switch and "Allow"); toast `lens_unavailable` when Google apps are missing.
- **Mechanism (for understanding only):** `SearchAction.kt` calls `IVoiceInteractionManagerService.showSessionFromSession(null, bundle, 7, "circle_to_search")` via `HiddenApiBypass` (4.3) with bundle keys `invocation_time_ms` and `omni.entry_point = 1`, replicating what Samsung's launcher sends; API 34+ adds the `"circle_to_search"` source argument. `triggerGoogleGemini()` calls the same path with an empty bundle. It requires Google's app to be installed and a hidden-API bypass; it is not an overlay/capture implementation.

**License facts.** GPL-3.0 (`LICENSE`, 35,821 B). Dependency `org.lsposed.hiddenapibypass:hiddenapibypass:4.3` is Apache-2.0 (LSPosed/AndroidHiddenApiBypass).

**What cannot be copied:**
- GPL-3.0 code.
- The hidden-API reflection path (`showSessionFromSession`, `omni.entry_point`, `HiddenApiBypass`) — non-portable private Android internals tied to Google's app, fragile across OS versions, and useless for IDUPI's own capture flow.
- Google package names/deep links are integration facts of a proprietary app, not reusable assets.
- **Snapshot hygiene (do not copy anything):** the clone ships a committed `keystore/keystore` and `local.properties`; `SearchAction.kt` in this snapshot appears corrupted (its object body is pasted twice). Neither should be imitated; never commit keystores or local paths.
- **Allowed:** ideas — tunable invisible hit-area size/threshold/haptics, multiple invocation entry points, clear status copy, "search action" chooser.

### 2.3 jaslrobinson/circle-to-search — MIT

**What it is.** "Circle to Search — Wayland Edition": a single Python 3 + GTK3 script (~3,247 lines) for Linux Wayland. Draw a selection on the screen, then search with Google Lens or OCR the text. README/FEATURES describe it as of v1.2.0.

**How capture + select works (very reusable interaction patterns):**
- **Two modes:** `--static` (default) — takes a full screenshot, shows the frozen screenshot as the overlay background; works on every Wayland compositor; "screen content is frozen while you draw". `--live` — transparent `gtk-layer-shell` overlay over the live desktop (Hyprland/Sway only; auto-falls back to static; windows may change appearance when the overlay takes focus). Bind either mode to a compositor keyboard shortcut in the README.
- **Selection gestures:** freehand (draw circles/any shape) by default; **Ctrl + drag** = rectangle; **Ctrl+Shift + drag** = ellipse; **Alt + drag** = freehand with **edge-snap** (edge map computed from the screenshot, snap radius 12 px) to trace windows/objects. Drawn as neon glow (purple/pink) with control points in edit mode; interpolated points; `Backspace` undo last point; `Up`/`Down` increase/decrease control points; `Z` toggle zoom/magnifier; `M` mode selector; `Enter` confirm selection or send the whole image when nothing is selected; `Escape` cancel. HiDPI aware. Screenshot tool auto-detection: `grim` (wlroots), `spectacle` (KDE), GNOME Shell D-Bus.
- **After selection:** crop, copy image to clipboard (`wl-copy`), `ImagePreviewDialog` (format/feather transparency controls), then actions: **Search with Google Lens** (uploads crop to **imgur**, then opens Google Lens), **Manual Paste** (opens Lens for paste), **Extract Text** (`pytesseract.image_to_data`, Tesseract block/paragraph/line hierarchy → paragraph grouping, PSM 4) shown in `TextResultDialog`; plus a **live translate** overlay mode: drag regions → OCR boxes → translate via local Ollama (`OllamaTranslator`, translation cache 500, `needs_translation` skips mostly-ASCII text) and draw translations over the overlay; `notify-send` warnings when pytesseract/Ollama missing.
- **Failures/settings:** live mode falls back to static; missing OCR/translation dependencies reported via desktop notifications.

**License facts.** MIT (`LICENSE`, 1,077 B, "Copyright (c) 2024"). No NOTICE file.

**What cannot be copied / cautions:**
- MIT allows reuse with copyright + permission notice; but the implementation depends on Wayland-only tools (`grim`/`spectacle`, `wl-copy`, `gtk-layer-shell`) and GTK — not portable to IDUPI's Windows PC reality; re-implement, don't port.
- **Privacy anti-pattern:** uploading the selection to **imgur** before Lens search is third-party exposure and must not be copied; IDUPI should never send a capture to a host the user did not choose (and its own model path is explicit).
- The Google Lens website flow is external-service integration, not something to vendor.
- Assets (`icon.png`, `icon.svg`, demo gif) — avoid reuse; re-derive icons.
- **Allowed / encouraged:** frozen-screenshot selection (default) with optional live overlay, modifier-key shape modes, control-point editing, magnifier, edge-snap, clipboard copy, image preview before action, "send entire screen" escape hatch, local OCR with line/word bounds, keyboard-first flow.

### 2.4 walidboulanouar/freefall — MIT

**What it is.** "Talk, it clicks." Open-source voice + screen agent for macOS 14+ (Windows MSI and Linux AppImage previews), ~22.5k★ within days of launch. Python brain (`src/freefall`) + Swift app + Rust clients + JSON-Schema protocol (`protocol/freefall-protocol.v1.json`); works with OpenAI/Anthropic/Gemini/OpenRouter/Ollama/LM Studio or local models. It streams the screen and voice, starts acting while you are still talking, and gives quick judgments to a fast decision model.

**Voice pipeline (`src/freefall/audio/`):**
- **VAD** (`vad.py`): energy VAD with adaptive noise floor; `margin_db 12`, `min_db -45`, `start_ms 90`, `hangover_ms 500` (shorter was measured and cut words), `noise_escape_ms 750`, `max_utterance_s 20`; steady fan/hum cannot keep the mic open.
- **Early transcription** (`early.py`, `stt_early auto|on|off`): once the speaker is quiet for `pause_ms`, transcribe what was said so far — if they stopped, that transcript is the answer (cuts release→transcript latency); talking again discards it; `auto` only for local STT.
- **Ongoing partials** (`voice.py`): while speech continues, transcribe every `partial_every_s` (~1 s); a fast decision model answers `intent_complete` ("does this partial already contain a complete, actionable request?"); at `p >= act_threshold` (`on_intent(partial)`) the brain starts acting mid-sentence; the final transcript later corrects course. Other bounded decider questions: is this speech for me, is the step done, is this action risky, is the plan stale. Failure modes distinguish "silence" from "speech heard but not transcribable".
- **STT choices:** hosted (OpenAI/Groq/Gemini/compatible), **`whisper-local`** on a literal loopback `127.0.0.1` server (no redirects, proxy ignored, no key sent), and on-device ONNX models (Parakeet/Canary/Whisper small/turbo via `onnx-asr`, pinned revisions + SHA-256). `stt_language` (e.g. `es`) guides short-clip recognition; Live mode detects language itself and is **refused while local STT is on** (because Live streams the mic).
- **Spoken replies:** off by default. Settings > Voice **"Speak replies"** reads every reply aloud as it arrives using local TTS (no key, no network); optional OpenAI voice; talk shortcut or Esc stops it at once. Full-duplex Live voice is opt-in; talking over the agent (**barge-in**) stops its voice and running actions; a spoken `"stop"` refuses actions until the user asks again; agent voice PCM 24 kHz mono with playback slack ~1 s.

**Live mode (preview) (`src/freefall/live/agent.py`):**
- One realtime multimodal model stays connected (`gemini-live:*` default, `openai-realtime:*`; Qwen experimental; `fake:fixture` for tests). It **hears continuously**, **sees the screen as it changes** (~1 frame/s while the user talks/agent acts; one frame per `idle_gap_s` = 3 s when idle; **change-gated** frames; newest frame is the current screen), and acts through tool calls while the user is still speaking.
- Tools: `act` (≤12 command lines, targets by `@"description"` or a find ref, never pixel coordinates; "act as soon as the request is clear, even mid-sentence"), `find` (accessibility tree first, grounding model fallback), `check` (fast yes/no verifier on the current screen — "is this done?"), `say` (short on-screen message), `draw` (circle / step / label / arrow / **answer card**, fade, Esc clears; never acts), `task` (delegate long work to the planner while you keep talking, add/status/stop).
- Frame pacing: "fast" = 1/max_fps while busy; idle slows to ≥3 s; changed frames come faster for 2 s after an action; keepalive frames for idle timers.
- Same safety gate, modes and Esc-twice as the rest of Freefall; raw coordinates only accepted near something `find` returned; one action at a time; stop cancels cleanly; late disconnect does not error a new session.
- Privacy: while Live is on, voice + whole screen go to the Live model; **Private mode** binds to one app (pid + start time), masks everything else out of frames, fails closed; password fields blacked out/never read; the app names the setting that keeps Live off (local STT switch).

**Modes, companion & safety UX (copy these):**
- **Four modes:** **Dry-run** (plans, posts nothing; shows where it would act), **Background** (acts inside the target app via Accessibility/input, pointer never moves; user keeps working), **Drive** (real mouse/keyboard, opt-in; moving the pointer/typing takes over and releases keys), **Guide** (answers "how do I…?" out loud, flies the companion to the spot with label and can circle/highlight/arrow — **never clicks or types; the client refuses acting commands in this mode**). This Guide concept is exactly the shape for "live advice that never touches the game".
- **Companion states:** Idle (follows cursor), Listening (rings follow voice), Thinking (shimmer), Working (flies, trail), Paused (amber, still), Error (shakes once + plain message), Done (landed and verified).
- **Confirmation pill:** "Press Search in 30 seconds" with **Cancel / Now** and a countdown; paused companion waits on the target; the confirmation can never approve itself; keys typed before a confirmation opens never answer it.
- **Stop:** **Esc twice within one second** stops everything (held keys released); `--live` refuses to start if it cannot listen for it; spoken stop; user input wins in Drive/Dry-run; pointer tolerance setting for assistive pointers.
- **Privacy/consent:** first-run screen names every hosted service that receives screen/voice/text and what goes where; choice remembered in `~/.freefall/client-consent.json`; menu bar shows "Screen → OpenAI" while connected and "Shared with OpenAI when you ask" while idle; no telemetry; keys in Keychain/env only; provider errors scrubbed; MCP over loopback with bearer token; loopback-only brain unless opted in.
- **Speed tactics:** commands dispatched line-by-line while the model is still writing; risk checks overlap streaming; quick judgments on a decision model; **instant commands with no model** ("scroll down", "next tab", "zoom in", "type hello", "open Safari", "again"/"a little more"; English + Spanish) through the same safety gate; continuous screen instead of screenshot-per-turn.
- **Routines (protocol README):** after a successful planner task, the last task update may carry a `routine` candidate — **offer it for review before saving**; only named roles/steps (no coordinates/values/raw typing); user says `run <name>` in the same target app; every risky step asks again on replay; explicit Run button rejects a missing routine.
- **Robustness:** streamed action runs once even on reconnect; "click changed nothing" feeds back so the task is not marked done; replies cut off at model length limit never run a half-written last line; a step rejected by the safety check stops the rest of that reply; duplicate element numbers refused.

**License facts.** MIT (`LICENSE`, 1,099 B, "Copyright (c) 2026 Freefall contributors"). Optional pointer lane talks to Dexter-1 0.8B by Steelman Labs (model + server Apache-2.0, not bundled); whisper.cpp (MIT, user installs); on-device STT models carry their own licenses.

**What cannot be copied:**
- Freefall's **name, logo, images/GIFs, website copy, comparison/marketing claims** (MIT does not grant trademark/brand rights).
- Third-party models/tools/APIs on their own terms (Dexter, whisper.cpp, provider ToS, model licenses).
- Their docs' comparative claims about other products (marketing, not facts).
- Note: Live mode is explicitly **preview**; OpenAI Realtime backend had not been run against the live API at this snapshot; Windows/Linux are previews. Don't copy claims of reliability that aren't established.
- **Allowed with notice:** code reuse under MIT requires including the copyright notice + permission notice; independently reimplementing its patterns is unrestricted. Good candidates: decision-model gating of partial transcripts, VAD hangover + early transcription, "speak replies off by default + local TTS + stop key", barge-in/stop-word, Guide-mode refusal, private-mode binding, consent screen naming providers, change-gated frame pacing, countdown confirmation pill, companion state vocabulary, answer card, routine review-before-save.

### 2.5 License compatibility matrix for IDUPI (Apache-2.0; `LICENSE` + `NOTICE`, © 2026 Wladimirfn)

| Source | License | Copy code into IDUPI? | If referenced/reused | Never copy |
|---|---|---|---|---|
| AKS-Labs/CircleToSearch | GPL-3.0 | **No** (copyleft; would obligate GPL-3.0 distribution/source for the combined work) | Re-implement UX ideas clean-room from observed behaviour; cite inspiration in notes only | Code, strings, resources, screenshots/icon, vendored translator module, OCR models |
| muhammadhaseebiqbal-dev/CircleToSearch | GPL-3.0 | **No** | Re-implement the trigger/haptic/settings ideas | Code, hidden-API reflection path, Google deep links, committed keystore/local.properties |
| jaslrobinson/circle-to-search | MIT | Yes, with MIT notice (copyright + permission text) in `NOTICE`/file header | Prefer reimplementation (Python GTK/Wayland isn't portable); reuse algorithms/ideas freely | imgur auto-upload flow; icon/gif assets without checking; bundled tool binaries |
| walidboulanouar/freefall | MIT | Yes, with MIT notice | Prefer reimplementation in IDUPI stack; reuse architecture/idea patterns | Brand, logos, images/gifs, marketing copy, bundled/third-party models |

House rule for IDUPI: **default to "patterns, not code"**; if an MIT snippet is actually copied, add attribution (copyright holder + MIT text) to `NOTICE`; never copy GPL-3.0 code or text into the repo; never commit keystores/keys.

---

## 3. Part C — Extracted UX Patterns

### 3.1 A "capture a screen region and ask the agent about it" button

Synthesised from AKS-Labs (AKS), Haseeb, jaslrobinson (JLR), freefall (FF), and IDUPI's existing PC building blocks.

**A. Trigger and placement**
- Dedicated **chat/capture icon** on the desk bubble and panel composer (mirrors the phone bubble's Dictar/attach actions). One click starts capture; Esc cancels.
- Add a **global hotkey** in the Go shell alongside Ctrl+Alt+Space / Ctrl+Alt+Esc (e.g. a configurable "preguntar sobre la pantalla" hotkey) — JLR binds to a compositor shortcut; FF uses ^Space from any app; AKS offers bubble/QS/notch/status-bar/assistant triggers; Haseeb adds gesture strip + accessibility button + shortcut. Offer 2–3 entry points, not ten.
- Settings toggle to enable/disable the hotkey and bubble icon; show the shortcut in the tooltip/onboarding.

**B. Pre-capture: hide the assistant UI, respect blockers**
- Retract/hide the panel and bubble-icon overlay **before** grabbing the frame (IDUPI phone collapses the panel to the circle; desk-shell retracts on `computer` SSE and waits 600 ms; JLR live overlay becomes transparent before capture).
- Use the same **blocked-window rules** IDUPI already enforces for computer screenshots (password managers, UAC/Windows Security, credential dialogs, banking): refuse and explain "No puedo capturar esta ventana" before any bytes leave.
- Multi-monitor: capture the monitor under the cursor or the active window; IDUPI's screenshot already reports monitor/size/scale; remember last used monitor (FF is Retina/multi-display aware, JLR HiDPI-aware).
- Because the existing `/desk/computer/screenshot` route needs an active desk turn and parks a session-grant approval, add a **dedicated capture path** (new route reusing the screen-helper capture + blocklist) or a capture-only turn mode; do not bypass the safety gate.

**C. Selection: freeze the screen, then let the user draw**
- **Recommended default = frozen full-screen screenshot** (JLR static mode: "most reliable option", works everywhere; screen can't move under the selection). Only add a "live" overlay (JLR `--live`) later if needed — on Windows, a borderless top-most full-screen window showing the captured bitmap works without compositor-specific features.
- Selection affordances (best of JLR + AKS):
  - drag **rectangle** by default (the most common ask-about-this shape);
  - optional **freehand loop / ellipse** (JLR: Ctrl/Ctrl+Shift modifiers; AKS: draw a loop around the target);
  - **editable control points** after drawing (JLR Up/Down, Backspace undo last point);
  - **magnifier/zoom toggle** (`Z`) for pixel-precise edges;
  - **edge-snap** to detected boundaries for windows/objects (JLR Alt+drag; 12 px radius) — optional nicety;
  - **Enter** confirm selection, **Esc** cancel, **Enter with no selection = whole screen** (JLR "send entire image") as explicit fallback;
  - dim everything outside the selection, show the pixel size, use the IDUPI liquid/accent visual language (AKS neon glow / JLR purple-pink glow are just style references).
- Implementation note: an overlay over a *static bitmap* (not the live desktop) means no compositor tricks, no flicker, no `SETWINDOWPOS` races; on Windows it can be a frameless top-most WPF/WinForms/Win32 window or a WebView2 page on top of the screen.

**D. Preview + confirmation before anything is sent (privacy gate)**
- Show the **crop thumbnail** and the question together before dispatch. This is the pattern behind AKS's **"Ask every time"** confirm dock ("Are you sure you want to search the circled area?" Yes/No) and JLR's `ImagePreviewDialog` (format/feather, then action buttons).
- In IDUPI: selecting a region should **attach the crop to the composer** (chip like an attachment) and prefill a prompt, not silently send. The user can edit the question or pick a quick prompt chip: "¿Qué es esto?", "¿Qué dice?", "Explícalo", "¿Qué me recomiendas aquí?" (AKS lets users save a custom prompt per AI engine).
- Upload the **crop only**, never the full screenshot (AKS: "only what you circle gets processed"). IDUPI's attachment route accepts raw uploads (≤50 MB); optionally downscale crops to the same ≤1280 px model-side cap.
- Reuse `POST /api/v1/desk/attachments?name=<file>` then `POST /api/v1/desk/turns { text, attachmentIds: [id] }` — **no new turn schema needed**. Keep the attachment name generic ("region.png"), never log contents/names.
- If the capture is sent to a hosted model, the existing consent/trust posture applies; with a local model nothing leaves the machine — say so like FF's "what leaves your computer".

**E. Ask + answer loop**
- The agent reads the attachment (IDUPI's desk prompt already lists each attachment path; images are files the model can Read) and answers in chat.
- Answer actions: **speak** it (voice replies), copy text, re-ask about another region, and "show original" to see the crop next to the answer (AKS copy/share/save; FF `say` + answer card).
- If OCR is useful locally, run on-device text extraction first (AKS PP-OCR; JLR Tesseract) to show editable text/word selection or to send text instead of an image (cheaper and privacy-friendlier). Not required for v1 if the model can read the image.
- Phone-style follow-up: keep the crop in context for follow-ups ("y ¿para qué sirve?", "tradúcelo") without recapturing.
- After a question about the screen, the bubble can show a small "asking about your screen" state (like the phone's working circle; desk shell `bubbleWorking`/`bubbleControlling` already exist — consider a dedicated "reading screen" ring).

**F. Failure, feedback, accessibility**
- Clear messages for: no permission to capture, blocked window, capture failed, region too small (< ~8 px), upload failed, model error — with a retry path (AKS toast strings are good tone references; Haseeb's `lens_unavailable` is the fallback model).
- Haptic/visual trigger feedback (Haseeb vibration on trigger; AKS bubble animations; IDUPI's liquid splash).
- Keyboard-first: hotkey to open, Enter/Esc, arrow nudging of selection; focus trap and aria labels on overlay and thumbnail chip.
- Never capture the assistant's own panel/bubble (see B); never auto-send; never upload to a third party the user didn't pick (JLR's imgur upload is the anti-pattern).

### 3.2 A "live assistant" mode for real-time advice (e.g. League of Legends picks/runes) by voice or text

Synthesised mainly from `freefall` (Live mode, Guide mode, voice pipeline, privacy/consent), with AKS's OCR/overlay ideas for on-screen advice.

**A. Product shape**
- Opt-in session, clearly started/stopped — separate from normal desk turns: a **"Live" / "Copiloto"** toggle on the desk bubble/panel (FF: "Live" in the popover; Live is separate from `--live` dry-run flag).
- **Advice-only = Guide semantics:** FF's Guide mode "answers out loud, flies the companion to the spot … never clicks or types: the app refuses every acting command in this mode." For LoL picks/runes IDUPI should be the same: it sees the screen and talks/answers, it never sends keyboard/mouse input to the game. This also avoids anti-cheat/input-injection concerns; the assistant is a second screen-aware coach, not a bot.
- Input channels: **push-to-talk hotkey** (hold to speak, release to send — FF ^Space) and/or **continuous listening** toggle; **text box** in the panel for typed questions; optional hotkey that captures a region and asks inside the live session (C.1 reused).
- Output channels: **short spoken reply** (local TTS, stop key) + **on-screen answer card** (FF `draw answer "…"`; FF keeps spoken replies to a few words and never reads coordinates). Always show captions/text for silent use and noisy rooms.

**B. Inputs and cadence (what makes it feel live)**
- **Screen sampling, change-gated:** capture the game window (Private-mode style: one app, other windows masked) at about **1 frame/s while the user is speaking or the agent is answering**, dropping to a much slower keepalive when idle (FF: `idle_gap_s` 3 s; faster frames for 2 s after an action; keepalive to hold idle timers). Only send frames that changed (FF change-gate) and always tell the model "the newest frame is the current screen".
- **Voice:** if using a realtime duplex model (Gemini Live / OpenAI Realtime), it hears and sees continuously; if using IDUPI's staged pipeline, reuse FF's tricks: VAD with ~500 ms hangover and noise escape; partial transcripts every ~1 s checked by a fast decision/`intent_complete` model so advice can begin before the user finishes the sentence; early STT in the end-of-speech pause; final transcript corrects it.
- **Context:** keep a compact rolling context of the game state the model inferred (champion, role, enemy picks, level, shop open, champion select timer) instead of resending long history; refresh with new frames; for LoL, a small prompt header with patch/season caveat and "advise only, say when unsure" (FF keeps `LIVE_PROMPT` short and imperative; `check` verifier asks a fast yes/no about the screen to confirm before claiming).
- **Fast vs slow reasoning:** a bounded decision model for "is the user asking me / is the request complete / is this risky / what screen is this"; the bigger model (or realtime model) only for the actual advice (FF: "hands quick judgments to a fast decision model so the big model only plans").

**C. Latency and turn-taking**
- Start answering as soon as intent is complete (FF acts mid-sentence at p ≥ 0.7; for advice, same with answers).
- Keep answers short and speech-friendly (FF: "Keep spoken replies to a few words and never read out coordinates"; answer card holds details).
- **Barge-in:** if the user talks over the assistant, stop the TTS and any in-flight advice (FF full-duplex: "talk over it and its voice and running actions stop"); the user's interruption becomes the new request.
- **Stop controls:** spoken "stop" word (FF `HEARD_STOP`: "refused: the user said stop; nothing runs until they ask again"), Esc twice to kill everything, always-visible Stop button; releasing push-to-talk ends that ask. A session timer / idle auto-stop protects cost (realtime providers bill per minute; FF notes Google's free tier allows 5 duplex sessions/day).
- **Confirmation** is for actions only (IDUPI may later add actions; if so copy FF's countdown pill with Cancel/Now, one confirmation at a time, never self-approved). For advice, no confirmation needed.

**D. Voice output & audio behavior (phone parity)**
- **"Speak replies" off/on setting, default off** for live advice? FF defaults spoken replies off (answers written on screen): "Turn on Speak replies (Settings > Voice) and every reply is spoken as it arrives, on your Mac with no key and no network." IDUPI phone auto-speaks answers to *dictated* requests; PC can mirror that: push-to-talk/voice-origin asks get spoken answers, typed asks don't unless "Speak replies" is on or the per-message speaker is tapped.
- Use the phone's speech policy on PC: sanitize markdown/URLs, cap length, one utterance at a time, duck other audio, stop on new question/stop key/open mic, don't speak while the mic is recording (FF handles playback slack; phone waits for TTS `onDone` before reopening the mic).
- Local TTS preferred (no key/network; FF on-device TTS; phone's `TextToSpeech`); hosted voice optional.
- If using a realtime model's own voice (FF Live streams model audio PCM 24 kHz), still keep a **text fallback**: transcripts shown in the panel; the model may be wrong on audio.

**E. Safety, privacy, and trust (copy freefall's posture)**
- **Explicit opt-in consent screen** naming exactly where screen/voice/text go (FF: "Freefall sends your screen, your voice and the text of the app you are using to <provider>, while it is running."), remembered per service set; menubar-style indicator while listening/watching (FF: "Screen → OpenAI" / "Shared with OpenAI when you ask").
- **Private mode = one app only:** bind to the game window/process; mask other windows; fail closed if the window is missing or pid reused (FF); password/UAC/banking windows never captured (IDUPI blocklist).
- **Mic discipline:** open only while push-to-talk is held or Live is on; show Listening only while the mic is really open (FF v0.3.0 fix); if local-only STT is selected, refuse/disable Live (FF refuses because Live streams mic).
- No telemetry; keys in OS keychain/env; scrub provider errors; logs carry only opaque ids/counters, never prompts, screen text or audio.
- **Game-specific caution:** advice-only, no input injection, no automation; mention that the game's own terms and anti-cheat policies are the user's responsibility. Don't promise patch-perfect facts; tell the model to say when the screen/context is unclear or the patch version is unknown.

**F. Session UI states**
- Reuse FF's companion vocabulary on the desk bubble: Idle, **Listening** (rings follow voice), Thinking, **Speaking**, Paused, Error (plain message naming the missing permission/setting), Done. IDUPI's desk bubble already has a liquid orb with ready/working/needs-you/controlling/unavailable — add listening/speaking color/wave states driven by the client.
- Settings: "Live mode" toggle, push-to-talk shortcut, "Speak replies", voice/language (`--stt-language` equivalent: `es`), private-mode target app, provider/model, idle timeout/cost cap.
- Onboarding: a safe "try it first" dry-run (FF's "See it work first" scroll-down with no model/key) → for IDUPI a canned "ask about the current window" demo before any provider is connected.

**G. Two viable architectures for IDUPI**

| | Realtime duplex model (FF Live path) | Staged pipeline (FF push-to-talk path; IDUPI phone-like) |
|---|---|---|
| How | One WebSocket session to a realtime model (Gemini Live / OpenAI Realtime) receiving mic audio + ~1 fps frames; returns audio + transcripts + tool calls | STT (local whisper/on-device or cloud) → intent/decision model → advice model with newest frame + short context → TTS (local) + text |
| Latency | Lowest; hears mid-sentence; natural barge-in (opt-in full duplex) | ~1–2 s+ (FF measured model TTFT ~1.2 s median + STT); early transcription/partials close the gap |
| Privacy | Voice + screen continuously streamed to provider while Live is on | Audio can stay local (whisper-local/on-device); only a screenshot + question go to the model; easier audit |
| Cost/ops | Per-minute billing, session limits; preview maturity | Per-request; fits IDUPI's existing turn/serialization model and local models; simpler consent story |
| Recommendation | Use if IDUPI wants a "live coach" feel and accepts provider streaming | **Start here for LoL advice**: push-to-talk + latest game frame + local TTS; add continuous listening/realtime later behind the same "Guide" safety model |

---

## 4. Suggested next steps (not implemented — research only)

1. **PC voice parity (small, client-only):** port `sanitizeForSpeech` + playback policy to the desk page; add per-message speaker button + TTS (Web Speech with runtime probe, or Go-shell WinRT TTS); add a client-side `dictated` flag so dictated asks auto-speak; apply phone collision rules (approval/confirm > answer; mic open stops TTS; one utterance at a time). Add a `deskBubble` speaking state if audio lives in the shell.
2. **PC dictation:** mic button in desk composer using Web Speech recognition if available (probe at runtime), plus optional Go-shell push-to-talk hotkey; always fall back to typing; language `es-CL`→Spanish.
3. **Capture button:** new bubble/panel icon + hotkey → hide panel → capture via a dedicated route reusing `screen-helper` + blocklist → frozen-screenshot region overlay (rectangle default, hand-drawn/ellipse optional, Enter/Esc, magnifier) → crop → upload via existing attachments → prefill composer with crop chip + quick prompts → turn with `attachmentIds`. Reuse `data/desk/attachments/` and the 1200-char answer cap; delete temp capture after upload unless the user keeps it.
4. **Live advice (Guide) mode:** opt-in "Live" toggle on the desk page/shell; screen changed-gated frames (~1 fps while active, slower idle) of the game window only; push-to-talk (or continuous) voice + typed ask; short spoken answers + answer card; Refuse any input injection; consent screen naming providers; Stop keys; idle/cost cap. Start staged (local STT + screenshot+question model + local TTS), evaluate realtime providers later.
5. **Tests:** pure-function tests for sanitizer/playback policy/selection geometry (mirroring phone's reducer tests); e2e for capture→attachment→turn; manual smoke for TTS voices on Windows targets.

---

## 5. Verification log & caveats

**Verified in IDUPI working tree (`c939dce` + uncommitted edits):**
- Voice files and line references listed in §1.1 (read directly).
- Grep over `idupi-server/web/desk/*` and `idupi-server/desk-shell/*.go` for `speechSynthesis|SpeechRecognition|getUserMedia|MediaRecorder|Audio(|voice|speak|microphone|audio|voz|hablar|escuch|dictat|tts|stt` → no functional hits (only unrelated `addEventListener("scroll"…)`/`listen` false positives in JS).
- `idupi-server/docs/desk.md`, `docs/phone.md`, `desk-shell/README.md`; `desk-routes.mjs` computer block (~1598–1685) showing `activeTurnContext` requirement + `NO_ACTIVE_TURN`; `sprite.go` 67–76 bubble states; `retract.go` computer auto-retract.
- `desk/computer/screenshot` params `{window, desktop, monitor}` from the route body.

**Verified in repos (pinned commits above):** licenses/LICENSE files, READMEs, manifests, gradle/build files, key source files (`CircleToSearchAccessibilityService.kt`, `OverlayActivity.kt`, `SearchMethodSelector.kt`, `AiChatUploader.kt`, `OverlayConfig.kt`; Haseeb's `SearchAction.kt`, `CtsAccessibilityService.kt`, build/manifest; `circle-to-search.py` function map + README/FEATURES; freefall README, `docs/llms.txt`, release notes v0.3.0, `live/agent.py`, `audio/{voice,early,vad,local_speech}.py`, `config.py`, `protocol/README.md`, `safety/` file list).

**Not verified (open items before building):**
- WebView2 vs plain browser support/quality for Web Speech `speechSynthesis`/`SpeechRecognition` on this Windows machine (needs a runtime probe; voices depend on OS voices; recognition may require network).
- Whether a standalone capture route can call the existing screen-helper directly without a desk turn, or must reuse its capture functions with new auth/limits — not traced to the helper boundary.
- LoL/patch data, game capture behavior (fullscreen exclusive vs borderless, DRM/anti-cheat interactions) and Riot ToS implications — not tested; product/legal check needed before shipping a game-facing live mode.
- freefall Live mode real-model behavior (marked preview; OpenAI Realtime untested by its authors at this commit; Windows/Linux preview).
- Licenses were read as text; this is not legal advice — confirm with the project's counsel before reusing MIT snippets or anything from the GPL repos.
- Scratch clones remain in `C:\Users\elmas\AppData\Local\Temp\opencode\vcl-repos\` and can be deleted; nothing was copied from them into the repository.
