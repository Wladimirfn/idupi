// Updates feed store and service (updates-inbox T1, S1/S2/S9).
//
// idu-pi owns update detection and the update command. This server only
// remembers the last good feed (data/updates.json) so a restart or a failed
// refresh still shows something useful. Writes are atomic (temp file +
// rename), exactly like inbox-store.mjs.
//
// The service keeps the snapshot the routes serve: refresh() is single-flight,
// a failure keeps the last good items and records {code, message}, and the
// onChange hook fires only when the set of (id, latest, status) triples
// changes. T4 uses that hook for the desk SSE badge.

import { mkdirSync, readFileSync, unlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { renameWithRetry } from "./atomic-rename.mjs";

const FEED_FILE = "updates.json";
const REFRESH_TIMEOUT_MS = 120000;
const MAX_ERROR_CHARS = 300;

function emptyFeed() {
    return { items: [], tracked: 0, refreshedAt: null };
}

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function isValidFeed(value) {
    return Boolean(
        value && typeof value === "object" && !Array.isArray(value) &&
        Array.isArray(value.items) &&
        typeof value.tracked === "number" && Number.isFinite(value.tracked),
    );
}

/** Only the persisted fields leave memory; a stray field never round-trips. */
function toStoredFeed(feed) {
    return {
        items: feed.items,
        tracked: feed.tracked,
        refreshedAt: feed.refreshedAt ?? null,
    };
}

/**
 * Order-independent signature of the fields the owner can see change.
 * @param {object[]} items
 */
function feedSignature(items) {
    return items
        .map((item) => [
            String(item?.id ?? ""),
            String(item?.latest ?? ""),
            String(item?.status ?? ""),
        ].join("\u0000"))
        .sort()
        .join("\u0001");
}

function describeError(err) {
    return {
        code: (err && typeof err.code === "string" && err.code) || "UPDATES_REFRESH_FAILED",
        message: String((err && err.message) || "update refresh failed").slice(0, MAX_ERROR_CHARS),
    };
}

/**
 * @param {{
 *   dataDir: string,
 *   log?: { warn?: Function },
 * }} options
 */
export function createUpdatesStore({ dataDir, log = console } = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new TypeError("createUpdatesStore requires dataDir");
    }
    const filePath = join(dataDir, FEED_FILE);
    let tempCounter = 0;

    function load() {
        let raw;
        try {
            raw = readFileSync(filePath, "utf8");
        } catch (err) {
            if (err?.code !== "ENOENT") {
                log?.warn?.(`[updates] could not read the cached feed: ${err?.code || "error"}`);
            }
            return emptyFeed();
        }
        try {
            const parsed = JSON.parse(raw);
            if (!isValidFeed(parsed)) return emptyFeed();
            return toStoredFeed(parsed);
        } catch {
            log?.warn?.("[updates] cached feed is corrupt; starting empty");
            return emptyFeed();
        }
    }

    function save(feed) {
        const payload = toStoredFeed(feed);
        mkdirSync(dataDir, { recursive: true });
        tempCounter += 1;
        const tempPath = `${filePath}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, JSON.stringify(payload, null, 2) + "\n", "utf8");
        try {
            renameWithRetry(tempPath, filePath);
        } catch (err) {
            try {
                unlinkSync(tempPath);
            } catch {
                // The rename already failed; a missing temp file is fine.
            }
            throw err;
        }
        return payload;
    }

    return { load, save, filePath };
}

// --- Settings (updates-inbox T3, S5/S9) ---

const SETTINGS_FILE = "updates-settings.json";
const DEFAULT_SETTINGS = { autoUpdate: false };

/** Only the known fields survive; anything else falls back to the default. */
function normalizeSettings(value) {
    return { autoUpdate: value?.autoUpdate === true };
}

/**
 * data/updates-settings.json, written atomically like the feed.
 *
 * A missing, corrupt or ill-typed file reads as the default (auto-update off):
 * a bad file never blocks the server from starting.
 *
 * @param {{ dataDir: string, log?: { warn?: Function } }} options
 */
export function createUpdatesSettingsStore({ dataDir, log = console } = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new TypeError("createUpdatesSettingsStore requires dataDir");
    }
    const filePath = join(dataDir, SETTINGS_FILE);
    let tempCounter = 0;

    function load() {
        let raw;
        try {
            raw = readFileSync(filePath, "utf8");
        } catch (err) {
            if (err?.code !== "ENOENT") {
                log?.warn?.(`[updates] could not read the settings file: ${err?.code || "error"}`);
            }
            return { ...DEFAULT_SETTINGS };
        }
        try {
            const parsed = JSON.parse(raw);
            if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
                log?.warn?.("[updates] settings file is corrupt; using defaults");
                return { ...DEFAULT_SETTINGS };
            }
            return normalizeSettings(parsed);
        } catch {
            log?.warn?.("[updates] settings file is corrupt; using defaults");
            return { ...DEFAULT_SETTINGS };
        }
    }

    function save(settings) {
        const payload = normalizeSettings(settings);
        mkdirSync(dataDir, { recursive: true });
        tempCounter += 1;
        const tempPath = `${filePath}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, JSON.stringify(payload, null, 2) + "\n", "utf8");
        try {
            renameWithRetry(tempPath, filePath);
        } catch (err) {
            try {
                unlinkSync(tempPath);
            } catch {
                // The rename already failed; a missing temp file is fine.
            }
            throw err;
        }
        return payload;
    }

    return { load, save, filePath };
}

