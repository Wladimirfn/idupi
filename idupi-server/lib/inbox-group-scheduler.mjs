// Group conversation digest scheduler (notify-flow T1).
//
// Group chats skip the per-message classifier; this timer walks the open group
// conversations and starts the conversation digest for every one whose cached
// digest is stale. The interval comes from the inbox config
// (`groupDigestMinutes`), so changing the setting takes effect after the
// current wait; the scheduler re-arms with the fresh value after every run.
//
// Same shape as createHealthScheduler: one run at a time, timers unref'd so they
// never keep the process alive, and every failure is logged instead of thrown.

/** Fallback wait when the config cannot be read. */
export const DEFAULT_GROUP_DIGEST_MS = 30 * 60 * 1000;

const MIN_INTERVAL_MS = 1000;

/**
 * @param {{
 *   runGroupDigests: () => object | Promise<object>,
 *   getIntervalMs?: () => number,
 *   setTimeoutFn?: Function,
 *   clearTimeoutFn?: Function,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createInboxGroupDigestScheduler({
    runGroupDigests,
    getIntervalMs = () => DEFAULT_GROUP_DIGEST_MS,
    setTimeoutFn = setTimeout,
    clearTimeoutFn = clearTimeout,
    log = console,
} = {}) {
    if (typeof runGroupDigests !== "function") {
        throw new TypeError("createInboxGroupDigestScheduler requires runGroupDigests");
    }

    let timer = null;
    let running = false;
    let started = false;

    function intervalMs() {
        try {
            const value = Number(getIntervalMs());
            if (Number.isFinite(value) && value >= MIN_INTERVAL_MS) return value;
        } catch {
            // Fall through to the default.
        }
        return DEFAULT_GROUP_DIGEST_MS;
    }

    async function runNow() {
        if (running) return { ok: false, skipped: "overlap" };
        running = true;
        try {
            return await runGroupDigests();
        } catch (err) {
            log?.warn?.(`[inbox] group digest scheduler failed: ${(err && err.message) || "error"}`);
            return { ok: false, skipped: "error" };
        } finally {
            running = false;
        }
    }

    function arm() {
        if (!started) return;
        timer = setTimeoutFn(async () => {
            await runNow();
            arm();
        }, intervalMs());
        if (timer && typeof timer.unref === "function") timer.unref();
    }

    function start() {
        if (started) return;
        started = true;
        arm();
    }

    function stop() {
        started = false;
        if (timer !== null) {
            clearTimeoutFn(timer);
            timer = null;
        }
    }

    return {
        start,
        stop,
        runNow,
        isRunning: () => running,
        intervalMs,
    };
}
