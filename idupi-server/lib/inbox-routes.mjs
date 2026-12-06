// Phone inbox routes (phone-inbox, T1), split out of index.mjs for the same
// reason delivery-routes.mjs exists: index.mjs calls the handler right after
// requireAuth and the handler answers true when the path is ours. Nothing here
// may run before the bearer token is verified upstream.
//
// Analysis is asynchronous and serialized: POST returns 202 while one agent
// process at a time works through the queue, so a burst of notifications never
// spawns a burst of CLIs.

import { statSync } from "node:fs";

import {
    AGENTS,
    AUTO_INTERACTION_INSTRUCTION,
    EFFORTS,
    INTERACTION_UNSUPPORTED_MESSAGE,
    MAX_INTERACTION_INSTRUCTION_CHARS,
    MAX_SUGGESTED_REPLY_CHARS,
    buildReformulateReplyPrompt,
    parseReformulateResult,
    supportsReadOnlyInteraction,
} from "./inbox-agent.mjs";
import {
    DEFAULT_MAX_TEXT_CHARS,
    INBOX_STATES,
    ITEM_ID_PATTERN,
    MAX_APP_LABEL_CHARS,
    MAX_STACK_ITEMS,
    conversationMatchKey,
    isValidAppId,
} from "./inbox-store.mjs";
import {
    PROMOTIONS_APP,
    PROMOTIONS_CONVERSATION,
    PROMOTIONS_SCOPE,
    buildDigestPrompt,
    buildPromotionsDigestPrompt,
    digestInputHash,
    digestKey,
    emptyDigest,
    parseDigestResult,
    parsePromotionsDigestResult,
    promotionsDigestKey,
    selectDigestItems,
} from "./inbox-digest.mjs";
import { conflictsWith } from "./phone-calendar-store.mjs";
import { buildAlertContext, decideAlertRoute } from "./alert-routing.mjs";
import {
    MAX_STYLE_CONVERSATION_CHARS,
    MAX_STYLE_TEXT_CHARS,
    STYLE_SOURCES,
} from "./inbox-style-store.mjs";

const PREFIX = "/api/v1/inbox";
// One notification is a few hundred bytes; 64 KiB covers long mail bodies and
// every field without letting a client buffer an arbitrary payload.
const DEFAULT_MAX_JSON_BYTES = 64 * 1024;
const DEFAULT_LIMIT = 50;
const MAX_LIMIT = 200;
const MAX_ERROR_CHARS = 300;
const MAX_CONVERSATION_CHARS = 200;
const RELATED_CONTEXT_LIMIT = 5;
// notify-flow T1: wait for a conversation to go quiet before analyzing its
// stack. Injectable so tests do not wait 15 s.
const DEFAULT_STACK_DEBOUNCE_MS = 15 * 1000;
// Proactive matching (alerts-flow A4): a shared substring shorter than this
// never selects a project, so "api" and "web" cannot claim every repo.
const PROACTIVE_MIN_TOKEN_CHARS = 4;
// App-facing counts: the first argument of str.slice is a JS index.
const MAX_TEXT_CHARS = DEFAULT_MAX_TEXT_CHARS;

/** B5: bounded VIP context for the classifier prompt (names only). */
const MAX_VIP_CONTEXT_ITEMS = 20;
const MAX_VIP_CONTEXT_CHARS = 80;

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

function parseLimit(raw) {
    if (raw === null || raw === "") return DEFAULT_LIMIT;
    if (!/^\d+$/.test(raw)) return null;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 1 || value > MAX_LIMIT) return null;
    return value;
}

function shortError(err) {
    const text = String(err?.message || err || "analysis failed").replace(/\s+/g, " ").trim();
    return (text || "analysis failed").slice(0, MAX_ERROR_CHARS);
}

function optionalString(value, field) {
    if (value === undefined || value === null || value === "") return "";
    if (typeof value !== "string") {
        throw typedError("INVALID_MESSAGE", `${field} must be a string`);
    }
    return value;
}

/** Required, trimmed conversation name for the digest and bulk-state routes. */
function requiredConversation(body) {
    if (!body || typeof body !== "object" || Array.isArray(body)) {
        throw typedError("INVALID_MESSAGE", "body must be a JSON object");
    }
    const raw = typeof body.conversation === "string" ? body.conversation.trim() : "";
    if (raw.length === 0) {
        throw typedError("INVALID_CONVERSATION", "conversation is required");
    }
    return raw.slice(0, MAX_CONVERSATION_CHARS);
}

/** App id shared by the digest and bulk-state routes. */
function requiredApp(body) {
    if (!body || typeof body !== "object" || Array.isArray(body)) {
        throw typedError("INVALID_MESSAGE", "body must be a JSON object");
    }
    const app = typeof body.app === "string" ? body.app : "";
    if (!isValidAppId(app)) {
        throw typedError(
            "INVALID_APP",
            "app must be an id or package name (letters, digits, _ and ., at most 120)",
        );
    }
    return app;
}

/** Wire shape of a digest record; the cache hash stays server-side. */
function publicDigest(record) {
    return {
        app: record.app,
        conversation: record.conversation,
        scope: record.scope ?? null,
        itemCount: record.itemCount,
        summary: record.summary,
        pendingForOwner: record.pendingForOwner,
        suggestedReply: record.suggestedReply,
        importance: record.importance ?? null,
        status: record.status,
        error: record.error,
        updatedAt: record.updatedAt,
    };
}

function isoFrom(value) {
    const date = value instanceof Date ? value : new Date(value);
    return Number.isNaN(date.getTime()) ? new Date().toISOString() : date.toISOString();
}

