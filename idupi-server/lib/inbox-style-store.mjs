// Owner style samples (notify-flow T10).
//
// The owner's own lines (MessagingStyle "Tú" messages, compose text and sent
// replies) are how IDUPI learns to write in the owner's voice for one contact:
// vocabulary, slang, swearing level, length, punctuation, emojis and affection.
// They are never inbox items and never alerts.
//
// One JSON file in idupi-server/data (gitignored):
//   inbox-style-samples.json  last 40 samples per app+conversation, last 150
//                             globally. Identical text within 10 minutes is one
//                             sample.
//
// Everything is synchronous like the other stores: a handful of short lines,
// called between route awaits.

import { randomBytes } from "node:crypto";
import { mkdirSync, readFileSync, renameSync, unlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { isValidAppId } from "./inbox-store.mjs";
import { renameWithRetry } from "./atomic-rename.mjs";

export const STYLE_SOURCES = ["notification", "compose", "reply"];
export const MAX_STYLE_TEXT_CHARS = 1000;
export const MAX_STYLE_CONVERSATION_CHARS = 200;

/** Retention: per conversation and globally (oldest dropped first). */
export const MAX_STYLE_SAMPLES_PER_CONVERSATION = 40;
export const MAX_STYLE_SAMPLES_GLOBAL = 150;

/** Identical text for the same chat within this window is one sample. */
export const STYLE_DEDUPE_MS = 10 * 60 * 1000;

/** Prompt budgets. */
export const STYLE_PROMPT_CONVERSATION = 12;
export const STYLE_PROMPT_GLOBAL = 8;
export const STYLE_PROMPT_MIN_CONVERSATION = 3;

const SAMPLES_FILE = "inbox-style-samples.json";

function clone(value) {
    return value && typeof value === "object" ? { ...value } : value;
}

function clip(value, maxChars) {
    const text = typeof value === "string" ? value : String(value ?? "");
    return text.length > maxChars ? text.slice(0, maxChars) : text;
}

function toIso(value, fallback) {
    if (value instanceof Date && !Number.isNaN(value.getTime())) return value.toISOString();
    if (typeof value === "number") {
        const date = new Date(value);
        if (!Number.isNaN(date.getTime())) return date.toISOString();
    }
    if (typeof value === "string") {
        const date = new Date(value);
        if (!Number.isNaN(date.getTime())) return date.toISOString();
    }
    return fallback;
}

/**
 * @param {{
 *   dataDir: string,
 *   now?: (() => Date | number | string) | Date | number | string,
 *   log?: { warn?: Function },
 * }} options
 */
export function createInboxStyleStore({ dataDir, now = () => new Date(), log = console } = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new Error("dataDir is required");
    }

    const filePath = join(dataDir, SAMPLES_FILE);
    /** @type {object[]} insertion order: oldest first */
    let samples = [];
    let tempCounter = 0;

    function clock() {
        return toIso(typeof now === "function" ? now() : now, new Date().toISOString());
    }

    function atomicWrite(payload) {
        mkdirSync(dataDir, { recursive: true });
        tempCounter += 1;
        const tempPath = `${filePath}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, payload, "utf8");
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
    }

    function persist() {
        atomicWrite(JSON.stringify({ version: 1, samples }, null, 2) + "\n");
    }

    function conversationKey(app, conversation) {
        return `${app}\u0000${conversation}`;
    }

    /** Trims the per-conversation and global caps; returns whether it changed. */
    function trim() {
        let changed = false;
        const counts = new Map();
        for (const sample of samples) {
            const key = conversationKey(sample.app, sample.conversation);
            counts.set(key, (counts.get(key) ?? 0) + 1);
        }
        for (const [key, count] of counts) {
            if (count <= MAX_STYLE_SAMPLES_PER_CONVERSATION) continue;
            let toDrop = count - MAX_STYLE_SAMPLES_PER_CONVERSATION;
            samples = samples.filter((sample) => {
                if (toDrop > 0 && conversationKey(sample.app, sample.conversation) === key) {
                    toDrop -= 1;
                    changed = true;
                    return false;
                }
                return true;
            });
        }
        if (samples.length > MAX_STYLE_SAMPLES_GLOBAL) {
            samples.splice(0, samples.length - MAX_STYLE_SAMPLES_GLOBAL);
            changed = true;
        }
        return changed;
    }

    function normalizeSample(raw) {
        if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
        if (!isValidAppId(raw.app)) return null;
        const text = clip(raw.text, MAX_STYLE_TEXT_CHARS);
        if (text.trim().length === 0) return null;
        const receivedAt = toIso(raw.receivedAt, clock());
        return {
            id: typeof raw.id === "string" && raw.id.length > 0
                ? raw.id
                : `sty-${randomBytes(6).toString("hex")}`,
            app: raw.app,
            conversation: clip(raw.conversation, MAX_STYLE_CONVERSATION_CHARS),
            text,
            sentAt: toIso(raw.sentAt, receivedAt),
            source: STYLE_SOURCES.includes(raw.source) ? raw.source : "notification",
            receivedAt,
        };
    }

    function load() {
        let raw;
        try {
            raw = readFileSync(filePath, "utf8");
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.(`[inbox] no se pudo leer ${filePath}: ${err.message}`);
            }
            return;
        }
        let parsed;
        try {
            parsed = JSON.parse(raw);
        } catch {
            log?.warn?.(`[inbox] archivo corrupto, se ignora: ${filePath}`);
            return;
        }
        const listed = Array.isArray(parsed) ? parsed : parsed?.samples;
        if (!Array.isArray(listed)) {
            log?.warn?.("[inbox] archivo de muestras de estilo sin lista, se ignora");
            return;
        }
        samples = listed.map(normalizeSample).filter(Boolean);
        if (trim()) {
            try {
                persist();
            } catch (err) {
                log?.warn?.(`[inbox] no se pudo limpiar ${filePath}: ${err.message}`);
            }
        }
    }

    /**
     * Adds one owner line. Identical text for the same chat within
     * [STYLE_DEDUPE_MS] returns the existing sample instead of a new one.
     *
     * @param {{ app?: string, conversation?: string, text?: string, sentAt?: string | Date | number, source?: string }} input
     * @returns {{ sample: object, created: boolean }}
     */
    function add(input = {}) {
        const app = String(input.app ?? "");
        if (!isValidAppId(app)) throw new Error("invalid app");
        const text = clip(input.text, MAX_STYLE_TEXT_CHARS);
        if (text.trim().length === 0) throw new Error("text is required");
        const source = STYLE_SOURCES.includes(input.source) ? input.source : "notification";
        const conversation = clip(input.conversation, MAX_STYLE_CONVERSATION_CHARS);
        const receivedAt = clock();
        const receivedMs = Date.parse(receivedAt);

        for (let index = samples.length - 1; index >= 0; index -= 1) {
            const candidate = samples[index];
            const candidateMs = Date.parse(candidate.receivedAt);
            if (!Number.isFinite(candidateMs)) continue;
            // Samples are chronological: anything older than the window cannot
            // be a duplicate of this line.
            if (receivedMs - candidateMs > STYLE_DEDUPE_MS) break;
            if (candidate.app !== app || candidate.conversation !== conversation) continue;
            if (candidate.text !== text) continue;
            return { sample: clone(candidate), created: false };
        }

        const sample = {
            id: `sty-${randomBytes(6).toString("hex")}`,
            app,
            conversation,
            text,
            sentAt: toIso(input.sentAt, receivedAt),
            source,
            receivedAt,
        };
        samples.push(sample);
        trim();
        persist();
        return { sample: clone(sample), created: true };
    }

    /** Newest [limit] samples of one app+conversation, oldest first. */
    function recentFor(app, conversation, limit = STYLE_PROMPT_CONVERSATION) {
        const safeLimit = Number.isInteger(limit) && limit > 0 ? limit : STYLE_PROMPT_CONVERSATION;
        return samples
            .filter((sample) => sample.app === app && sample.conversation === conversation)
            .slice(-safeLimit)
            .map(clone);
    }

    /** Newest [limit] samples across every conversation, oldest first. */
    function recentGlobal(limit = STYLE_PROMPT_GLOBAL) {
        const safeLimit = Number.isInteger(limit) && limit > 0 ? limit : STYLE_PROMPT_GLOBAL;
        return samples.slice(-safeLimit).map(clone);
    }

    /** Samples for a prompt: the contact's own lines, or the global fallback. */
    function forPrompt(app, conversation, {
        conversationLimit = STYLE_PROMPT_CONVERSATION,
        globalLimit = STYLE_PROMPT_GLOBAL,
        minConversation = STYLE_PROMPT_MIN_CONVERSATION,
    } = {}) {
        const local = recentFor(app, conversation, conversationLimit);
        if (local.length >= minConversation) return local;
        return recentGlobal(globalLimit);
    }

    function counts(app, conversation) {
        return {
            conversation: samples.filter(
                (sample) => sample.app === app && sample.conversation === conversation,
            ).length,
            global: samples.length,
        };
    }

    load();

    return {
        add,
        recentFor,
        recentGlobal,
        forPrompt,
        counts,
        filePath,
    };
}
