# Live Conversation and Capture, Round 2

- **Date:** 2026-12-17
- **Mode:** read-only research plus the two small implementations noted at the end. Repos inspected at the pinned commits already recorded in `voice_capture_live.md`; no code was copied from them.
- **Question:** should the desk auto-send when the owner stops talking, what should happen after ~5 s of silence, and how should capture use the real screen windows instead of a small rectangle?

---

## 1. What real Live products do

### Gemini Live API

- Automatic voice activity detection is the default. `silenceDurationMs` is "how long the server waits through silence before ending a speech turn". The documented guidance recommends **500–800 ms**; the Firebase summary lists a default of about **800 ms**; the forum answer gives **2000 ms as the maximum**.
- Barge-in is the default (`activityHandling = START_OF_ACTIVITY_INTERRUPTS`): start of user speech cancels the model's current response and discards pending tool calls.
- There is **no 5-second rule** for sending a turn. If the microphone stream pauses for more than a second, the client sends `audioStreamEnd` to flush cached audio; the session itself stays open.
- Sources: <https://ai.google.dev/gemini-api/docs/live-api/capabilities>, <https://firebase.google.com/docs/ai-logic/live-api/configuration?api=dev>, <https://discuss.ai.google.dev/t/live-api-realtime-audio/172306>

### OpenAI Realtime API

- `server_vad` defaults: `silence_duration_ms` **500**, `prefix_padding_ms` **300**, `threshold` 0.5. `semantic_vad` instead estimates whether the sentence is finished, with `eagerness` low/medium/high and maximum waits of **8 / 4 / 2 s**.
- `interrupt_response` defaults to true: speech starts, the ongoing response is cancelled and the unplayed audio is truncated.
- The only real 5-second feature is `idle_timeout_ms` (**min 5000, max 30000**), and it exists for phone-call-like pauses: after the last response audio finishes, a long pause triggers a model response that nudges the user to continue. It is **not** an endpoint and it never sends the user's silence as a request.
- Sources: <https://developers.openai.com/api/docs/guides/realtime-vad>, <https://developers.openai.com/api/reference/resources/realtime>, <https://developers.openai.com/api/reference/resources/realtime/subresources/calls/methods/accept>

### Freefall (MIT, local clone, pinned commit)

- Energy VAD in `src/freefall/audio/vad.py`: `hangover_ms = 500` (a shorter hangover was measured and cut words), `start_ms = 90`, `noise_escape_ms = 750`, `max_utterance_s = 20`.
- Live client-side end of speech in `src/freefall/config.py`: `live_silence_ms = 300`.
- Barge-in stops the voice and the running actions; spoken "stop" refuses actions until asked again; Esc twice kills everything.

### Conclusion for IDUPI

**Yes, auto-send at the end of the utterance is the right behaviour**, and it is what all three references do. But the endpoint is the end-of-speech detector (300–800 ms), not five seconds. Five seconds is only an idle timeout in one product, used to nudge a phone caller; it must never turn silence into a turn. After the answer, the correct move is to reopen the microphone and wait; an empty phrase is never sent.

## 2. What the desk can honestly do (implemented)

`web/desk/live.mjs` is a pure reducer; `app.js` wires it:

- The mic/live button starts the loop. A **final** transcript is sent once; partials never are.
- The answer is spoken, and only when the utterance ends naturally does the microphone reopen. The recognizer is never open while the TTS plays, so it cannot transcribe IDUPI itself (half duplex, like the phone's `followUpAfterTts`).
- **Barge-in** on this machine is the owner pressing the mic (or `Ctrl+Shift+L`): it cuts the voice and listens at once. True voice barge-in needs a full-duplex audio path with echo cancellation; System.Speech has none, so pretending otherwise would make the assistant answer its own voice.
- An approval parks the loop until it is resolved; a recognizer error or a panic stop ends it. Silence does nothing and keeps the loop listening.
- Shortcut: `Ctrl+Shift+L`; the button shows a pulsing waveform while Live is on.

## 3. Capture: from a small rectangle to the real windows

What exists: a frozen image of the whole virtual desktop, shown inside the small panel, with one rectangle selection. What the references do:

- `jaslrobinson/circle-to-search` (MIT): frozen screenshot is the reliable default; magnifier, edge-snap, "Enter with no selection = whole screen", live overlay as an option.
- `AKS-Labs/CircleToSearch` (GPL, ideas only): a full-screen overlay over the current app, then crop only what was circled.
- `freefall` (MIT): change-gated frames (~1 fps while talking, slower when idle) for a live assistant rather than a one-shot screenshot.
- Comet-style assistants work on the page/tab context, not on a hand-drawn region; the desk equivalent is the whole window the owner is looking at.

### Implemented now

When the capture overlay opens, the shell maximizes the panel to the monitor's work area, and closing the overlay restores the owner's exact previous layout (`capture_begin` / `capture_end`, no-op if it was already maximized). The frozen image is therefore read at full size.

### Proposed next work units

| WP | Scope | Why |
|---|---|---|
| WP-08C | Window snapping: a `windows` command in `idupi-screen` (EnumWindows, visible top-level only, DWM frame bounds, title/process), filtered through the existing blocklist; the capture preview returns the list; the overlay highlights a window under the pointer and a click selects the whole window; keyboard cycling; rectangle drag stays as the fallback. | "Ocupar mis mismas ventanas" without a new overlay window. Reuses the blocklist and the frozen image. |
| WP-08D | Live capture on computer advances: attach the step screenshot the computer-use loop already takes (opt-in, change-gated, with the existing privacy rules), instead of asking for a new capture per step. | Matches the "va sacando una captura cada vez que hace un avance" idea and freefall's change-gated pacing; it is a consent/cost decision first. |

WP-08C is the direct answer to the complaint and fits the current capture architecture; WP-08D needs an explicit opt-in because it sends many more images to the model.
