// Project doors, part 4 (G5e): notify the owner when a handed-off agent goes
// quiet or exits.
//
// The watcher is driven entirely through injected seams (`subscribe`, `isAlive`,
// `now`, `setTimer`/`clearTimer`) so the tests can advance a fake clock instead
// of sleeping 90 s. One notification is produced per quiet period: a fresh
// chunk of output re-arms the timer, and an exit notifies once and stops.
//
// Privacy: the notification text is the last three non-empty, ANSI-stripped
// lines (≤ 300 chars). Nothing else — no full terminal transcript — is stored,
// and the log carries the terminal id and the outcome kind only.

import { stripAnsi } from "./project-handoff.mjs";

export const IDLE_MS = 90_000;
export const MAX_QUIET_LINES = 3;
export const MAX_QUIET_TEXT_CHARS = 300;
export const QUIET_TAIL_BYTES = 4096;

const APP_ID = "idupi";

/**
 * Last three non-empty ANSI-stripped lines, joined by " · ", ≤ 300 chars.
 * Newest content is preferred, so a chatty agent still yields the tail.
 */
export function quietTailText(output) {
    const lines = stripAnsi(output)
        .split(/\r?\n/)
        .map((line) => line.replace(/\s+/g, " ").trim())
        .filter(Boolean);
    const tail = lines.slice(-MAX_QUIET_LINES).join(" · ");
    if (!tail) return "";
    return tail.length > MAX_QUIET_TEXT_CHARS
        ? tail.slice(0, MAX_QUIET_TEXT_CHARS - 1).trimEnd() + "…"
        : tail;
}

/**
 * Builds the inbox notification for one handed-off project.
 *
 * @param {{ projectName: string, tail: string }} input
 * @returns {{ app: string, appLabel: string, sender: string, conversation: string, text: string, notificationKey: string }}
 */
export function buildIdleNotification({ projectName, tail }) {
    const name = String(projectName ?? "").trim() || "El proyecto";
    const body = String(tail ?? "").trim();
    const text = body
        ? `«${name}» terminó o te necesita\n${body}`
        : `«${name}» terminó o te necesita`;
    return {
        app: APP_ID,
        appLabel: "IDUPI",
        sender: name,
        conversation: name,
        text,
        // "IDUPI handoff" marker keeps the notification's key stable per
        // project+terminal while the text stays the dedupe discriminator.
        notificationKey: `idupi-handoff:${name}`,
    };
}

/**
 * Watches one handed-off PTY. Returns a stop function.
 *
 * @param {{
 *   ptyId: string,
 *   projectName: string,
 *   subscribe: (id: string, onData: (chunk: Buffer|string) => void, onExit: (code: number|null) => void) => (() => void),
 *   isAlive?: (id: string) => boolean,
 *   notify: (notification: object) => void,
 *   idleMs?: number,
 *   now?: () => number,
 *   setTimer?: (fn: Function, ms: number) => any,
 *   clearTimer?: (handle: any) => void,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 * @returns {{ stop: () => void, quietPeriods: () => number }}
 */
export function createIdleNotifier({
    ptyId,
    projectName,
    subscribe,
    isAlive = null,
    notify,
    idleMs = IDLE_MS,
    now = () => Date.now(),
    setTimer = (fn, ms) => setTimeout(fn, ms),
    clearTimer = (handle) => clearTimeout(handle),
    log = console,
} = {}) {
    let buffer = "";
    let timer = null;
    let stopped = false;
    let sawOutput = false;
    let quietPeriods = 0;
    let unsubscribe = () => {};

    function arm() {
        if (stopped) return;
        if (timer) clearTimer(timer);
        // A quiet window only fires after the agent has produced something;
        // otherwise a slow first token would look like "finished".
        timer = setTimer(fire, idleMs);
    }

    function fire() {
        timer = null;
        if (stopped || !sawOutput) return;
        const alive = typeof isAlive === "function" ? isAlive(ptyId) : true;
        // A dead terminal is handled by the exit callback; the timer only
        // reports silence from a live one.
        if (!alive) return;
        const tail = quietTailText(buffer);
        if (!tail) return;
        quietPeriods += 1;
        sawOutput = false;
        try {
            notify(buildIdleNotification({ projectName, tail }));
            log.info?.(`[project-idle] notified id=${ptyId} periods=${quietPeriods}`);
        } catch (err) {
            log.warn?.(`[project-idle] notify failed id=${ptyId} kind=${err?.code ?? "error"}`);
        }
    }

    function onData(chunk) {
        if (stopped) return;
        buffer = (buffer + String(chunk ?? "")).slice(-QUIET_TAIL_BYTES);
        sawOutput = true;
        arm();
    }

    function onExit() {
        if (stopped) return;
        stopped = true;
        if (timer) clearTimer(timer);
        timer = null;
        try {
            unsubscribe();
        } catch {
            /* subscriber already dropped */
        }
        const tail = quietTailText(buffer);
        if (!tail) {
            log.info?.(`[project-idle] exit id=${ptyId} silent=1`);
            return;
        }
        quietPeriods += 1;
        try {
            notify(buildIdleNotification({ projectName, tail }));
            log.info?.(`[project-idle] exit id=${ptyId} notified=1 periods=${quietPeriods}`);
        } catch (err) {
            log.warn?.(`[project-idle] notify failed id=${ptyId} kind=${err?.code ?? "error"}`);
        }
    }

    unsubscribe = subscribe(ptyId, onData, onExit) || (() => {});

    return {
        stop() {
            stopped = true;
            if (timer) clearTimer(timer);
            timer = null;
            try {
                unsubscribe();
            } catch {
                /* already dropped */
            }
        },
        quietPeriods: () => quietPeriods,
    };
}

/**
 * Tracks active notifiers so the server can stop them on shutdown and tests can
 * count them. `stopAll()` is idempotent.
 */
export function createIdleNotifierRegistry({ log = console } = {}) {
    const active = new Map();

    return {
        track(notifier, ptyId) {
            active.set(ptyId, notifier);
            return notifier;
        },
        stop(ptyId) {
            const notifier = active.get(ptyId);
            if (!notifier) return false;
            active.delete(ptyId);
            try {
                notifier.stop();
            } catch (err) {
                log.warn?.(`[project-idle] stop failed id=${ptyId} kind=${err?.code ?? "error"}`);
            }
            return true;
        },
        stopAll() {
            for (const [ptyId, notifier] of active) {
                try {
                    notifier.stop();
                } catch {
                    /* best effort */
                }
                active.delete(ptyId);
            }
        },
        size: () => active.size,
    };
}
