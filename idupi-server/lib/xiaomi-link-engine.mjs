// Shared plumbing for the two PC-side Xiaomi link engines (T9 revision).
//
//   Engine A: lib/xiaomi-extractor.mjs drives the official extractor binary.
//   Engine B: this module's native password engine, built on the cloud port.
//
// Both answer the same interface so lib/xiaomi-link-routes.mjs never has to
// know which one runs:
//
//   method: "password"
//   start({ onEvent, signal })  -> resolves when the run ends
//   cancel()
//   submitCredentials({ username, password })
//   submitCode(code)
//   submitCaptcha(code)
//
// Events are `{type:"state", state, captchaImage?}`, `{type:"progress",
// regionsDone, regionsTotal}` and `{type:"devices", devices}`.
//
// A credential, code or captcha lives in a slot in this process's memory, is
// handed to the engine once and is never logged, echoed or persisted.

import { XIAOMI_REGIONS } from "./xiaomi-cloud.mjs";

/**
 * A one-shot value slot: `put` settles a waiting `take`, and a value put with
 * no waiter is remembered until the next `take`. `clear` settles a waiter with
 * null so a cancelled run never hangs.
 */
export function createAnswerSlot() {
    let value = null;
    let hasValue = false;
    let waiting = null;

    function settle() {
        if (!waiting) return false;
        const waiter = waiting;
        waiting = null;
        clearTimeout(waiter.timer);
        waiter.resolve(value);
        value = null;
        hasValue = false;
        return true;
    }

    return {
        put(next) {
            if (next === undefined || next === null) return;
            value = next;
            hasValue = true;
            settle();
        },
        take(timeoutMs) {
            if (hasValue) {
                const current = value;
                value = null;
                hasValue = false;
                return Promise.resolve(current);
            }
            return new Promise((resolve) => {
                const timer = setTimeout(
                    () => {
                        if (waiting && waiting.timer === timer) {
                            waiting = null;
                            resolve(null);
                        }
                    },
                    Math.max(1, Number(timeoutMs) || 1),
                );
                timer.unref?.();
                waiting = { resolve, timer };
            });
        },
        clear() {
            value = null;
            hasValue = false;
            if (!waiting) return;
            const waiter = waiting;
            waiting = null;
            clearTimeout(waiter.timer);
            waiter.resolve(null);
        },
    };
}

function cancelledError() {
    const err = new Error("vinculación cancelada");
    err.code = "CANCELLED";
    return err;
}

function timeoutError(label) {
    const err = new Error(`La vinculación se quedó esperando (${label}).`);
    err.code = "TIMEOUT";
    return err;
}

/**
 * Engine B: password login and region scan on the native cloud port. It asks
 * for the credentials, then for a captcha answer or an email code when Xiaomi
 * asks for one, and finally scans the eight regions.
 *
 * @param {{
 *   createCloud: () => ReturnType<import("./xiaomi-cloud.mjs").createXiaomiCloud>,
 *   log?: { info?: Function, warn?: Function },
 *   credentialsTimeoutMs?: number,
 *   codeTimeoutMs?: number,
 *   captchaTimeoutMs?: number,
 * }} [options]
 */
export function createNativePasswordEngine({
    createCloud,
    log = console,
    credentialsTimeoutMs = 5 * 60_000,
    codeTimeoutMs = 5 * 60_000,
    captchaTimeoutMs = 5 * 60_000,
} = {}) {
    if (typeof createCloud !== "function") {
        throw new Error("createCloud is required for the native engine");
    }

    const credentials = createAnswerSlot();
    const codes = createAnswerSlot();
    const captchas = createAnswerSlot();
    let cancelled = false;

    async function cancel() {
        cancelled = true;
        credentials.clear();
        codes.clear();
        captchas.clear();
    }

    async function start({ onEvent = () => {}, signal } = {}) {
        cancelled = false;
        const abort = () => {
            cancel();
        };
        if (signal) {
            if (signal.aborted) {
                await cancel();
                throw cancelledError();
            }
            signal.addEventListener("abort", abort, { once: true });
        }

        try {
            const cloud = createCloud();
            onEvent({ type: "state", state: "needs_credentials" });
            const pair = await credentials.take(credentialsTimeoutMs);
            if (!pair) throw timeoutError("credenciales");
            if (cancelled) throw cancelledError();

            const session = await cloud.passwordLogin({
                username: pair.username,
                password: pair.password,
                onCaptcha: async (captchaUrl) => {
                    const image = await cloud.fetchCaptchaImage(captchaUrl);
                    if (!image) return null;
                    onEvent({ type: "state", state: "needs_captcha", captchaImage: image });
                    const answer = await captchas.take(captchaTimeoutMs);
                    return answer || null;
                },
                onCode: async () => {
                    onEvent({ type: "state", state: "needs_code" });
                    const code = await codes.take(codeTimeoutMs);
                    return code || null;
                },
            });
            if (cancelled) throw cancelledError();
            log?.info?.("[xiaomi] native login authorized");

            onEvent({ type: "state", state: "scanning" });
            const outcome = await cloud.fetchAllDevices(session, {
                onProgress: ({ index, total }) => {
                    if (!Number.isFinite(total)) return;
                    if (!Number.isFinite(index)) return;
                    onEvent({
                        type: "progress",
                        regionsDone: Math.min(index + 1, total),
                        regionsTotal: total,
                    });
                },
            });
            if (cancelled) throw cancelledError();
            const devices = Array.isArray(outcome && outcome.devices) ? outcome.devices : [];
            onEvent({ type: "devices", devices });
        } finally {
            credentials.clear();
            codes.clear();
            captchas.clear();
            signal?.removeEventListener("abort", abort);
        }
    }

    return {
        method: "password",
        engine: "native",
        start,
        cancel,
        submitCredentials(value) {
            credentials.put(value);
        },
        submitCode(value) {
            codes.put(value);
        },
        submitCaptcha(value) {
            captchas.put(value);
        },
    };
}

