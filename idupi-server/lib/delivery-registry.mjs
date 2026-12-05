// Delivery registry (apk-delivery T1, deliveries-everything T1).
//
// The server is where a file is built or downloaded; the phone installs APKs
// and saves or opens everything else. A delivery is a SNAPSHOT: register()
// streams the source file into storeDir while hashing it, so a rebuild that
// replaces the source cannot change the bytes under an in-flight download. The
// index is persisted next to the snapshots (temp file + rename) and reloaded on
// startup; entries whose snapshot disappeared are dropped instead of being
// served as broken downloads.
//
// Every entry carries `kind` (`apk` | `file`) and `mimeType` so the phone knows
// what to do with it. Entries persisted before files were supported have
// neither, nor a stored filename: they are read as APKs and keep `<id>.apk`.
//
// Zero dependencies, node built-ins only, same as the rest of idupi-server.

import { createHash, randomBytes } from "node:crypto";
import {
    createReadStream,
    createWriteStream,
    mkdirSync,
    readFileSync,
    renameSync,
    statSync,
    unlinkSync,
    writeFileSync,
} from "node:fs";
import { stat } from "node:fs/promises";
import { basename, extname, isAbsolute, join } from "node:path";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";
import { renameWithRetry } from "./atomic-rename.mjs";

export const ID_PATTERN = /^dlv-[0-9a-f]{12}$/;
// A stored filename is the id plus an optional sanitized extension; nothing
// else may ever be joined onto storeDir.
const STORED_FILE_PATTERN = /^dlv-[0-9a-f]{12}(\.[a-z0-9]{1,10})?$/;

const DELIVERY_KINDS = new Set(["apk", "file"]);

export const DELIVERY_ERROR_CODES = new Set([
    "INVALID_PATH",
    "INVALID_NAME",
    "NOT_FILE",
    "TOO_LARGE",
    "NOT_FOUND",
]);

const INDEX_FILE = "index.json";
const DEFAULT_MAX_ENTRIES = 10;
const DEFAULT_MAX_BYTES = 4 * 1024 * 1024 * 1024;
const FALLBACK_MIME = "application/octet-stream";
const APK_MIME = "application/vnd.android.package-archive";

const MIME_BY_EXT = new Map([
    ["apk", APK_MIME],
    ["pdf", "application/pdf"],
    ["txt", "text/plain"],
    ["md", "text/markdown"],
    ["csv", "text/csv"],
    ["json", "application/json"],
    ["html", "text/html"],
    ["jpg", "image/jpeg"],
    ["jpeg", "image/jpeg"],
    ["png", "image/png"],
    ["gif", "image/gif"],
    ["webp", "image/webp"],
    ["heic", "image/heic"],
    ["mp4", "video/mp4"],
    ["mov", "video/quicktime"],
    ["mkv", "video/x-matroska"],
    ["webm", "video/webm"],
    ["mp3", "audio/mpeg"],
    ["m4a", "audio/mp4"],
    ["wav", "audio/wav"],
    ["ogg", "audio/ogg"],
    ["zip", "application/zip"],
    ["7z", "application/x-7z-compressed"],
    ["rar", "application/vnd.rar"],
    ["doc", "application/msword"],
    ["docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"],
    ["xls", "application/vnd.ms-excel"],
    ["xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"],
    ["ppt", "application/vnd.ms-powerpoint"],
    ["pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"],
]);

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/**
 * Lowercased extension without the dot when it is safe to use in a filename
 * (`[a-z0-9]{1,10}`), or `""` when the file has none we are willing to keep.
 */
function extensionOf(path) {
    const raw = extname(path).slice(1).toLowerCase();
    return /^[a-z0-9]{1,10}$/.test(raw) ? raw : "";
}

function mimeTypeFor(ext) {
    return MIME_BY_EXT.get(ext) || FALLBACK_MIME;
}

