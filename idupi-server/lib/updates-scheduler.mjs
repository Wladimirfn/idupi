// Updates feed scheduler (updates-inbox T1, S2/A2).
//
// idu-pi owns detection; this timer only asks the feed service for a fresh
// snapshot: one run shortly after server start, then every 4 h. Same shape as
// createInboxGroupDigestScheduler: one run at a time, timers unref'd so they
// never keep the process alive, and every failure is logged instead of thrown.

/** A2: the feed is refreshed every 4 hours plus once on server start. */
export const DEFAULT_UPDATES_INTERVAL_MS = 4 * 60 * 60 * 1000;

/** "Shortly after start": long enough for the socket and stores to be ready. */
export const DEFAULT_UPDATES_START_DELAY_MS = 10 * 1000;

const MIN_INTERVAL_MS = 1000;

/**
 * @param {{
 *   refresh: () => object | Promise<object>,
 *   intervalMs?: number,
 *   startDelayMs?: number,
 *   setTimeoutFn?: Function,
 *   clearTimeoutFn?: Function,
 *   log?: { warn?: Function },
 * }} options
 */
export function createUpdatesScheduler({
    refresh,
    intervalMs = DEFAULT_UPDATES_INTERVAL_MS,
    startDelayMs = DEFAULT_UPDATES_START_DELAY_MS,
    setTimeoutFn = setTimeout,
    clearTimeoutFn = clearTimeout,
    log = console,
} = {}) {
    if (typeof refresh !== "function") {
        throw new TypeError("createUpdatesScheduler requires refresh");
    }

    let timer = null;
    let running = false;
    let started = false;

    function resolvedInterval() {
        const value = Number(intervalMs);
        return Number.isFinite(value) && value >= MIN_INTERVAL_MS
            ? value
            : DEFAULT_UPDATES_INTERVAL_MS;
    }

    function resolvedStartDelay() {
        const value = Number(startDelayMs);
        return Number.isFinite(value) && value >= 0
            ? value
            : DEFAULT_UPDATES_START_DELAY_MS;
    }

    async function runNow() {
        if (running) return { ok: false, skipped: "overlap" };
        running = true;
        try {
            const feed = await refresh();
            return { ok: !(feed && feed.error), feed };
        } catch (err) {
            log?.warn?.(`[updates] scheduler failed: ${(err && err.message) || "error"}`);
            return { ok: false, skipped: "error" };
        } finally {
            running = false;
        }
    }

    function arm(delayMs) {
        if (!started) return;
        timer = setTimeoutFn(async () => {
            timer = null;
            await runNow();
            arm(resolvedInterval());
        }, delayMs);
        if (timer && typeof timer.unref === "function") timer.unref();
    }

    function start() {
        if (started) return;
        started = true;
        arm(resolvedStartDelay());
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
        intervalMs: resolvedInterval,
    };
}
