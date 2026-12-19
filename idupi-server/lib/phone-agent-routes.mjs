// Phone bubble turn routes (phone-bubble, T1).
//
// The bubble posts one free-form request and long-polls its turn. Requests are
// serialized: one agent process at a time, and a new request supersedes the
// previous queued/running one (cancelled, child process killed) so the owner
// never waits behind a request they already replaced.
//
// Split out of index.mjs for the same reason inbox-routes.mjs exists: index.mjs
// calls the handler right after requireAuth and the handler answers true when
// the path is ours. Nothing here may run before the bearer token is verified
// upstream.
//
// The agent itself is injected: T2 provides runPhoneTurn, and a build without
// it answers 503 instead of pretending to work.

import {
    DEFAULT_TURN_LIST_LIMIT,
    MAX_TURN_TEXT_CHARS,
    TURN_ID_PATTERN,
    TURN_TERMINAL_STATUSES,
} from "./phone-agent-turns.mjs";

// The phone API keeps its historic page cap even though the shared store now
// allows larger internal listings (the desk snapshot reads up to 100 turns
// to build its session switcher).
const PHONE_TURNS_MAX_LIMIT = 20;
import {
    DEFAULT_PHONE_TURN_TIMEOUT_MS,
    MAX_COMPACTED_SUMMARY_CHARS,
    MAX_MEMORY_CONTEXT_CHARS,
    MAX_TURN_INSTRUCTION_CHARS,
} from "./phone-agent.mjs";

const PREFIX = "/api/v1/phone/agent/turns";
const DEFAULT_MAX_JSON_BYTES = 64 * 1024;
const DEFAULT_TURN_WAIT_SECONDS = 25;
const MAX_TURN_WAIT_SECONDS = 30;
const MAX_ERROR_CHARS = 300;

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

function methodNotAllowed(res, allow) {
    res.writeHead(405, { "Content-Type": "application/json", "Allow": allow });
    res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
}

/** Reads a JSON object body, rejecting as soon as the byte cap is crossed. */
function readJsonBody(req, maxBytes) {
    return new Promise((resolve, reject) => {
        const chunks = [];
        let size = 0;
        let settled = false;
        req.on("data", (chunk) => {
            if (settled) return;
            const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
            size += buf.length;
            if (size > maxBytes) {
                settled = true;
                reject(typedError("TOO_LARGE", `body exceeds ${maxBytes} bytes`));
                return;
            }
            chunks.push(buf);
        });
        req.on("end", () => {
            if (settled) return;
            settled = true;
            try {
                resolve(JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}"));
            } catch {
                reject(typedError("BAD_REQUEST", "invalid JSON body"));
            }
        });
        req.on("error", (err) => {
            if (settled) return;
            settled = true;
            reject(err);
        });
    });
}

function queryValue(req, key) {
    try {
        return new URL(req.url || "", "http://localhost").searchParams.get(key);
    } catch {
        return null;
    }
}

function parseWait(raw, fallback) {
    if (raw === null || raw === "") return fallback;
    if (!/^\d+$/.test(raw)) return null;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 0 || value > MAX_TURN_WAIT_SECONDS) return null;
    return value;
}

function parseLimit(raw) {
    if (raw === null || raw === "") return DEFAULT_TURN_LIST_LIMIT;
    if (!/^\d+$/.test(raw)) return null;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 1 || value > PHONE_TURNS_MAX_LIMIT) return null;
    return value;
}

function shortError(err) {
    const text = String(err?.message || err || "agent failed").replace(/\s+/g, " ").trim();
    return (text || "agent failed").slice(0, MAX_ERROR_CHARS);
}

/** Anything that changes what the phone should render wakes the long poll. */
function pollMarker(turn) {
    return `${turn.updatedAt}|${turn.status}|${turn.steps.length}`;
}