/**
 * Feed snapshot plus refresh lifecycle.
 *
 * @param {{
 *   cli: { runJson: (args: string[], options?: { timeoutMs?: number }) => Promise<object> },
 *   store: ReturnType<typeof createUpdatesStore>,
 *   log?: { warn?: Function },
 *   now?: () => Date,
 *   onChange?: (feed: object) => void,
 * }} options
 */
export function createUpdatesService({ cli, store, log = console, now = () => new Date(), onChange } = {}) {
    if (!cli || typeof cli.runJson !== "function") {
        throw new TypeError("createUpdatesService requires cli.runJson");
    }
    if (!store || typeof store.load !== "function" || typeof store.save !== "function") {
        throw new TypeError("createUpdatesService requires a store");
    }

    const initial = store.load();
    let items = initial.items;
    let tracked = initial.tracked;
    let refreshedAt = initial.refreshedAt;
    let refreshing = false;
    let error = null;
    let inFlight = null;
    const listeners = typeof onChange === "function" ? [onChange] : [];

    function get() {
        return { items, tracked, refreshedAt, refreshing, error };
    }

    /** Subscribes to real feed changes; returns the unsubscribe function. */
    function subscribe(listener) {
        if (typeof listener !== "function") {
            throw new TypeError("subscribe requires a function");
        }
        listeners.push(listener);
        return () => {
            const index = listeners.indexOf(listener);
            if (index >= 0) listeners.splice(index, 1);
        };
    }

    function emitChange() {
        const feed = get();
        for (const listener of listeners) {
            try {
                listener(feed);
            } catch (err) {
                log?.warn?.(`[updates] change listener failed: ${(err && err.message) || "error"}`);
            }
        }
    }

    async function runRefresh() {
        refreshing = true;
        try {
            const feed = await cli.runJson(["updates", "--json"], {
                timeoutMs: REFRESH_TIMEOUT_MS,
            });
            if (!isValidFeed(feed)) {
                throw typedError(
                    "UPDATES_BAD_FEED",
                    "idu-pi updates returned an unexpected feed shape",
                );
            }
            const nextRefreshedAt = now().toISOString();
            const changed = feedSignature(feed.items) !== feedSignature(items);
            store.save({
                items: feed.items,
                tracked: feed.tracked,
                refreshedAt: nextRefreshedAt,
            });
            items = feed.items;
            tracked = feed.tracked;
            refreshedAt = nextRefreshedAt;
            error = null;
            if (changed) emitChange();
        } catch (err) {
            // The last good items stay: a broken idu-pi never empties the inbox.
            error = describeError(err);
        } finally {
            refreshing = false;
        }
    }

    /** Runs (or joins) one refresh. Never rejects: failures land in `error`. */
    function refresh() {
        if (inFlight) return inFlight;
        inFlight = (async () => {
            await runRefresh();
            return get();
        })().finally(() => {
            inFlight = null;
        });
        return inFlight;
    }

    return { get, refresh, subscribe };
}