/**
 * Runs Engine A and falls back to Engine B when A cannot run here (no binary,
 * no Python, a rejected hash) or cannot finish (a captcha it cannot show).
 * Answers from the phone are forwarded to the live engine, and replayed on the
 * fallback so a captcha handoff does not make the owner type twice.
 *
 * @param {{
 *   createPrimary: () => object,
 *   createFallback: () => object,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createPasswordEngineChain({ createPrimary, createFallback, log = console }) {
    if (typeof createPrimary !== "function" || typeof createFallback !== "function") {
        throw new Error("createPasswordEngineChain needs both engine factories");
    }
    let active = null;
    const stored = { credentials: null, code: null, captcha: null };

    return {
        method: "password",
        engine: "chain",
        async start({ onEvent = () => {}, signal } = {}) {
            const primary = createPrimary();
            active = primary;
            try {
                await primary.start({ onEvent, signal });
                return;
            } catch (error) {
                if (!error || error.code !== "UNAVAILABLE") throw error;
                log?.info?.(`[xiaomi] extractor unavailable reason=${error.reason || "unknown"} engine=native`);
            }
            const fallback = createFallback();
            active = fallback;
            if (stored.credentials) fallback.submitCredentials(stored.credentials);
            if (stored.code) fallback.submitCode(stored.code);
            if (stored.captcha) fallback.submitCaptcha(stored.captcha);
            await fallback.start({ onEvent, signal });
        },
        submitCredentials(value) {
            stored.credentials = value;
            active?.submitCredentials(value);
        },
        submitCode(value) {
            stored.code = value;
            active?.submitCode(value);
        },
        submitCaptcha(value) {
            stored.captcha = value;
            active?.submitCaptcha(value);
        },
        cancel() {
            active?.cancel?.();
            active = null;
            stored.credentials = null;
            stored.code = null;
            stored.captcha = null;
        },
    };
}

/**
 * The QR engine: the owner opens `loginUrl` on the phone (browser, Xiaomi Home
 * or Google all work), the PC long-polls and then scans. `prepare()` starts the
 * challenge so the routes can answer the link URL before the flow blocks on
 * the scan.
 *
 * @param {{ cloud: object }} options
 */
export function createQrEngine({ cloud } = {}) {
    if (!cloud || typeof cloud.startQrLogin !== "function") {
        throw new Error("createQrEngine needs a cloud client");
    }
    let challenge = null;
    let cancelled = false;

    return {
        method: "qr",
        engine: "qr",
        async prepare() {
            challenge = await cloud.startQrLogin();
            return { loginUrl: challenge?.loginUrl };
        },
        async start({ onEvent = () => {}, signal } = {}) {
            cancelled = false;
            const abort = () => {
                cancelled = true;
            };
            if (signal) {
                if (signal.aborted) {
                    cancelled = true;
                    throw cancelledError();
                }
                signal.addEventListener("abort", abort, { once: true });
            }
            try {
                if (!challenge) challenge = await cloud.startQrLogin();
                onEvent({ type: "state", state: "waiting" });
                // The long-poll loop owns the 120 s window; the signal lets a
                // cancel or a TTL expiry stop it instead of polling to the end.
                const session = await cloud.awaitQrLogin(challenge, { signal });
                if (cancelled) throw cancelledError();
                onEvent({ type: "state", state: "scanning" });
                const outcome = await cloud.fetchAllDevices(session, {
                    onProgress: ({ index, total }) => {
                        if (!Number.isFinite(total) || !Number.isFinite(index)) return;
                        onEvent({
                            type: "progress",
                            regionsDone: Math.min(index + 1, total),
                            regionsTotal: total,
                        });
                    },
                });
                if (cancelled) throw cancelledError();
                onEvent({
                    type: "devices",
                    devices: Array.isArray(outcome && outcome.devices) ? outcome.devices : [],
                });
            } finally {
                signal?.removeEventListener("abort", abort);
            }
        },
        cancel() {
            cancelled = true;
        },
    };
}

/** Region total shared with the routes, so both agree on the denominator. */
export const LINK_REGION_TOTAL = XIAOMI_REGIONS.length;
