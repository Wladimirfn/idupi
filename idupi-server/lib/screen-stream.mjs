// Screen streaming session -- PHASE D PACING (owner-approved redesign).
//
// The original design was strictly receiver-paced: one frame in flight, next
// capture only after its ack. That pays the network round trip TWICE per
// frame, which on a 157ms-ping link capped sessions at ~5fps no matter how
// fast the helper, the encoder or the phone were.
//
// Captures now ride a TIMER at the active preset's fps and are sent as soon
// as they exist. Acks no longer gate anything: they feed the quality ladder
// (congestion telemetry) and bound an unacked WINDOW -- when K frames have
// been sent without any ack coming back, captures SKIP instead of queueing,
// so what reaches the phone is always fresh content, never a stale backlog.
// Frames whose ack never arrives expire after STALE_ACK_TIMEOUT_MS, so a lost
// ack can never wedge the window shut. The client keeps acking exactly as
// before; nothing changes on the wire format or the app side.

import { EventEmitter } from "node:events";

import { createLadderController, QUALITY_LADDER } from "./screen-quality.mjs";

/**
 * Minimum unacked window: frames sent without any ack returning before
 * captures skip. On a high-RTT cellular link a fixed 8 caps the stream near
 * 8/RTT fps no matter how fast capture is, so the live window grows with
 * the measured ack round trip (bandwidth-delay product) up to the ceiling.
 */
export const UNACKED_WINDOW = 8;
export const UNACKED_WINDOW_MAX = 24;

/**
 * Unacked frames older than this are assumed lost and their slot is
 * reclaimed. Acks can be dropped or delayed arbitrarily on a bad link; with
 * an entry that never expires, the window would sit full forever and
 * freeze capture for the rest of the session. Age, not just an ack, retires
 * a frame -- so a lost ack costs at most this timeout, never the stream.
 */
const STALE_ACK_TIMEOUT_MS = 1000;

/** Wait before retrying when a tick captured nothing (window full / failure). */
const IDLE_RETRY_MS = 15;