/**
 * @param {{
 *   store: ReturnType<import("./phone-agent-turns.mjs").createPhoneAgentTurnStore>,
 *   runner?: { runPhoneTurn: Function, supportsPhoneTurn?: Function } | null,
 *   getConfig?: () => object,
 *   turnGrants?: ReturnType<import("./phone-turn-grants.mjs").createPhoneTurnGrants> | null,
 *   maxJsonBytes?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createPhoneAgentRoutes({
    store,
    runner = null,
    getConfig = () => ({}),
    turnGrants = null,
    maxJsonBytes = DEFAULT_MAX_JSON_BYTES,
    log = console,
} = {}) {
    // One agent process at a time. The chain never rejects: runTurnJob owns its
    // failures and a persistence error must not become an unhandled rejection.
    let queueTail = Promise.resolve();

    // Live AbortControllers by turn id, so a supersede can kill the child.
    const controllers = new Map();

    // alert-actions T1: an alert-triggered turn carries its alert as context.
    // It is memory-only like the queue: a turn never resumes after a restart.
    const turnContexts = new Map();

    // Unified phone memory + rolling compaction context forwarded by the phone
    // for this turn (memory-only, never persisted inside turn records).
    const turnMemoryContexts = new Map();

    // R10h: the caller's trusted instruction block (the car action contract),
    // memory-only like the alert context: it belongs to a live turn, not to
    // the persisted record.
    const turnInstructions = new Map();

    function runnerConfig() {
        try {
            const config = getConfig();
            return config && typeof config === "object" ? config : {};
        } catch {
            return {};
        }
    }

    function runnerSupports(config) {
        if (!runner || typeof runner.runPhoneTurn !== "function") return false;
        if (typeof runner.supportsPhoneTurn !== "function") return false;
        try {
            return runner.supportsPhoneTurn(config?.agent) === true;
        } catch {
            return false;
        }
    }

    function enqueueTurn(id) {
        queueTail = queueTail
            .then(() => runTurnJob(id), () => runTurnJob(id))
            .catch(() => {});
    }

    async function runTurnJob(id) {
        try {
            const queued = store.get(id);
            // Cancelled while waiting behind another turn: never spawn. Its
            // grant was already revoked by the supersede that cancelled it.
            if (!queued || queued.status !== "queued") {
                turnGrants?.revoke(id);
                turnContexts.delete(id);
                turnMemoryContexts.delete(id);
                turnInstructions.delete(id);
                return;
            }

            const controller = new AbortController();
            controllers.set(id, controller);
            try {
                store.update(id, { status: "running" });
                store.addStep(id, { kind: "started", summary: "Pedido iniciado" });

                const grant = turnGrants?.secretFor(id) ?? null;
                const alertContext = turnContexts.get(id) ?? null;
                const memory = turnMemoryContexts.get(id) ?? null;
                const systemInstruction = turnInstructions.get(id) ?? null;
                turnContexts.delete(id);
                turnMemoryContexts.delete(id);
                turnInstructions.delete(id);
                const answer = await runner.runPhoneTurn(runnerConfig(), {
                    text: queued.text,
                    // T4c: earlier turns let a confirmation ("sí, todas menos
                    // X") resolve against the proposal the owner saw. When the
                    // phone sends a conversationId, turns are scoped strictly
                    // to that thread so "+ Nueva conversación" resets cleanly.
                    currentTurnId: id,
                    conversationId: queued.conversationId ?? null,
                    compactedSummary: memory?.compactedSummary ?? null,
                    memoryContext: memory?.memoryContext ?? null,
                    recentTurns: store.list({ limit: 20 }),
                    // alert-actions T1: the alert a voice/alert turn came from.
                    alertContext,
                    // R10h: the caller's action contract for this turn.
                    systemInstruction,
                    signal: controller.signal,
                    grant,
                    // R10h: any agent output is liveness for the phone's wait.
                    onActivity: () => {
                        try {
                            store.touchActivity(id);
                        } catch {
                            // A failed liveness write must not abort the turn.
                        }
                    },
                    onStep: (step) => {
                        try {
                            store.addStep(id, step);
                        } catch {
                            // A failed step write must not abort the turn.
                        }
                    },
                });

                // The turn stops running here. Revoke before the terminal
                // write so a command that was still in flight cannot use a
                // grant the answer already belongs to the past of.
                turnGrants?.revoke(id);

                const current = store.get(id);
                if (!current || current.status === "cancelled") return;
                store.update(id, { status: "done", answer: String(answer ?? ""), error: null });
                store.addStep(id, { kind: "answer", summary: "Respuesta lista" });
                log?.info?.(`[phone] turn ${id} done`);
            } catch (err) {
                turnGrants?.revoke(id);
                const current = store.get(id);
                if (!current || current.status === "cancelled" || controller.signal.aborted) return;
                try {
                    store.update(id, { status: "failed", answer: "", error: shortError(err) });
                } catch {
                    // The file could not be written; the in-memory turn stays
                    // "running" and a restart marks it failed.
                }
                log?.info?.(`[phone] turn ${id} failed`);
            } finally {
                turnGrants?.revoke(id);
                controllers.delete(id);
                turnContexts.delete(id);
                turnMemoryContexts.delete(id);
                turnInstructions.delete(id);
            }
        } catch {
            // Fire-and-forget: one broken turn must never stall the queue.
            turnGrants?.revoke(id);
            turnContexts.delete(id);
            turnMemoryContexts.delete(id);
            turnInstructions.delete(id);
        }
    }

    /**
     * Starts one turn exactly like POST /turns: supersede, create, mint the
     * per-turn secret and enqueue. Used by the alert-instruction route
     * (alert-actions T1) so an alert turn is a real owner turn.
     *
     * R10h: `systemInstruction` is the caller's trusted contract for this turn
     * (car actions); it is memory-only and never persisted.
     *
     * @param {{ text?: string, context?: object | null, systemInstruction?: string | null }} input
     * @returns {object} the queued turn
     */
    function beginTurn({
        text,
        context = null,
        conversationId = null,
        compactedSummary = null,
        memoryContext = null,
        systemInstruction = null,
    } = {}) {
        const normalized = typeof text === "string" ? text.trim() : "";
        if (normalized.length === 0) {
            throw typedError("INVALID_TEXT", "text is required");
        }
        if (normalized.length > MAX_TURN_TEXT_CHARS) {
            throw typedError(
                "INVALID_TEXT",
                `text exceeds ${MAX_TURN_TEXT_CHARS} characters`,
            );
        }

        const config = runnerConfig();
        if (!runnerSupports(config)) {
            throw typedError("AGENT_UNAVAILABLE", "phone agent is not available");
        }

        // Supersede before creating: the owner replaced the request, so the old
        // one is cancelled and its child killed instead of finishing later.
        // Its owner-turn grant dies with it: only a queued/running turn can
        // approve its own steps.
        const active = store.findActive();
        if (active) {
            const wasRunning = active.status === "running";
            turnContexts.delete(active.id);
            turnMemoryContexts.delete(active.id);
            turnInstructions.delete(active.id);
            try {
                store.cancel(active.id);
            } finally {
                if (wasRunning) controllers.get(active.id)?.abort();
                turnGrants?.revoke(active.id);
            }
            log?.info?.(`[phone] turn ${active.id} cancelled`);
        }

        const turn = store.create({
            text: normalized,
            agent: String(config.agent ?? ""),
            conversationId,
        });

        // Mint the per-turn secret before storing memory-only context or
        // enqueueing: if issue() throws, no map entries leak.
        turnGrants?.issue(turn.id);

        if (context && typeof context === "object" && !Array.isArray(context)) {
            turnContexts.set(turn.id, context);
        }
        const cleanSummary = typeof compactedSummary === "string"
            ? compactedSummary.trim().slice(0, MAX_COMPACTED_SUMMARY_CHARS)
            : "";
        const cleanMemory = typeof memoryContext === "string"
            ? memoryContext.trim().slice(0, MAX_MEMORY_CONTEXT_CHARS)
            : "";
        if (cleanSummary.length > 0 || cleanMemory.length > 0) {
            turnMemoryContexts.set(turn.id, {
                compactedSummary: cleanSummary || null,
                memoryContext: cleanMemory || null,
            });
        }
        const cleanInstruction = typeof systemInstruction === "string"
            ? systemInstruction.trim().slice(0, MAX_TURN_INSTRUCTION_CHARS)
            : "";
        if (cleanInstruction.length > 0) {
            turnInstructions.set(turn.id, cleanInstruction);
        }

        enqueueTurn(turn.id);
        log?.info?.(`[phone] turn ${turn.id} created`);
        return turn;
    }

    async function createTurn(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
            } else {
                sendError(res, 400, (err && err.message) || "invalid body", "BAD_REQUEST");
            }
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "INVALID_TEXT");
            return;
        }
        if (typeof body.text !== "string") {
            sendError(res, 400, "text must be a string", "INVALID_TEXT");
            return;
        }

        try {
            const turn = beginTurn({
                text: body.text,
                conversationId: typeof body.conversationId === "string" ? body.conversationId : null,
                compactedSummary: typeof body.compactedSummary === "string" ? body.compactedSummary : null,
                memoryContext: typeof body.memoryContext === "string" ? body.memoryContext : null,
                systemInstruction: typeof body.systemInstruction === "string" ? body.systemInstruction : null,
            });
            sendJson(res, 202, { turn });
        } catch (err) {
            const status = err?.code === "AGENT_UNAVAILABLE" ? 503 : 400;
            sendError(
                res,
                status,
                (err && err.message) || "invalid turn",
                (err && err.code) || "INVALID_TEXT",
            );
        }
    }

    /**
     * Resolves with the terminal turn when it finished with an answer; rejects
     * with the turn error, a cancellation notice or a timeout. Alert-actions T1
     * uses it so the interaction answer is the turn's final answer.
     *
     * @param {string} id
     * @param {{ timeoutMs?: number }} [options]
     * @returns {Promise<object>}
     */
    function waitForTurnResult(id, { timeoutMs = DEFAULT_PHONE_TURN_TIMEOUT_MS + 30_000 } = {}) {
        return new Promise((resolve, reject) => {
            let settled = false;
            let timer = null;
            let unsubscribe = () => {};

            function cleanup() {
                if (timer) {
                    clearTimeout(timer);
                    timer = null;
                }
                unsubscribe();
            }

            function outcome(turn) {
                if (!turn) return new Error("turn not found");
                if (turn.status === "done") {
                    return typeof turn.answer === "string" && turn.answer.trim().length > 0
                        ? null
                        : new Error("El agente no devolvió una respuesta.");
                }
                if (turn.status === "cancelled") {
                    return new Error("El pedido fue reemplazado por otro.");
                }
                return new Error(turn.error || "El agente no pudo completar el pedido.");
            }

            function settle() {
                if (settled) return;
                const turn = store.get(id);
                if (!turn) {
                    settled = true;
                    cleanup();
                    reject(new Error("turn not found"));
                    return;
                }
                if (!TURN_TERMINAL_STATUSES.includes(turn.status)) return;
                settled = true;
                cleanup();
                const error = outcome(turn);
                if (error) reject(error);
                else resolve(turn);
            }

            const first = store.get(id);
            if (!first) {
                reject(new Error("turn not found"));
                return;
            }
            if (TURN_TERMINAL_STATUSES.includes(first.status)) {
                const error = outcome(first);
                if (error) reject(error);
                else resolve(first);
                return;
            }

            timer = setTimeout(() => {
                if (settled) return;
                settled = true;
                cleanup();
                reject(new Error("El agente no terminó a tiempo."));
            }, timeoutMs);
            unsubscribe = store.subscribe(settle);
        });
    }

    /**
     * R7f: cancels one queued or running turn.
     *
     * `store.cancel()` only flips the status; the running agent child is killed
     * by aborting the turn's AbortController, which the runner listens to and
     * answers with SIGTERM. A queued turn never spawns (runTurnJob skips it).
     * The owner-turn grant dies with the turn, exactly like a supersede.
     *
     * Answers 200 with the cancelled turn, 404 for an unknown id and 409 when
     * the turn already finished (done/failed) or was already cancelled: a
     * second cancel never rewrites a terminal record.
     */
    function cancelTurn(req, res, id) {
        const existing = store.get(id);
        if (!existing) {
            sendError(res, 404, "turn not found", "NOT_FOUND");
            return;
        }
        if (TURN_TERMINAL_STATUSES.includes(existing.status)) {
            sendError(res, 409, "turn already finished", "TURN_NOT_ACTIVE");
            return;
        }

        const wasRunning = existing.status === "running";
        let cancelled;
        try {
            cancelled = store.cancel(id);
        } catch {
            sendError(res, 500, "could not cancel the turn", "CANCEL_FAILED");
            return;
        }

        // A concurrent finish may win between the read and the cancel.
        if (!cancelled) {
            const current = store.get(id);
            if (!current) {
                sendError(res, 404, "turn not found", "NOT_FOUND");
            } else if (current.status === "cancelled") {
                sendJson(res, 200, { turn: current });
            } else {
                sendError(res, 409, "turn already finished", "TURN_NOT_ACTIVE");
            }
            return;
        }

        try {
            // Only a running turn has a controller; aborting kills the agent
            // child (SIGTERM) instead of letting it keep working on the PC.
            if (wasRunning) controllers.get(id)?.abort();
        } finally {
            turnGrants?.revoke(id);
            turnContexts.delete(id);
            turnMemoryContexts.delete(id);
            turnInstructions.delete(id);
        }
        log?.info?.(`[phone] turn ${id} cancelled`);
        sendJson(res, 200, { turn: cancelled });
    }

    function listTurns(req, res) {
        const limit = parseLimit(queryValue(req, "limit"));
        if (limit === null) {
            sendError(
                res,
                400,
                `limit must be an integer between 1 and ${PHONE_TURNS_MAX_LIMIT}`,
                "INVALID_LIMIT",
            );
            return;
        }
        sendJson(res, 200, { turns: store.list({ limit }) });
    }

    function waitForTurn(req, res, id, waitSeconds) {
        const first = store.get(id);
        if (!first) {
            sendError(res, 404, "turn not found", "NOT_FOUND");
            return;
        }
        if (waitSeconds === 0 || TURN_TERMINAL_STATUSES.includes(first.status)) {
            sendJson(res, 200, { turn: first });
            return;
        }

        const marker = pollMarker(first);
        let settled = false;
        let timer = null;
        let unsubscribe = () => {};

        const finish = () => {
            if (settled) return;
            settled = true;
            if (timer) {
                clearTimeout(timer);
                timer = null;
            }
            unsubscribe();
            const next = store.get(id);
            if (!next) {
                sendError(res, 404, "turn not found", "NOT_FOUND");
                return;
            }
            sendJson(res, 200, { turn: next });
        };

        const check = () => {
            if (settled) return;
            const next = store.get(id);
            if (!next) {
                finish();
                return;
            }
            if (pollMarker(next) !== marker) finish();
        };

        const onClose = () => {
            if (settled) return;
            settled = true;
            if (timer) {
                clearTimeout(timer);
                timer = null;
            }
            unsubscribe();
        };

        timer = setTimeout(finish, waitSeconds * 1000);
        unsubscribe = store.subscribe(check);

        // A vanished client must not keep the timer alive until it fires.
        req.on("close", onClose);
        res.on("close", onClose);
    }

    async function handlePhoneAgentRoute(req, res, pathname) {
        if (pathname !== PREFIX && !pathname.startsWith(PREFIX + "/")) return false;
        const parts = pathname.slice(PREFIX.length).split("/").filter(Boolean);

        if (parts.length === 2 && parts[1] === "cancel") {
            const id = parts[0];
            if (!TURN_ID_PATTERN.test(id)) {
                sendError(res, 404, "turn not found", "NOT_FOUND");
                return true;
            }
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            cancelTurn(req, res, id);
            return true;
        }
        if (parts.length > 1) return false;

        if (parts.length === 0) {
            if (req.method === "POST") {
                await createTurn(req, res);
                return true;
            }
            if (req.method === "GET") {
                listTurns(req, res);
                return true;
            }
            methodNotAllowed(res, "GET, POST");
            return true;
        }

        const id = parts[0];
        if (!TURN_ID_PATTERN.test(id)) {
            sendError(res, 404, "turn not found", "NOT_FOUND");
            return true;
        }
        if (req.method !== "GET") {
            methodNotAllowed(res, "GET");
            return true;
        }
        const wait = parseWait(queryValue(req, "wait"), DEFAULT_TURN_WAIT_SECONDS);
        if (wait === null) {
            sendError(
                res,
                400,
                `wait must be an integer between 0 and ${MAX_TURN_WAIT_SECONDS}`,
                "INVALID_WAIT",
            );
            return true;
        }
        waitForTurn(req, res, id, wait);
        return true;
    }

    // alert-actions T1: the inbox route starts an owner turn and waits for its
    // answer without going through HTTP.
    handlePhoneAgentRoute.startTurn = beginTurn;
    handlePhoneAgentRoute.waitForTurnResult = waitForTurnResult;
    return handlePhoneAgentRoute;
}