/**
 * UNC (`\\server\share`), device (`\\?\C:\...`, `\\.\...`) and their forward
 * slash spellings are network or device namespaces, not a local file; the
 * registry only ever hands out files the phone can trust came from this PC.
 */
function isUncOrDevicePath(value) {
    return /^[\\/]{2}/.test(value);
}

function toIso(value) {
    if (value instanceof Date) return value.toISOString();
    if (typeof value === "number") {
        const fromNumber = new Date(value);
        return Number.isNaN(fromNumber.getTime())
            ? new Date().toISOString()
            : fromNumber.toISOString();
    }
    if (typeof value === "string") {
        const fromString = new Date(value);
        if (!Number.isNaN(fromString.getTime())) return fromString.toISOString();
    }
    return new Date().toISOString();
}

/**
 * Returns the entry with the fields we serve, or null when the persisted row
 * cannot be trusted. Pre-file rows (no `kind`, no `file`) are APKs stored as
 * `<id>.apk`, which is exactly what that registry version wrote.
 */
function normalizeEntry(candidate) {
    if (!candidate || typeof candidate !== "object") return null;
    const id = String(candidate.id ?? "");
    if (!ID_PATTERN.test(id)) return null;
    if (typeof candidate.name !== "string" || candidate.name.length === 0) return null;
    if (!Number.isInteger(candidate.size) || candidate.size <= 0) return null;
    if (!/^[0-9a-f]{64}$/.test(String(candidate.sha256 ?? ""))) return null;
    if (typeof candidate.sourcePath !== "string" || candidate.sourcePath.length === 0) return null;
    if (!Number.isFinite(Date.parse(String(candidate.createdAt ?? "")))) return null;

    let file = `${id}.apk`;
    let kind = "apk";
    let mimeType = APK_MIME;

    if (candidate.kind !== undefined || candidate.file !== undefined) {
        if (!DELIVERY_KINDS.has(candidate.kind)) return null;
        const stored = String(candidate.file ?? "");
        if (
            !STORED_FILE_PATTERN.test(stored) ||
            (stored !== id && !stored.startsWith(`${id}.`))
        ) {
            return null;
        }
        file = stored;
        kind = candidate.kind;
        // The value is served as a header, so a hand-edited index must not be
        // able to smuggle a CRLF or a comma into it.
        mimeType = typeof candidate.mimeType === "string" &&
            /^[a-z0-9][a-z0-9!#$&^_.+-]*\/[a-z0-9][a-z0-9!#$&^_.+-]*$/i.test(candidate.mimeType)
            ? candidate.mimeType
            : mimeTypeFor(extensionOf(stored));
    }

    return {
        id,
        name: candidate.name,
        kind,
        mimeType,
        file,
        size: candidate.size,
        sha256: candidate.sha256,
        sourcePath: candidate.sourcePath,
        createdAt: candidate.createdAt,
    };
}

function safeUnlink(path) {
    try {
        unlinkSync(path);
    } catch {
        /* already gone: the point of cleanup is only that it is not there */
    }
}

/**
 * Streams `sourcePath` into `destPath` with `flags: "wx"` while hashing and
 * counting the copied bytes. The cap is enforced on the copied bytes too, in
 * case the source grows between stat() and the stream.
 */
async function copyHashed(sourcePath, destPath, maxBytes) {
    const hash = createHash("sha256");
    let size = 0;
    const meter = new Transform({
        transform(chunk, _encoding, callback) {
            size += chunk.length;
            if (size > maxBytes) {
                callback(typedError("TOO_LARGE", `file exceeds ${maxBytes} bytes`));
                return;
            }
            hash.update(chunk);
            callback(null, chunk);
        },
    });
    await pipeline(
        createReadStream(sourcePath),
        meter,
        createWriteStream(destPath, { flags: "wx" }),
    );
    return { sha256: hash.digest("hex"), size };
}

/**
 * @param {{
 *   storeDir: string,
 *   maxEntries?: number,
 *   maxBytes?: number,
 *   now?: (() => Date | number | string) | Date | number | string,
 *   newId?: () => string,
 *   log?: { info?: Function, warn?: Function, error?: Function },
 * }} options
 */
export function createDeliveryRegistry({
    storeDir,
    maxEntries = DEFAULT_MAX_ENTRIES,
    maxBytes = DEFAULT_MAX_BYTES,
    now = () => new Date(),
    newId,
    log = console,
} = {}) {
    if (typeof storeDir !== "string" || storeDir.length === 0) {
        throw typedError("INVALID_PATH", "storeDir is required");
    }

    const maxCount = Number.isInteger(maxEntries) && maxEntries >= 0
        ? maxEntries
        : DEFAULT_MAX_ENTRIES;
    const maxSize = Number.isFinite(maxBytes) && maxBytes > 0
        ? maxBytes
        : DEFAULT_MAX_BYTES;
    const generateId = typeof newId === "function"
        ? newId
        : () => `dlv-${randomBytes(6).toString("hex")}`;

    /** @type {Array<{id:string,name:string,kind:"apk"|"file",mimeType:string,file:string,size:number,sha256:string,sourcePath:string,createdAt:string}>} */
    const entries = [];
    let tempCounter = 0;

    function indexPayload() {
        return JSON.stringify({ version: 1, deliveries: entries }, null, 2) + "\n";
    }

    function persist() {
        mkdirSync(storeDir, { recursive: true });
        tempCounter += 1;
        const tempPath = join(storeDir, `.index-${process.pid}-${tempCounter}.tmp`);
        writeFileSync(tempPath, indexPayload(), "utf8");
        try {
            renameWithRetry(tempPath, join(storeDir, INDEX_FILE));
        } catch (err) {
            safeUnlink(tempPath);
            throw err;
        }
    }

    // Load once, synchronously: the index holds at most `maxEntries` rows and
    // an async constructor would make list()/get() lie until a promise settled.
    function loadIndex() {
        let raw;
        try {
            raw = readFileSync(join(storeDir, INDEX_FILE), "utf8");
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.(`[delivery] no se pudo leer el índice: ${err.message}`);
            }
            return;
        }

        let parsed;
        try {
            parsed = JSON.parse(raw);
        } catch {
            log?.warn?.("[delivery] índice corrupto: se ignora");
            return;
        }

        const listed = Array.isArray(parsed) ? parsed : parsed?.deliveries;
        if (!Array.isArray(listed)) {
            log?.warn?.("[delivery] índice sin lista de entregas: se ignora");
            return;
        }

        let dropped = false;
        const seen = new Set();
        for (const candidate of listed) {
            const entry = normalizeEntry(candidate);
            if (!entry || seen.has(entry.id)) {
                dropped = true;
                continue;
            }
            try {
                const info = statSync(join(storeDir, entry.file));
                if (!info.isFile()) throw new Error("not a file");
            } catch {
                dropped = true;
                continue;
            }
            seen.add(entry.id);
            entries.push(entry);
        }

        if (dropped) {
            try {
                persist();
            } catch (err) {
                log?.warn?.(`[delivery] no se pudo limpiar el índice: ${err.message}`);
            }
        }
    }

    function oldestIndex() {
        let oldest = 0;
        for (let i = 1; i < entries.length; i += 1) {
            if (Date.parse(entries[i].createdAt) < Date.parse(entries[oldest].createdAt)) {
                oldest = i;
            }
        }
        return oldest;
    }

    function evictBeyondLimit() {
        while (entries.length > maxCount) {
            const [removed] = entries.splice(oldestIndex(), 1);
            safeUnlink(join(storeDir, removed.file));
        }
    }

    /**
     * Registers an existing file on this PC and returns the delivery entry.
     *
     * @param {string} sourcePath absolute path to a regular file
     * @param {{ name?: string }} [options] optional shown name override
     */
    async function register(sourcePath, { name: shownName } = {}) {
        if (typeof sourcePath !== "string" || sourcePath.trim().length === 0) {
            throw typedError("INVALID_PATH", "path is required");
        }
        if (isUncOrDevicePath(sourcePath)) {
            throw typedError("INVALID_PATH", "UNC and device paths are not allowed");
        }
        if (!isAbsolute(sourcePath)) {
            throw typedError("INVALID_PATH", "path must be absolute");
        }

        let displayName = basename(sourcePath);
        if (shownName !== undefined) {
            if (typeof shownName !== "string" || shownName.trim().length === 0) {
                throw typedError("INVALID_NAME", "name must be a non-empty string");
            }
            displayName = shownName.trim();
        }

        let info;
        try {
            info = await stat(sourcePath);
        } catch (err) {
            if (err && err.code === "ENOENT") {
                throw typedError("NOT_FOUND", `file not found: ${sourcePath}`);
            }
            throw typedError("INVALID_PATH", `cannot read ${sourcePath}: ${err.message}`);
        }
        if (!info.isFile()) {
            throw typedError("NOT_FILE", "path is not a regular file");
        }
        if (info.size <= 0) {
            throw typedError("NOT_FILE", "file is empty");
        }
        if (info.size > maxSize) {
            throw typedError("TOO_LARGE", `file exceeds ${maxSize} bytes`);
        }

        const ext = extensionOf(sourcePath);
        const kind = ext === "apk" ? "apk" : "file";
        const mimeType = mimeTypeFor(ext);

        mkdirSync(storeDir, { recursive: true });
        let id;
        let fileName;
        let stored;
        for (let attempt = 0; ; attempt += 1) {
            id = generateId();
            fileName = ext ? `${id}.${ext}` : id;
            const destPath = join(storeDir, fileName);
            try {
                stored = await copyHashed(sourcePath, destPath, maxSize);
                break;
            } catch (err) {
                // "wx" EEXIST means the name was already taken by a file this
                // attempt did NOT create (another writer, or a pre-created
                // target). Unlinking it would delete someone else's snapshot;
                // retry with a new id and only clean up a partial file this
                // attempt's own pipeline left behind.
                if (err && err.code === "EEXIST") {
                    if (attempt < 4) continue;
                    throw err;
                }
                safeUnlink(destPath);
                throw err;
            }
        }

        const entry = {
            id,
            name: displayName,
            kind,
            mimeType,
            file: fileName,
            size: stored.size,
            sha256: stored.sha256,
            sourcePath,
            createdAt: toIso(typeof now === "function" ? now() : now),
        };
        entries.push(entry);
        evictBeyondLimit();
        persist();
        // Ids and sizes only: a delivery name may be the owner's content (a
        // presentation title, for example), so it never reaches a log line.
        log?.info?.(`[delivery] registrada ${entry.id} (${entry.size} bytes)`);
        return { ...entry };
    }

    /** Newest first. */
    function list() {
        return entries
            .map((entry, index) => ({ entry, index }))
            .sort((a, b) => {
                const delta = Date.parse(b.entry.createdAt) - Date.parse(a.entry.createdAt);
                return delta !== 0 ? delta : b.index - a.index;
            })
            .map(({ entry }) => ({ ...entry }));
    }

    function get(id) {
        if (!ID_PATTERN.test(String(id ?? ""))) return null;
        const entry = entries.find((candidate) => candidate.id === id);
        return entry ? { ...entry } : null;
    }

    function filePath(id) {
        const entry = entries.find((candidate) => candidate.id === id);
        return entry ? join(storeDir, entry.file) : null;
    }

    async function remove(id) {
        if (!ID_PATTERN.test(String(id ?? ""))) return false;
        const index = entries.findIndex((candidate) => candidate.id === id);
        if (index === -1) return false;
        const [removed] = entries.splice(index, 1);
        safeUnlink(join(storeDir, removed.file));
        persist();
        log?.info?.(`[delivery] eliminada ${removed.id}`);
        return true;
    }

    loadIndex();

    return { register, list, get, filePath, remove };
}