export function createScreenStream({
  helper,
  monitor = 0,
  width,
  height,
  quality = 55,
  /** Test hook: overrides the preset-derived pacing interval. */
  paceIntervalMs = null,
  /** Clock, injectable so tests can age acks without waiting. */
  now = Date.now,
}) {
  const events = new EventEmitter();
  let stopped = false;
  let capturing = false;
  let timerHandle = null;
  let immediateHandle = null;

  // Quality: "auto" hands the ladder controller the wheel; a preset NAME or
  // a number pins that choice manually (the human owns it).
  const baseWidth = width;
  const baseHeight = height;
  let auto = quality === "auto";
  const initialPreset = QUALITY_LADDER.find((p) => p.name === quality);
  let ladder = auto ? createLadderController() : null;
  // Auto starts at the ladder's default (ALTA): one congested frame steps down.
  let currentQuality = auto
    ? ladder.preset().jpegQuality
    : (initialPreset ? initialPreset.jpegQuality : quality);
  let capW = width;
  let capH = height;
  // Manual mode gets a sane 30fps ceiling too: unbounded pacing would flood
  // the socket with duplicate static-screen frames for zero benefit. A named
  // preset paces at ITS OWN fps ceiling instead.
  let minIntervalMs = paceIntervalMs ??
    (initialPreset ? 1000 / initialPreset.maxFps : 33);
  if (initialPreset) {
    capW = Math.round(baseWidth * initialPreset.scale);
    capH = Math.round(baseHeight * initialPreset.scale);
  }
  let lastCaptureStartedAt = 0;

  // frame ids sent but not yet acked -> the ms timestamp they were sent at.
  // The age lets [pruneStale] reclaim slots whose ack never came back.
  const outstanding = new Map();

  // Instrumentation (optimization phase B): where do the milliseconds go?
  let framesEmitted = 0;
  let framesSuppressed = 0;
  let helperMsTotal = 0;
  let acksSeen = 0;
  let ackMsTotal = 0;
  let lastEmittedAt = 0;

  function avgAckMs() {
    return acksSeen > 0 ? ackMsTotal / acksSeen : 0;
  }

  /** Live unacked window: enough frames in flight to cover one ack RTT. */
  function windowSize() {
    const avg = avgAckMs();
    if (avg <= 0) return UNACKED_WINDOW;
    const fps = 1000 / Math.max(1, minIntervalMs);
    const need = Math.ceil((fps * avg) / 1000) + 2;
    return Math.min(UNACKED_WINDOW_MAX, Math.max(UNACKED_WINDOW, need));
  }

  /** Stale slot lifetime: ~3 average round trips, floored/capped. */
  function staleTimeoutMs() {
    const avg = avgAckMs();
    if (avg <= 0) return STALE_ACK_TIMEOUT_MS;
    return Math.min(5000, Math.max(STALE_ACK_TIMEOUT_MS, Math.round(3 * avg)));
  }

  function applyPreset() {
    const p = ladder.preset();
    currentQuality = p.jpegQuality;
    capW = Math.round(baseWidth * p.scale);
    capH = Math.round(baseHeight * p.scale);
    if (paceIntervalMs === null) minIntervalMs = 1000 / p.maxFps;
    events.emit("control", { type: "quality_changed", ...p });
  }

  if (auto) applyPreset();

  /** Resolves true when a frame was captured and emitted. */
  async function captureOnce() {
    if (stopped || capturing) return false;
    capturing = true;
    try {
      lastCaptureStartedAt = now();
      const frame = await helper.capture({
        monitor,
        width: capW,
        height: capH,
        quality: currentQuality,
      });
      if (stopped) return false; // receiver left mid-capture: discard, never queue
      // Unchanged screen (empty tile set): emitting it costs a helper
      // round trip, wire bytes and an ack slot for zero new pixels — on
      // cellular it also keeps the radio awake. Suppress it, but emit a
      // keepalive at most once a second so ack telemetry (and the client's
      // liveness expectations) stay fed.
      const unchanged = frame.meta?.type === "tiles"
        && !(Array.isArray(frame.meta.tiles) && frame.meta.tiles.length > 0);
      if (unchanged && lastEmittedAt > 0 && now() - lastEmittedAt < 1000) {
        framesSuppressed += 1;
        return true;
      }
      lastFrameId = frame.meta.id;
      // Per-frame latency of the Go helper round trip (capture+diff+encode),
      // surfaced in the frame meta and rolled into stats().
      frame.meta.helperMs = now() - lastCaptureStartedAt;
      framesEmitted += 1;
      helperMsTotal += frame.meta.helperMs;
      outstanding.set(frame.meta.id, now());
      lastEmittedAt = now();
      events.emit("frame", frame);
      return true;
    } catch (err) {
      // One failed capture costs one frame; the timer brings the next one.
      console.error("[screen-stream] capture failed:", err.message);
      return false;
    } finally {
      capturing = false;
    }
  }

  let lastFrameId = null;

  /**
   * Fixed-deadline pacing: the next capture is due one preset interval after
   * the PREVIOUS ONE STARTED, so the period is max(helper time, interval) and
   * nothing is added on top. (A 15ms floor after every capture used to turn a
   * 65ms helper into an 80ms period -- ~12fps at any preset.)
   *
   * The floor survives only where nothing was captured -- window full or a
   * failed capture -- because an immediate retry there would spin the CPU.
   */
  function scheduleNext(captured) {
    if (stopped) return;
    const elapsed = now() - lastCaptureStartedAt;
    const floor = captured ? 0 : IDLE_RETRY_MS;
    const wait = Math.max(floor, minIntervalMs - elapsed);
    if (wait <= 0) {
      // Already past the deadline: go now. A setTimeout(0) is NOT immediate on
      // Windows -- timers tick at the ~15.6ms system resolution -- and that
      // alone would put the floor we just removed right back.
      immediateHandle = setImmediate(tick);
    } else {
      timerHandle = setTimeout(tick, wait);
    }
  }

  /**
   * Reclaims window slots for frames whose ack never arrived. Without this,
   * a dropped ack pins its id in [outstanding] forever and, once the window
   * is full, tick() stops capturing for the rest of the session -- the
   * freeze only a monitor switch could clear.
   */
  function pruneStale(at = now()) {
    const cutoff = at - staleTimeoutMs();
    for (const [id, sentAt] of outstanding) {
      if (sentAt <= cutoff) outstanding.delete(id);
    }
  }

  async function tick() {
    if (stopped) return;
    // Congestion brake: too many frames without a single ack back means the
    // link cannot sustain this rate -- skipping keeps content FRESH (the next
    // successful tick captures the screen as it is THEN).
    pruneStale();
    const captured = outstanding.size < windowSize()
      ? await captureOnce()
      : false;
    scheduleNext(captured);
  }

  return {
    onFrame(fn) {
      events.on("frame", fn);
    },
    onControl(fn) {
      events.on("control", fn);
    },

    /** Sends the first frame immediately, then starts the pace timer. */
    async start() {
      if (stopped) throw new Error("screen stream is stopped");
      const captured = await captureOnce();
      scheduleNext(captured);
    },

    /**
     * Receiver telemetry, no longer a gate: stale/duplicate ids are no-ops,
     * every real ack feeds the ladder so congestion changes what we capture
     * (quality/scale/fps), and leaves the unacked window.
     */
    async onAck({ frameId, renderMs }) {
      if (stopped) throw new Error("screen stream is stopped");
      const sentAt = outstanding.get(frameId);
      if (!outstanding.delete(frameId)) return; // stale, duplicate or unknown
      // Frame sent -> ack home: the network round trip plus the phone's render.
      const ackMs = Math.max(0, now() - sentAt);
      acksSeen += 1;
      ackMsTotal += ackMs;
      if (ladder) {
        const decision = ladder.observe({ renderMs, ackMs });
        if (decision.direction !== "stay") applyPreset();
      }
    },

    /**
     * Live quality change. Three shapes:
     *  - "auto"      hands the ladder back the wheel (announces the preset)
     *  - a preset    "baja"|"media"|"alta"|"ultra" pins that preset manually
     *    name        (scale + jpeg quality + fps ceiling all follow it)
     *  - a number    legacy manual: fixed jpeg quality at full scale
     * Anything else throws -- the route surfaces it as 400.
     */
    setQuality(q) {
      if (q === "auto") {
        if (!auto) {
          auto = true;
          ladder = createLadderController();
          applyPreset(); // fresh ladder starts at MEDIA and says so
        }
        return;
      }
      const n = Number(q);
      const preset = QUALITY_LADDER.find((p) => p.name === q);
      if (preset) {
        auto = false;
        ladder = null;
        currentQuality = preset.jpegQuality;
        capW = Math.round(baseWidth * preset.scale);
        capH = Math.round(baseHeight * preset.scale);
        if (paceIntervalMs === null) minIntervalMs = 1000 / preset.maxFps;
        events.emit("control", { type: "quality_changed", ...preset });
        return;
      }
      if (Number.isFinite(n) && q !== "" && q !== null) {
        auto = false;
        ladder = null;
        currentQuality = n;
        capW = baseWidth;
        capH = baseHeight;
        if (paceIntervalMs === null) minIntervalMs = 33;
        events.emit("control", {
          type: "quality_changed",
          name: "manual",
          scale: 1,
          jpegQuality: n,
          maxFps: Math.round(1000 / minIntervalMs),
        });
        return;
      }
      throw new Error(`unknown quality: ${q}`);
    },
    /** Rolling pipeline telemetry (optimization phase B). */
    stats() {
      return {
        frames: framesEmitted,
        suppressed: framesSuppressed,
        window: windowSize(),
        avgHelperMs: framesEmitted > 0 ? helperMsTotal / framesEmitted : 0,
        avgAckMs: avgAckMs(),
      };
    },
    stop() {
      stopped = true;
      if (timerHandle) clearTimeout(timerHandle);
      if (immediateHandle) clearImmediate(immediateHandle);
      events.removeAllListeners();
    },
  };
}