/**
 * @param {{
 *   store: ReturnType<import("./inbox-store.mjs").createInboxStore>,
 *   runner: { run: Function },
 *   interactionRunner?: { runInteraction: Function, supports?: Function },
 *   phoneInteraction?: { startTurn: Function, waitForTurnResult: Function } | null,
 *   projects?: () => Array<{ id: string, name?: string, path: string }>,
 *   now?: () => Date | number | string,
 *   openCodeModels?: () => string[] | Promise<string[]>,
 *   maxJsonBytes?: number,
 * }} options
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createInboxRoutes({
    store,
    runner,
    digestStore = null,
    styleStore = null,
    calendarStore = null,
    interactionRunner = null,
    phoneInteraction = null,
    projects = () => [],
    now = () => new Date(),
    openCodeModels = () => [],
    maxJsonBytes = DEFAULT_MAX_JSON_BYTES,
    stackDebounceMs = DEFAULT_STACK_DEBOUNCE_MS,
} = {}) {
    // One agent process at a time. The chain never rejects: analyze() owns its
    // failures and stores them on the item, and a persistence failure must not
    // become an unhandled rejection (Node exits on those by default).
    let queueTail = Promise.resolve();

    /** Conversation keys with a digest queued or running; avoids a second run. */
    const digestJobs = new Set();

    /**
     * Existing events the extracted event overlaps, computed from the latest
     * phone snapshot. No snapshot (or no event) means no warnings, never an
     * error: a missing agenda cannot fail the analysis.
     */
    function calendarEventConflicts(event) {
        if (!event || !calendarStore) return [];
        let snapshot = null;
        try {
            snapshot = calendarStore.getSnapshot();
        } catch {
            return [];
        }
        if (!snapshot) return [];
        try {
            return conflictsWith(event, snapshot.events)
                .map(({ title, start, end }) => ({ title, start, end }))
                .slice(0, 20);
        } catch {
            return [];
        }
    }

    // notify-flow T1: one quiet-timer per app+conversation. A burst of messages
    // resets the timer; when it fires, the newest open item is analyzed with
    // the whole open stack as context.
    const stackTimers = new Map();
    const debounceMs = Number.isFinite(stackDebounceMs) && stackDebounceMs >= 0
        ? stackDebounceMs
        : DEFAULT_STACK_DEBOUNCE_MS;

    function stackKey(app, conversation) {
        return conversationMatchKey(app, conversation);
    }

    function scheduleStackAnalysis(item) {
        if (!item) return;
        const key = stackKey(item.app, item.conversation);
        const pending = stackTimers.get(key);
        if (pending) clearTimeout(pending);
        const timer = setTimeout(() => {
            stackTimers.delete(key);
            enqueueStackAnalysis(item.app, item.conversation);
        }, debounceMs);
        if (timer && typeof timer.unref === "function") timer.unref();
        stackTimers.set(key, timer);
    }

    function enqueueStackAnalysis(app, conversation) {
        queueTail = queueTail
            .then(() => analyzeStack(app, conversation), () => analyzeStack(app, conversation))
            .catch(() => {});
    }

    function stamp() {
        return isoFrom(now());
    }

    /**
     * Analyzes the newest open item of one conversation with the whole open
     * stack as context, then settles the older stack entries without another
     * agent run (notify-flow T1).
     */
    async function analyzeStack(app, conversation) {
        try {
            const stack = store.openByConversation(app, conversation, MAX_STACK_ITEMS);
            if (stack.length === 0) return;
            const newest = stack[stack.length - 1];
            const older = stack.slice(0, -1);
            const config = store.getConfig();
            const styleSamples = styleStore ? styleStore.forPrompt(app, conversation) : [];
            try {
                const result = typeof runner.runStack === "function"
                    ? await runner.runStack(config, { item: newest, stack, styleSamples })
                    : await runner.run(config, newest, stack.slice(-RELATED_CONTEXT_LIMIT));
                const event = result?.event ?? null;
                const ready = store.update(newest.id, {
                    status: "ready",
                    importance: result?.importance ?? null,
                    category: result?.category ?? "",
                    summary: result?.summary ?? "",
                    suggestedReply: result?.suggestedReply ?? "",
                    promotion: result?.promotion === true,
                    technical: result?.technical === true,
                    projectHint: result?.projectHint ?? "",
                    event,
                    eventConflicts: calendarEventConflicts(event),
                    error: null,
                    updatedAt: stamp(),
                });
                for (const entry of older) {
                    try {
                        store.update(entry.id, {
                            status: "ready",
                            supersededBy: newest.id,
                            error: null,
                            updatedAt: stamp(),
                        });
                    } catch {
                        // One entry failing to settle must not undo the stack.
                    }
                }
                // Drop any STALE cached digest so itemWithDigest never masks
                // the freshly analyzed stack summary or updated suggestedReply,
                // while preserving a fresh digest that already matches this stack.
                if (digestStore) {
                    try {
                        const cached = digestStore.get(app, conversation);
                        const currentHash = digestInputHash(selectDigestItems(stack));
                        if (cached && cached.inputHash !== currentHash) {
                            digestStore.remove(app, conversation);
                        }
                    } catch {
                        // Stale digest removal is best-effort.
                    }
                }
                // alerts-flow A4: a ready high technical alert with no work on
                // it yet may get its investigation started by itself.
                if (ready) {
                    try {
                        maybeStartProactiveInteraction(ready, config);
                    } catch {
                        // Proactive work is a bonus; the analysis already landed.
                    }
                }
            } catch (err) {
                const message = shortError(err);
                try {
                    store.update(newest.id, {
                        status: "failed",
                        error: message,
                        updatedAt: stamp(),
                    });
                } catch {
                    // The in-memory item still shows "analyzing".
                }
                for (const entry of older) {
                    try {
                        store.update(entry.id, {
                            status: "failed",
                            error: message,
                            supersededBy: newest.id,
                            updatedAt: stamp(),
                        });
                    } catch {
                        // One entry failing to settle must not undo the stack.
                    }
                }
            }
        } catch {
            // Fire-and-forget: one broken item must never stall the queue.
        }
    }

    async function createMessage(req, res) {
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
            sendError(res, 400, "body must be a JSON object", "INVALID_MESSAGE");
            return;
        }

        const app = typeof body.app === "string" ? body.app : "";
        if (!isValidAppId(app)) {
            sendError(
                res,
                400,
                "app must be an id or package name (letters, digits, _ and ., at most 120)",
                "INVALID_APP",
            );
            return;
        }
        const text = typeof body.text === "string" ? body.text : "";
        if (text.trim().length === 0) {
            sendError(res, 400, "text is required", "INVALID_TEXT");
            return;
        }
        if (text.length > MAX_TEXT_CHARS) {
            sendError(res, 400, `text exceeds ${MAX_TEXT_CHARS} characters`, "INVALID_TEXT");
            return;
        }
        const notificationKey = typeof body.notificationKey === "string"
            ? body.notificationKey.trim()
            : "";
        if (notificationKey.length === 0) {
            sendError(res, 400, "notificationKey is required", "INVALID_NOTIFICATION_KEY");
            return;
        }
        if (body.postedAt !== undefined && body.postedAt !== null) {
            if (typeof body.postedAt !== "string" || Number.isNaN(Date.parse(body.postedAt))) {
                sendError(res, 400, "postedAt must be an ISO date", "INVALID_POSTED_AT");
                return;
            }
        }
        // inbox-management T4: a silenced conversation uploads with
        // digestOnly so the per-message agent never runs for it.
        if (body.digestOnly !== undefined && typeof body.digestOnly !== "boolean") {
            sendError(res, 400, "digestOnly must be a boolean", "INVALID_MESSAGE");
            return;
        }
        // notify-flow T1: the phone sends MessagingStyle.isGroupConversation.
        if (body.isGroup !== undefined && typeof body.isGroup !== "boolean") {
            sendError(res, 400, "isGroup must be a boolean", "INVALID_MESSAGE");
            return;
        }
        // notify-flow T10: the owner's own line, stored as a style sample.
        if (body.fromOwner !== undefined && typeof body.fromOwner !== "boolean") {
            sendError(res, 400, "fromOwner must be a boolean", "INVALID_MESSAGE");
            return;
        }
        // B5: the phone may send the owner's VIP names as classifier context.
        let vipContext = [];
        if (body.vipContext !== undefined && body.vipContext !== null) {
            if (!Array.isArray(body.vipContext)) {
                sendError(res, 400, "vipContext must be an array", "INVALID_MESSAGE");
                return;
            }
            if (body.vipContext.length > MAX_VIP_CONTEXT_ITEMS) {
                sendError(
                    res,
                    400,
                    `vipContext exceeds ${MAX_VIP_CONTEXT_ITEMS} items`,
                    "INVALID_MESSAGE",
                );
                return;
            }
            vipContext = body.vipContext
                .filter((entry) => typeof entry === "string")
                .map((entry) => entry.trim().slice(0, MAX_VIP_CONTEXT_CHARS))
                .filter((entry) => entry.length > 0);
        }

        let input;
        try {
            input = {
                app,
                appLabel: optionalString(body.appLabel, "appLabel")
                    .trim()
                    .slice(0, MAX_APP_LABEL_CHARS),
                packageName: optionalString(body.packageName, "packageName"),
                sender: optionalString(body.sender, "sender"),
                conversation: optionalString(body.conversation, "conversation"),
                text,
                postedAt: body.postedAt ?? null,
                notificationKey,
                digestOnly: body.digestOnly === true,
                isGroup: body.isGroup === true,
                vipContext,
            };
        } catch (err) {
            sendError(res, 400, (err && err.message) || "invalid message", "INVALID_MESSAGE");
            return;
        }

        // notify-flow T10: an owner line never becomes an alert. It teaches the
        // owner's voice for this contact instead.
        if (body.fromOwner === true) {
            if (!styleStore) {
                sendError(res, 503, "style samples are not configured", "STYLE_UNAVAILABLE");
                return;
            }
            try {
                styleStore.add({
                    app,
                    conversation: input.conversation,
                    text,
                    sentAt: input.postedAt,
                    source: "notification",
                });
            } catch (err) {
                sendError(
                    res,
                    400,
                    (err && err.message) || "invalid style sample",
                    "INVALID_STYLE_SAMPLE",
                );
                return;
            }
            sendJson(res, 200, { styleSample: true });
            return;
        }

        let stored;
        try {
            stored = store.add(input);
        } catch (err) {
            sendError(res, 500, shortError(err), "INTERNAL");
            return;
        }

        if (stored.created) {
            // Only explicitly silenced conversations (`digestOnly`) skip the
            // debounced stack analysis; both 1:1 chats and non-silenced groups
            // batch bursts and auto-update summaries and suggestions with context.
            if (input.digestOnly !== true) {
                scheduleStackAnalysis(stored.item);
            }
            sendJson(res, 202, { item: stored.item });
            return;
        }
        // Dedup: same notificationKey and same text already exists.
        sendJson(res, 200, { item: stored.item });
    }

    // --- Conversation digest (inbox-management T4) ---

    /** Sends one JSON body back, mapping transport/shape errors to 4xx. */
    async function readDigestBody(req, res) {
        try {
            const body = await readJsonBody(req, maxJsonBytes);
            if (!body || typeof body !== "object" || Array.isArray(body)) {
                sendError(res, 400, "body must be a JSON object", "INVALID_MESSAGE");
                return null;
            }
            return body;
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
            } else {
                sendError(res, 400, (err && err.message) || "invalid body", "BAD_REQUEST");
            }
            return null;
        }
    }

    /**
     * Runs one digest job and stores its result. Shared by the per-conversation
     * digest and the promotions digest (alerts-flow A2); [parse] receives the
     * agent id and stdout so the promotions parser can force an empty reply.
     */
    async function runDigestJob({
        app,
        conversation,
        scope = null,
        key,
        buildPrompt,
        items,
        parse,
        inputHash,
    }) {
        try {
            const config = store.getConfig();
            try {
                if (typeof runner?.runPrompt !== "function") {
                    throw new Error("agent runner cannot run digests");
                }
                const prompt = buildPrompt();
                const stdout = await runner.runPrompt(config, prompt);
                const parsed = parse(config.agent, stdout);
                digestStore.set(app, conversation, {
                    scope,
                    itemCount: items.length,
                    summary: parsed.summary,
                    pendingForOwner: parsed.pendingForOwner,
                    suggestedReply: parsed.suggestedReply,
                    importance: parsed.importance,
                    status: "ready",
                    error: null,
                    updatedAt: stamp(),
                    inputHash,
                });
            } catch (err) {
                digestStore.set(app, conversation, {
                    scope,
                    itemCount: items.length,
                    summary: "",
                    pendingForOwner: [],
                    suggestedReply: "",
                    importance: "medium",
                    status: "failed",
                    error: shortError(err),
                    updatedAt: stamp(),
                    inputHash,
                });
            }
        } catch {
            // A persistence failure must not stall the serial queue.
        } finally {
            digestJobs.delete(key);
        }
    }

    function enqueueDigestJob(run) {
        queueTail = queueTail
            .then(run, run)
            .catch(() => {});
    }

    function enqueueDigest(app, conversation, inputHash, items) {
        const isGroup = Array.isArray(items) && items.some((item) => item?.isGroup === true);
        enqueueDigestJob(() => runDigestJob({
            app,
            conversation,
            key: digestKey(app, conversation),
            buildPrompt: () => buildDigestPrompt({
                app,
                conversation,
                items,
                isGroup,
                styleSamples: styleStore ? styleStore.forPrompt(app, conversation) : [],
            }),
            items,
            parse: parseDigestResult,
            inputHash,
        }));
    }

    /**
     * One digest over all open promotions, regardless of app (alerts-flow A2).
     * It shares the serial queue, the caps and the hash cache with the
     * conversation digest; only the prompt and the forced empty reply differ.
     */
    function enqueuePromotionsDigest(inputHash, items) {
        enqueueDigestJob(() => runDigestJob({
            app: PROMOTIONS_APP,
            conversation: PROMOTIONS_CONVERSATION,
            scope: PROMOTIONS_SCOPE,
            key: promotionsDigestKey(),
            buildPrompt: () => buildPromotionsDigestPrompt({ items }),
            items,
            parse: parsePromotionsDigestResult,
            inputHash,
        }));
    }

    /**
     * Shared cache/queue contract of every digest scope. Returns whether a run
     * started (and the digest to show) instead of writing HTTP itself, so the
     * on-demand route and the group scheduler share one code path.
     */
    function startDigest({ app, conversation, scope = null, key, items, enqueue }) {
        if (!digestStore) throw new Error("digest is not configured");
        const selected = selectDigestItems(items);
        const inputHash = digestInputHash(selected);

        let cached = null;
        try {
            cached = digestStore.get(app, conversation);
        } catch {
            cached = null;
        }
        if (cached && cached.inputHash === inputHash && cached.status === "ready") {
            return { started: false, reason: "fresh", digest: cached };
        }
        // Analyzing, or a job for this exact snapshot already queued behind
        // the analysis queue: report that state instead of stacking a run.
        if (
            cached &&
            cached.inputHash === inputHash &&
            (cached.status === "analyzing" || digestJobs.has(key))
        ) {
            return { started: false, reason: "running", digest: cached };
        }

        const analyzing = {
            app,
            conversation,
            scope,
            itemCount: selected.length,
            summary: "",
            pendingForOwner: [],
            suggestedReply: "",
            importance: "medium",
            status: "analyzing",
            error: null,
            updatedAt: stamp(),
            inputHash,
        };
        digestStore.set(app, conversation, analyzing);
        digestJobs.add(key);
        enqueue(inputHash, selected);
        return { started: true, reason: "started", digest: analyzing };
    }

    /**
     * Digest staleness for the group scheduler: a ready digest whose input hash
     * still matches the open item ids+texts is fresh; everything else (missing,
     * failed, analyzing, or new/closed messages) is stale.
     */
    function digestIsStale(app, conversation, items) {
        const selected = selectDigestItems(items);
        const inputHash = digestInputHash(selected);
        let cached = null;
        try {
            cached = digestStore ? digestStore.get(app, conversation) : null;
        } catch {
            cached = null;
        }
        return !(cached && cached.status === "ready" && cached.inputHash === inputHash);
    }

    /**
     * notify-flow T1: digest every open group conversation whose digest is
     * stale. The scheduler and the on-demand route share startDigest.
     */
    function runGroupDigests() {
        if (!digestStore) {
            return { ok: false, skipped: "no_digest_store", conversations: 0, started: 0 };
        }
        let conversations = [];
        try {
            conversations = store.openGroupConversations();
        } catch {
            return { ok: false, skipped: "store", conversations: 0, started: 0 };
        }

        let started = 0;
        let skipped = 0;
        let failed = 0;
        const startedKeys = [];
        for (const entry of conversations) {
            if (!Array.isArray(entry.items) || entry.items.length === 0) continue;
            if (!digestIsStale(entry.app, entry.conversation, entry.items)) {
                skipped += 1;
                continue;
            }
            try {
                const outcome = startDigest({
                    app: entry.app,
                    conversation: entry.conversation,
                    key: digestKey(entry.app, entry.conversation),
                    items: entry.items,
                    enqueue: (inputHash, selected) => enqueueDigest(
                        entry.app,
                        entry.conversation,
                        inputHash,
                        selected,
                    ),
                });
                if (outcome.started) {
                    started += 1;
                    startedKeys.push(`${entry.app}|${entry.conversation}`);
                } else {
                    skipped += 1;
                }
            } catch {
                failed += 1;
            }
        }
        return {
            ok: true,
            conversations: conversations.length,
            started,
            skipped,
            failed,
            startedKeys,
        };
    }

    /** Refresh one conversation's digest with its current open items. */
    function enqueueConversationDigest(app, conversation) {
        if (!digestStore) return { started: false, reason: "no_digest_store" };
        const items = store.openByConversation(app, conversation, 200);
        if (items.length === 0) return { started: false, reason: "empty" };
        if (!digestIsStale(app, conversation, items)) {
            return { started: false, reason: "fresh" };
        }
        return startDigest({
            app,
            conversation,
            key: digestKey(app, conversation),
            items,
            enqueue: (inputHash, selected) => enqueueDigest(
                app,
                conversation,
                inputHash,
                selected,
            ),
        });
    }

    /**
     * Shared cache/queue contract of both digest scopes: no items means the
     * cached record is dropped and the empty digest answers; the same input
     * hash answers the cache (200 ready, 202 analyzing/queued); otherwise the
     * request stores "analyzing" and enqueues one run.
     */
    function answerDigest(res, { app, conversation, scope = null, key, items, enqueue, empty }) {
        if (items.length === 0) {
            try {
                digestStore.remove(app, conversation);
            } catch (err) {
                sendError(res, 500, shortError(err), "INTERNAL");
                return;
            }
            sendJson(res, 200, { digest: empty });
            return;
        }

        let outcome;
        try {
            outcome = startDigest({ app, conversation, scope, key, items, enqueue });
        } catch (err) {
            sendError(res, 500, shortError(err), "INTERNAL");
            return;
        }
        sendJson(
            res,
            outcome.started || outcome.reason === "running" ? 202 : 200,
            { digest: publicDigest(outcome.digest) },
        );
    }

    async function postDigest(req, res) {
        if (!digestStore) {
            sendError(res, 503, "digest is not configured", "DIGEST_UNAVAILABLE");
            return;
        }
        const body = await readDigestBody(req, res);
        if (!body) return;

        const scope = body.scope;
        if (scope !== undefined && scope !== null) {
            if (scope !== PROMOTIONS_SCOPE) {
                sendError(res, 400, "scope must be promotions", "INVALID_SCOPE");
                return;
            }
            postPromotionsDigest(res);
            return;
        }

        let app;
        let conversation;
        try {
            app = requiredApp(body);
            conversation = requiredConversation(body);
        } catch (err) {
            sendError(res, 400, err.message, err.code || "INVALID_MESSAGE");
            return;
        }

        answerDigest(res, {
            app,
            conversation,
            key: digestKey(app, conversation),
            items: store.openByConversation(app, conversation),
            enqueue: (inputHash, items) => enqueueDigest(app, conversation, inputHash, items),
            empty: emptyDigest(app, conversation),
        });
    }

    /**
     * Promotions digest request (alerts-flow A2): one summary over every open
     * promotion in every app. Same cache contract as a conversation digest.
     */
    function postPromotionsDigest(res) {
        answerDigest(res, {
            app: PROMOTIONS_APP,
            conversation: PROMOTIONS_CONVERSATION,
            scope: PROMOTIONS_SCOPE,
            key: promotionsDigestKey(),
            items: store.openPromotions(),
            enqueue: enqueuePromotionsDigest,
            empty: emptyDigest(PROMOTIONS_APP, PROMOTIONS_CONVERSATION, 0, PROMOTIONS_SCOPE),
        });
    }

    function getDigest(req, res) {
        if (!digestStore) {
            sendError(res, 503, "digest is not configured", "DIGEST_UNAVAILABLE");
            return;
        }
        const rawScope = queryValue(req, "scope");
        if (rawScope !== null) {
            if (rawScope !== PROMOTIONS_SCOPE) {
                sendError(res, 400, "scope must be promotions", "INVALID_SCOPE");
                return;
            }
            getPromotionsDigest(res);
            return;
        }
        const rawApp = queryValue(req, "app") ?? "";
        if (!isValidAppId(rawApp)) {
            sendError(res, 400, "app must be an id or package name", "INVALID_APP");
            return;
        }
        const conversation = (queryValue(req, "conversation") ?? "").trim()
            .slice(0, MAX_CONVERSATION_CHARS);
        if (conversation.length === 0) {
            sendError(res, 400, "conversation is required", "INVALID_CONVERSATION");
            return;
        }

        let stored = null;
        try {
            stored = digestStore.get(rawApp, conversation);
        } catch {
            stored = null;
        }
        if (stored) {
            sendJson(res, 200, { digest: publicDigest(stored) });
            return;
        }
        const openCount = store.openByConversation(rawApp, conversation).length;
        sendJson(res, 200, { digest: emptyDigest(rawApp, conversation, openCount) });
    }

    function getPromotionsDigest(res) {
        let stored = null;
        try {
            stored = digestStore.get(PROMOTIONS_APP, PROMOTIONS_CONVERSATION);
        } catch {
            stored = null;
        }
        if (stored) {
            sendJson(res, 200, { digest: publicDigest(stored) });
            return;
        }
        const openCount = store.openPromotions().length;
        sendJson(res, 200, {
            digest: emptyDigest(
                PROMOTIONS_APP,
                PROMOTIONS_CONVERSATION,
                openCount,
                PROMOTIONS_SCOPE,
            ),
        });
    }

    // Per-conversation lock so double-swiping reformulate never spawns parallel CLIs.
    const reformulatingKeys = new Set();

    async function postReformulateReply(req, res) {
        const body = await readDigestBody(req, res);
        if (!body) return;

        let app;
        let conversation;
        try {
            app = requiredApp(body);
            conversation = requiredConversation(body);
        } catch (err) {
            sendError(res, 400, err.message, err.code || "INVALID_MESSAGE");
            return;
        }

        const currentReply = typeof body.currentReply === "string"
            ? body.currentReply.trim().slice(0, MAX_SUGGESTED_REPLY_CHARS)
            : "";
        if (currentReply.length === 0) {
            sendError(res, 400, "currentReply is required", "INVALID_REPLY");
            return;
        }
        const previousReplies = Array.isArray(body.previousReplies)
            ? body.previousReplies
                .filter((entry) => typeof entry === "string")
                .map((entry) => entry.trim().slice(0, MAX_SUGGESTED_REPLY_CHARS))
                .filter((entry) => entry.length > 0)
                .slice(0, 5)
            : [];

        const lockKey = stackKey(app, conversation);
        if (reformulatingKeys.has(lockKey)) {
            sendError(res, 409, "reformulation already in progress", "REFORMULATE_IN_PROGRESS");
            return;
        }

        const messages = typeof store.recentByConversation === "function"
            ? store.recentByConversation(app, conversation, MAX_STACK_ITEMS)
            : store.openByConversation(app, conversation, MAX_STACK_ITEMS);
        const latest = messages[messages.length - 1] ?? null;
        const styleSamples = styleStore ? styleStore.forPrompt(app, conversation) : [];
        const config = store.getConfig();

        reformulatingKeys.add(lockKey);
        try {
            let result;
            if (typeof runner?.runReformulate === "function") {
                result = await runner.runReformulate(config, {
                    app,
                    appLabel: latest?.appLabel ?? "",
                    conversation,
                    messages,
                    currentReply,
                    previousReplies,
                    styleSamples,
                    isGroup: messages.some((entry) => entry?.isGroup === true),
                });
            } else if (typeof runner?.runPrompt === "function") {
                const prompt = buildReformulateReplyPrompt({
                    app,
                    appLabel: latest?.appLabel ?? "",
                    conversation,
                    messages,
                    currentReply,
                    previousReplies,
                    styleSamples,
                    isGroup: messages.some((entry) => entry?.isGroup === true),
                });
                const stdout = await runner.runPrompt(config, prompt);
                result = parseReformulateResult(config.agent, stdout);
            } else {
                sendError(res, 503, "reformulate is not configured", "REFORMULATE_UNAVAILABLE");
                return;
            }

            const suggestedReply = String(result?.suggestedReply ?? "").trim();
            if (!suggestedReply) {
                sendError(res, 502, "agent returned an empty reply", "REFORMULATE_FAILED");
                return;
            }

            // Keep the newest open item in sync when the conversation is still open.
            const open = store.openByConversation(app, conversation, MAX_STACK_ITEMS);
            const newestOpen = open[open.length - 1];
            if (newestOpen) {
                try {
                    store.update(newestOpen.id, { suggestedReply, updatedAt: stamp() });
                } catch {
                    // Best-effort sync; returning the reformulated reply still succeeds.
                }
            }
            sendJson(res, 200, { suggestedReply });
        } catch (err) {
            sendError(res, 502, shortError(err), "REFORMULATE_FAILED");
        } finally {
            reformulatingKeys.delete(lockKey);
        }
    }

    async function postConversationState(req, res) {
        const body = await readDigestBody(req, res);
        if (!body) return;

        let app;
        let conversation;
        try {
            app = requiredApp(body);
            conversation = requiredConversation(body);
        } catch (err) {
            sendError(res, 400, err.message, err.code || "INVALID_MESSAGE");
            return;
        }
        const state = body.state;
        if (state !== "handled" && state !== "dismissed") {
            sendError(res, 400, "state must be handled or dismissed", "INVALID_STATE");
            return;
        }

        let closed;
        try {
            closed = store.closeConversation(app, conversation, state, stamp());
        } catch (err) {
            sendError(res, 400, (err && err.message) || "invalid state", "INVALID_STATE");
            return;
        }
        // Closing every open item leaves nothing to summarize: the cached
        // digest (and any prompt text it may hold) is dropped.
        if (digestStore) {
            try {
                digestStore.remove(app, conversation);
            } catch {
                // The state change already happened; a stale digest is pruned
                // on the next request or restart.
            }
        }
        sendJson(res, 200, { closed: closed.length, items: closed });
    }

    /**
     * Closes every open promotion item in one write (alerts-flow A2) and drops
     * the cached promotions digest: nothing is left to summarize.
     */
    async function postPromotionsState(req, res) {
        const body = await readDigestBody(req, res);
        if (!body) return;

        const state = body.state;
        if (state !== "handled" && state !== "dismissed") {
            sendError(res, 400, "state must be handled or dismissed", "INVALID_STATE");
            return;
        }

        let closed;
        try {
            closed = store.closePromotions(state, stamp());
        } catch (err) {
            sendError(res, 400, (err && err.message) || "invalid state", "INVALID_STATE");
            return;
        }
        if (digestStore) {
            try {
                digestStore.remove(PROMOTIONS_APP, PROMOTIONS_CONVERSATION);
            } catch {
                // The state change already happened; a stale digest is pruned
                // on the next request or restart.
            }
        }
        sendJson(res, 200, { closed: closed.length, items: closed });
    }

    /**
     * notify-flow T1: attach the conversation's latest ready digest to every
     * item the app lists. `stackCount` comes from the store.
     */
    function itemWithDigest(item) {
        if (!digestStore) return item;
        let digest = null;
        try {
            digest = digestStore.get(item.app, item.conversation);
        } catch {
            digest = null;
        }
        if (!digest || digest.status !== "ready" || !digest.summary) return item;
        return {
            ...item,
            digestSummary: digest.summary,
            digestSuggestedReply: digest.suggestedReply,
            digestImportance: digest.importance ?? null,
        };
    }

    function listMessages(req, res) {
        const limit = parseLimit(queryValue(req, "limit"));
        if (limit === null) {
            sendError(res, 400, `limit must be an integer between 1 and ${MAX_LIMIT}`, "INVALID_LIMIT");
            return;
        }
        sendJson(res, 200, { items: store.list({ limit }).map(itemWithDigest) });
    }

    // --- Delete notices (round 2) ----------------------------------------

    /** Deletes one notice: 200 {removed:1} or 404 when unknown. */
    function deleteMessage(req, res, id) {
        if (!ITEM_ID_PATTERN.test(id)) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
        let removed = null;
        try {
            removed = store.remove(id);
        } catch (err) {
            sendError(res, 500, shortError(err), "INTERNAL");
            return;
        }
        if (!removed) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
        sendJson(res, 200, { removed: 1 });
    }

    /** Deletes every notice: 200 {removed:n}. */
    function deleteAllMessages(req, res) {
        let removed = [];
        try {
            removed = store.removeAll();
        } catch (err) {
            sendError(res, 500, shortError(err), "INTERNAL");
            return;
        }
        const count = Array.isArray(removed) ? removed.length : 0;
        sendJson(res, 200, { removed: count });
    }

    // --- Owner style samples (notify-flow T10) ---------------------------

    async function postStyleSample(req, res) {
        if (!styleStore) {
            sendError(res, 503, "style samples are not configured", "STYLE_UNAVAILABLE");
            return;
        }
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
            sendError(res, 400, "body must be a JSON object", "INVALID_MESSAGE");
            return;
        }

        const app = typeof body.app === "string" ? body.app : "";
        if (!isValidAppId(app)) {
            sendError(
                res,
                400,
                "app must be an id or package name (letters, digits, _ and ., at most 120)",
                "INVALID_APP",
            );
            return;
        }
        const text = typeof body.text === "string" ? body.text : "";
        if (text.trim().length === 0) {
            sendError(res, 400, "text is required", "INVALID_TEXT");
            return;
        }
        if (text.length > MAX_STYLE_TEXT_CHARS) {
            sendError(
                res,
                400,
                `text exceeds ${MAX_STYLE_TEXT_CHARS} characters`,
                "INVALID_TEXT",
            );
            return;
        }
        if (body.conversation !== undefined && typeof body.conversation !== "string") {
            sendError(res, 400, "conversation must be a string", "INVALID_CONVERSATION");
            return;
        }
        const conversation = (body.conversation ?? "")
            .slice(0, MAX_STYLE_CONVERSATION_CHARS);
        if (body.sentAt !== undefined && body.sentAt !== null) {
            if (typeof body.sentAt !== "string" || Number.isNaN(Date.parse(body.sentAt))) {
                sendError(res, 400, "sentAt must be an ISO date", "INVALID_SENT_AT");
                return;
            }
        }
        const source = body.source === undefined ? "notification" : body.source;
        if (!STYLE_SOURCES.includes(source)) {
            sendError(
                res,
                400,
                "source must be one of: " + STYLE_SOURCES.join(", "),
                "INVALID_SOURCE",
            );
            return;
        }

        let result;
        try {
            result = styleStore.add({
                app,
                conversation,
                text,
                sentAt: body.sentAt ?? null,
                source,
            });
        } catch (err) {
            sendError(
                res,
                400,
                (err && err.message) || "invalid style sample",
                "INVALID_STYLE_SAMPLE",
            );
            return;
        }
        sendJson(res, result.created ? 201 : 200, {
            sample: result.sample,
            duplicate: !result.created,
        });
    }

    function getStyleSamples(req, res) {
        if (!styleStore) {
            sendError(res, 503, "style samples are not configured", "STYLE_UNAVAILABLE");
            return;
        }
        const app = queryValue(req, "app") ?? "";
        if (!isValidAppId(app)) {
            sendError(res, 400, "app must be an id or package name", "INVALID_APP");
            return;
        }
        const conversation = (queryValue(req, "conversation") ?? "")
            .trim()
            .slice(0, MAX_STYLE_CONVERSATION_CHARS);
        if (conversation.length === 0) {
            sendError(res, 400, "conversation is required", "INVALID_CONVERSATION");
            return;
        }
        const counts = styleStore.counts(app, conversation);
        const samples = styleStore.recentFor(app, conversation, 5).map((sample) => ({
            text: sample.text,
            sentAt: sample.sentAt,
            source: sample.source,
            receivedAt: sample.receivedAt,
        }));
        sendJson(res, 200, { app, conversation, counts, samples });
    }

    async function changeState(req, res, id) {
        if (!ITEM_ID_PATTERN.test(id)) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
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
        const state = body && typeof body === "object" ? body.state : undefined;
        if (!INBOX_STATES.includes(state)) {
            sendError(res, 400, "state must be one of: " + INBOX_STATES.join(", "), "INVALID_STATE");
            return;
        }

        let item;
        try {
            item = store.update(id, { state, updatedAt: stamp() });
        } catch (err) {
            sendError(res, 400, (err && err.message) || "invalid state", "INVALID_STATE");
            return;
        }
        if (!item) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }

        // notify-flow T8: marking the newest item handled/replied must close the
        // WHOLE open stack of that chat, superseded entries included, so a
        // conversation never stays half-open.
        let closed = 0;
        if (state === "handled" || state === "replied") {
            try {
                closed = store.closeConversation(
                    item.app,
                    item.conversation,
                    state,
                    stamp(),
                ).length;
            } catch {
                closed = 0;
            }
            if (digestStore) {
                try {
                    digestStore.remove(item.app, item.conversation);
                } catch {
                    // The items are closed; a stale digest is pruned on restart.
                }
            }
        }
        sendJson(res, 200, { item, closed });
    }

    function retryAnalysis(req, res, id) {
        if (!ITEM_ID_PATTERN.test(id)) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
        const existing = store.get(id);
        if (!existing) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
        // notify-flow T1: a group never runs per message; retry refreshes the
        // conversation digest instead.
        if (existing.isGroup === true) {
            try {
                enqueueConversationDigest(existing.app, existing.conversation);
            } catch {
                // The group timer will try again; the item still stands.
            }
            sendJson(res, 202, { item: existing });
            return;
        }
        let item;
        try {
            item = store.update(id, {
                status: "analyzing",
                error: null,
                updatedAt: stamp(),
            });
        } catch (err) {
            sendError(res, 500, shortError(err), "INTERNAL");
            return;
        }
        // Analyze the whole open stack of this conversation immediately.
        enqueueStackAnalysis(existing.app, existing.conversation);
        sendJson(res, 202, { item });
    }

    // --- Interactuar (alerts-flow A3) ------------------------------------

    // One investigation at a time, on its own chain: a job that may last five
    // minutes must not block incoming notification analysis. The chain never
    // rejects; runInteractionJob owns its failures and stores them on the item.
    let interactionTail = Promise.resolve();

    // Per-item generation. A new interaction replaces the previous one, and a
    // superseded job's late answer is discarded instead of overwriting it.
    const interactionTokens = new Map();

    function interactionShape({
        status,
        instruction,
        project = null,
        answer = "",
        startedAt = null,
        finishedAt = null,
        error = null,
        auto = false,
        turnId = null,
    }) {
        return {
            status,
            instruction,
            projectId: project?.id ?? null,
            projectName: project?.name ?? null,
            answer,
            startedAt,
            finishedAt,
            error,
            auto: auto === true,
            // alert-actions T2: the phone-agent turn that runs a phone-routed
            // alert instruction. Null for PC investigations and older items.
            turnId: typeof turnId === "string" && turnId.trim().length > 0
                ? turnId.trim()
                : null,
        };
    }

    /** One investigation. Failures become short safe text on the item. */
    async function runInteractionJob({ id, token, instruction, project, startedAt, auto = false }) {
        try {
            // A newer interaction replaced this one while it waited in the
            // queue: do not read the item and do not spawn a process for it.
            if (interactionTokens.get(id) !== token) return;
            const item = store.get(id);
            if (!item) return;
            const config = store.getConfig();
            try {
                const answer = await interactionRunner.runInteraction(config, {
                    item,
                    instruction,
                    project,
                });
                if (interactionTokens.get(id) !== token) return;
                store.update(id, {
                    interaction: interactionShape({
                        status: "done",
                        instruction,
                        project,
                        answer: String(answer ?? ""),
                        startedAt,
                        finishedAt: stamp(),
                        auto,
                    }),
                    updatedAt: stamp(),
                });
            } catch (err) {
                if (interactionTokens.get(id) !== token) return;
                try {
                    store.update(id, {
                        interaction: interactionShape({
                            status: "failed",
                            instruction,
                            project,
                            startedAt,
                            finishedAt: stamp(),
                            error: shortError(err),
                            auto,
                        }),
                        updatedAt: stamp(),
                    });
                } catch {
                    // The JSON file could not be written; the in-memory
                    // interaction still shows "running" and can be retried.
                }
            }
        } catch {
            // Fire-and-forget: one broken item must never stall the queue.
        }
    }

    /**
     * Runs one alert instruction on the phone as an owner turn (alert-actions
     * T1) and stores the turn's final answer where the PC answer goes today.
     *
     * The turn itself is started synchronously by the route so its id is in the
     * 202 response and in every polled item; this job only waits for its
     * result.
     */
    async function runPhoneInteractionJob({ id, token, instruction, startedAt, turnId }) {
        try {
            if (interactionTokens.get(id) !== token) return;

            let finished;
            try {
                finished = await phoneInteraction.waitForTurnResult(turnId);
            } catch (err) {
                if (interactionTokens.get(id) !== token) return;
                try {
                    store.update(id, {
                        interaction: interactionShape({
                            status: "failed",
                            instruction,
                            project: null,
                            startedAt,
                            finishedAt: stamp(),
                            error: shortError(err),
                            turnId,
                        }),
                        updatedAt: stamp(),
                    });
                } catch {
                    // The in-memory interaction still shows "running".
                }
                return;
            }

            if (interactionTokens.get(id) !== token) return;
            store.update(id, {
                interaction: interactionShape({
                    status: "done",
                    instruction,
                    project: null,
                    answer: String(finished?.answer ?? ""),
                    startedAt,
                    finishedAt: stamp(),
                    turnId,
                }),
                // alert-actions follow-up: the phone turn did what the owner
                // asked, so the alert leaves Alertas. A failed turn stays open.
                state: "handled",
                updatedAt: stamp(),
            });
        } catch {
            // Fire-and-forget: one broken item must never stall the queue.
        }
    }

    function enqueueInteraction(job, run = runInteractionJob) {
        interactionTail = interactionTail
            .then(() => run(job), () => run(job))
            .catch(() => {});
    }

    // --- Proactive investigations (alerts-flow A4) -------------------------

    /**
     * Normalizes `name` and paths to the tokens the hint is matched against.
     * Both sides go through the same lowering so a hint typed by the model in
     * any case still meets "IDUPI-server".
     */
    function matchTokens(...values) {
        const tokens = new Set();
        for (const value of values) {
            const text = String(value ?? "").toLowerCase().trim();
            if (text.length > 0) tokens.add(text);
        }
        return tokens;
    }

    /**
     * Whether `hint` names `token`: equality, or a substring covering at least
     * four characters (`api` never matches, `idupi` matches `idupi-server`).
     * The short floor keeps a two-letter token from matching every project.
     */
    function hintMatches(hint, token) {
        if (hint.length === 0 || token.length === 0) return false;
        if (hint === token) return true;
        const shorter = hint.length <= token.length ? hint : token;
        if (shorter.length < PROACTIVE_MIN_TOKEN_CHARS) return false;
        return token.includes(hint) || hint.includes(token);
    }

    /**
     * Picks the one linked project an alert is about, or null. The hint wins;
     * the item text is the fallback for an analysis that named no project.
     * Two matches are ambiguous and skipped: a wrong project would send the
     * agent reading the wrong repository.
     */
    function matchProactiveProject(item) {
        const listed = typeof projects === "function" ? projects() : [];
        if (!Array.isArray(listed) || listed.length === 0) return null;

        const candidates = [
            String(item?.projectHint ?? "").toLowerCase().trim(),
            String(item?.text ?? "").toLowerCase(),
        ].filter((hint) => hint.length > 0);

        const usable = listed.filter((entry) => entry && typeof entry.path === "string");
        for (const hint of candidates) {
            const matches = usable.filter((entry) => {
                const lastSegment = entry.path.split(/[\\/]/).filter(Boolean).pop() ?? "";
                const tokens = matchTokens(entry.name, entry.id, lastSegment);
                for (const token of tokens) {
                    if (hintMatches(hint, token.toLowerCase())) return true;
                }
                return false;
            });
            if (matches.length === 1) {
                const match = matches[0];
                return {
                    id: String(match.id),
                    name: String(match.name ?? match.id),
                    path: String(match.path ?? ""),
                };
            }
            if (matches.length > 1) return null;
        }
        return null;
    }

    /** The registry project as the interaction needs it, or null. */
    function proactiveProjectTarget(entry) {
        if (!entry || entry.path.length === 0) return null;
        let stats = null;
        try {
            stats = statSync(entry.path);
        } catch {
            return null;
        }
        return stats && stats.isDirectory() ? entry : null;
    }

    /**
     * Starts the A4 investigation for a freshly ready item when every gate
     * holds: proactive on, high importance, technical, nothing interactive on
     * the item yet, exactly one linked project and an agent with the read-only
     * profile. Otherwise it does nothing, which is the common case.
     */
    function maybeStartProactiveInteraction(item, config) {
        if (!item || config?.proactive !== true) return;
        if (item.importance !== "high" || item.technical !== true) return;
        if (item.promotion === true) return;
        if (item.interaction) return;
        if (!interactionRunner || typeof interactionRunner.runInteraction !== "function") return;
        const supported = typeof interactionRunner.supports === "function"
            ? interactionRunner.supports(config.agent) === true
            : supportsReadOnlyInteraction(config.agent);
        if (!supported) return;

        const project = proactiveProjectTarget(matchProactiveProject(item));
        if (!project) return;

        const startedAt = stamp();
        const token = (interactionTokens.get(item.id) ?? 0) + 1;
        interactionTokens.set(item.id, token);
        const updated = store.update(item.id, {
            interaction: interactionShape({
                status: "running",
                instruction: AUTO_INTERACTION_INSTRUCTION,
                project,
                startedAt,
                auto: true,
            }),
            updatedAt: startedAt,
        });
        if (!updated) return;
        enqueueInteraction({
            id: item.id,
            token,
            instruction: AUTO_INTERACTION_INSTRUCTION,
            project,
            startedAt,
            auto: true,
        });
    }

    /** Trimmed owner instruction, 1..MAX characters. */
    function requiredInstruction(body) {
        const value = body?.instruction;
        if (value !== undefined && value !== null && typeof value !== "string") {
            throw typedError("INVALID_INSTRUCTION", "instruction must be a string");
        }
        const raw = typeof value === "string" ? value.trim() : "";
        if (raw.length === 0) {
            throw typedError("INVALID_INSTRUCTION", "instruction is required");
        }
        if (raw.length > MAX_INTERACTION_INSTRUCTION_CHARS) {
            throw typedError(
                "INVALID_INSTRUCTION",
                `instruction exceeds ${MAX_INTERACTION_INSTRUCTION_CHARS} characters`,
            );
        }
        return raw;
    }

    /**
     * Optional linked project, resolved by id against the registry the
     * `/api/v1/projects` route serves. The agent's cwd needs a real directory;
     * an unknown id or a missing path is a 400, never a silent fallback.
     */
    function resolveInteractionProject(rawId) {
        if (rawId === undefined || rawId === null || rawId === "") return null;
        if (typeof rawId !== "string") {
            throw typedError("INVALID_PROJECT", "projectId must be a string");
        }
        const id = rawId.trim();
        if (id.length === 0) return null;

        const listed = typeof projects === "function" ? projects() : [];
        const match = Array.isArray(listed)
            ? listed.find((entry) => entry && entry.id === id)
            : null;
        if (!match) {
            throw typedError("INVALID_PROJECT", "project not found");
        }
        const project = {
            id: String(match.id),
            name: String(match.name ?? match.id),
            path: String(match.path ?? ""),
        };
        let stats = null;
        try {
            stats = statSync(project.path);
        } catch {
            stats = null;
        }
        if (!stats) {
            throw typedError("INVALID_PROJECT", "project path is not available");
        }
        if (!stats.isDirectory()) {
            throw typedError("INVALID_PROJECT", "project path is not a directory");
        }
        return project;
    }

    async function interact(req, res, id) {
        if (!ITEM_ID_PATTERN.test(id)) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
        if (!store.get(id)) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }
        if (!interactionRunner || typeof interactionRunner.runInteraction !== "function") {
            sendError(res, 503, "interaction is not configured", "INTERACTION_UNAVAILABLE");
            return;
        }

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
            sendError(res, 400, "body must be a JSON object", "INVALID_MESSAGE");
            return;
        }

        let instruction;
        let project;
        try {
            instruction = requiredInstruction(body);
            project = resolveInteractionProject(body.projectId);
        } catch (err) {
            sendError(res, 400, err.message, err.code || "INVALID_MESSAGE");
            return;
        }

        // alert-actions T1: a phone verb (or no selected project) means the
        // owner wants something done on the phone; otherwise, with a project,
        // the read-only PC investigation runs.
        const route = decideAlertRoute(instruction, project);
        if (route === "phone") {
            if (
                !phoneInteraction ||
                typeof phoneInteraction.startTurn !== "function" ||
                typeof phoneInteraction.waitForTurnResult !== "function"
            ) {
                sendError(res, 503, "phone agent is not available", "PHONE_UNAVAILABLE");
                return;
            }

            const current = store.get(id);
            if (!current) {
                sendError(res, 404, "inbox item not found", "NOT_FOUND");
                return;
            }
            const related = store.related(current, RELATED_CONTEXT_LIMIT);
            const styleSamples = styleStore
                ? styleStore.forPrompt(current.app, current.conversation)
                : [];
            const context = buildAlertContext(current, related, styleSamples);

            const startedAt = stamp();
            const token = (interactionTokens.get(id) ?? 0) + 1;
            interactionTokens.set(id, token);

            // Start the turn before the 202 so its id reaches the phone in the
            // response and in every item poll; the wait runs on the queue.
            let turn;
            try {
                turn = phoneInteraction.startTurn({ text: instruction, context });
            } catch (err) {
                const failed = interactionShape({
                    status: "failed",
                    instruction,
                    project: null,
                    startedAt,
                    finishedAt: stamp(),
                    error: shortError(err),
                });
                try {
                    store.update(id, { interaction: failed, updatedAt: stamp() });
                } catch {
                    // The card still shows the failure returned below.
                }
                sendJson(res, 202, { interaction: failed });
                return;
            }

            let item;
            try {
                item = store.update(id, {
                    interaction: interactionShape({
                        status: "running",
                        instruction,
                        project: null,
                        startedAt,
                        turnId: turn?.id,
                    }),
                    updatedAt: startedAt,
                });
            } catch (err) {
                sendError(res, 500, shortError(err), "INTERNAL");
                return;
            }
            if (!item) {
                sendError(res, 404, "inbox item not found", "NOT_FOUND");
                return;
            }

            enqueueInteraction(
                { id, token, instruction, startedAt, turnId: turn?.id },
                runPhoneInteractionJob,
            );
            sendJson(res, 202, { interaction: item.interaction });
            return;
        }

        const config = store.getConfig();
        const supported = typeof interactionRunner.supports === "function"
            ? interactionRunner.supports(config.agent) === true
            : supportsReadOnlyInteraction(config.agent);
        if (!supported) {
            sendError(res, 400, INTERACTION_UNSUPPORTED_MESSAGE, "INTERACTION_UNSUPPORTED");
            return;
        }

        const startedAt = stamp();
        const token = (interactionTokens.get(id) ?? 0) + 1;
        interactionTokens.set(id, token);

        let item;
        try {
            item = store.update(id, {
                interaction: interactionShape({
                    status: "running",
                    instruction,
                    project,
                    startedAt,
                }),
                updatedAt: startedAt,
            });
        } catch (err) {
            sendError(res, 500, shortError(err), "INTERNAL");
            return;
        }
        if (!item) {
            sendError(res, 404, "inbox item not found", "NOT_FOUND");
            return;
        }

        enqueueInteraction({ id, token, instruction, project, startedAt });
        sendJson(res, 202, { interaction: item.interaction });
    }

    function getConfig(res) {
        const config = store.getConfig();
        sendJson(res, 200, {
            agent: config.agent,
            model: config.model,
            effort: config.effort,
            proactive: config.proactive !== false,
            groupDigestMinutes: config.groupDigestMinutes,
            agents: AGENTS,
            efforts: EFFORTS,
        });
    }

    async function putConfig(req, res) {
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
            sendError(res, 400, "body must be a JSON object", "INVALID_CONFIG");
            return;
        }
        let config;
        try {
            config = store.setConfig(body);
        } catch (err) {
            sendError(res, 400, (err && err.message) || "invalid config", "INVALID_CONFIG");
            return;
        }
        sendJson(res, 200, {
            agent: config.agent,
            model: config.model,
            effort: config.effort,
            proactive: config.proactive !== false,
            groupDigestMinutes: config.groupDigestMinutes,
            agents: AGENTS,
            efforts: EFFORTS,
        });
    }

    async function listModels(req, res) {
        const agent = queryValue(req, "agent") || "opencode";
        if (!AGENTS.includes(agent)) {
            sendError(res, 400, "unknown agent", "INVALID_AGENT");
            return;
        }
        if (agent !== "opencode") {
            // Only the OpenCode catalog is cached by this server today.
            sendJson(res, 200, { models: [] });
            return;
        }
        let models = [];
        try {
            const lines = await openCodeModels();
            models = Array.isArray(lines)
                ? lines.filter((line) => typeof line === "string" && line.length > 0)
                : [];
        } catch {
            models = [];
        }
        sendJson(res, 200, { models });
    }

    // A restart keeps the digest file but the inbox may have changed while the
    // server was off (closed items, pruned items). Drop records that no longer
    // have an open conversation.
    if (digestStore) {
        try {
            const keep = store.openConversationKeys();
            // The promotions record has no conversation of its own: keep it
            // while any open promotion remains (alerts-flow A2).
            if (store.openPromotions(1).length > 0) keep.add(promotionsDigestKey());
            digestStore.pruneExcept(keep);
        } catch {
            // A corrupt digest file is already ignored by the store.
        }
    }

    async function handleInboxRoute(req, res, pathname) {
        if (pathname !== PREFIX && !pathname.startsWith(PREFIX + "/")) return false;
        const parts = pathname.slice(PREFIX.length).split("/").filter(Boolean);
        if (parts.length > 2) return false;

        // Collection: list or delete every notice.
        if (parts.length === 0) {
            if (req.method === "DELETE") {
                deleteAllMessages(req, res);
                return true;
            }
            if (req.method !== "GET" && req.method !== "HEAD") {
                methodNotAllowed(res, "GET, HEAD, DELETE");
                return true;
            }
            listMessages(req, res);
            return true;
        }

        // POST /inbox/messages
        if (parts.length === 1 && parts[0] === "messages") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await createMessage(req, res);
            return true;
        }

        // GET/POST /inbox/style-samples (notify-flow T10)
        if (parts.length === 1 && parts[0] === "style-samples") {
            if (req.method === "POST") {
                await postStyleSample(req, res);
                return true;
            }
            if (req.method === "GET") {
                getStyleSamples(req, res);
                return true;
            }
            methodNotAllowed(res, "GET, POST");
            return true;
        }

        // GET/PUT /inbox/config
        if (parts.length === 1 && parts[0] === "config") {
            if (req.method === "GET") {
                getConfig(res);
                return true;
            }
            if (req.method === "PUT") {
                await putConfig(req, res);
                return true;
            }
            methodNotAllowed(res, "GET, PUT");
            return true;
        }

        // GET /inbox/models?agent=...
        if (parts.length === 1 && parts[0] === "models") {
            if (req.method !== "GET") {
                methodNotAllowed(res, "GET");
                return true;
            }
            await listModels(req, res);
            return true;
        }

        // GET/POST /inbox/digest (inbox-management T4)
        if (parts.length === 1 && parts[0] === "digest") {
            if (req.method === "POST") {
                await postDigest(req, res);
                return true;
            }
            if (req.method === "GET" || req.method === "HEAD") {
                getDigest(req, res);
                return true;
            }
            methodNotAllowed(res, "GET, HEAD, POST");
            return true;
        }

        // POST /inbox/reply/reformulate: generate an alternative suggested reply.
        if (parts.length === 2 && parts[0] === "reply" && parts[1] === "reformulate") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await postReformulateReply(req, res);
            return true;
        }

        // POST /inbox/conversation/state: close every open item of one chat.
        if (parts.length === 2 && parts[0] === "conversation" && parts[1] === "state") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await postConversationState(req, res);
            return true;
        }

        // POST /inbox/promotions/state: close every open promotion (alerts-flow A2).
        if (parts.length === 2 && parts[0] === "promotions" && parts[1] === "state") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await postPromotionsState(req, res);
            return true;
        }

        // POST /inbox/{id}/state and /inbox/{id}/retry
        if (parts.length === 2) {
            const [id, action] = parts;
            if (action === "state") {
                if (req.method !== "POST") {
                    methodNotAllowed(res, "POST");
                    return true;
                }
                await changeState(req, res, id);
                return true;
            }
            if (action === "retry") {
                if (req.method !== "POST") {
                    methodNotAllowed(res, "POST");
                    return true;
                }
                retryAnalysis(req, res, id);
                return true;
            }
            if (action === "interact") {
                if (req.method !== "POST") {
                    methodNotAllowed(res, "POST");
                    return true;
                }
                await interact(req, res, id);
                return true;
            }
        }

        // DELETE /inbox/{id}: remove one notice.
        if (parts.length === 1 && req.method === "DELETE") {
            deleteMessage(req, res, parts[0]);
            return true;
        }

        return false;
    }

    // notify-flow T1: the group digest timer calls this without HTTP.
    handleInboxRoute.runGroupDigests = runGroupDigests;
    // Test/lifecycle seam: cancel pending quiet timers and await the serial
    // queue, so a shutdown or a test cleanup never races an inbox write.
    handleInboxRoute.stop = () => {
        for (const timer of stackTimers.values()) clearTimeout(timer);
        stackTimers.clear();
    };
    handleInboxRoute.drain = () => queueTail;
    return handleInboxRoute;
}
