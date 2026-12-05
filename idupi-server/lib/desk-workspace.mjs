// IDUPI Desk workspace and attachments (G4a).
//
// A desk turn works either inside a registered project or inside the desk
// workspace under the server data directory. Whatever the owner drops on the
// desk panel is stored here first and handed to the agent as an absolute file
// path, so an image becomes something the model can open with its file tools
// instead of an opaque blob in the prompt.
//
// Boundaries kept by this module:
//   - 50 MB per attachment, decided from the bytes actually received.
//   - Names are sanitized down to one harmless file name: no directories, no
//     control or reserved characters, no Windows device names, bounded length.
//   - The file on disk is prefixed with its opaque id, so two uploads with the
//     same name never collide and nothing the client sends becomes a path.
//   - Attachment names and contents never reach the server log: only counts
//     and ids belong to logs.

import { randomBytes } from "node:crypto";
import { mkdirSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { renameWithRetry } from "./atomic-rename.mjs";

export const MAX_DESK_ATTACHMENT_BYTES = 50 * 1024 * 1024;
export const MAX_DESK_ATTACHMENTS_PER_TURN = 10;
export const MAX_DESK_ATTACHMENT_NAME_CHARS = 100;
export const DESK_ATTACHMENT_ID_PATTERN = /^att-[0-9a-f]{12}$/;

const MAX_CONTENT_TYPE_CHARS = 120;

const IMAGE_EXTENSIONS = new Set([
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif", "tif", "tiff",
]);

const TEXT_EXTENSIONS = new Set([
    "txt", "md", "markdown", "rst", "log", "json", "jsonl", "csv", "tsv", "xml",
    "yaml", "yml", "toml", "ini", "cfg", "conf", "env", "js", "mjs", "cjs", "ts",
    "tsx", "jsx", "py", "kt", "kts", "java", "go", "rs", "c", "h", "cpp", "hpp",
    "cs", "rb", "php", "sh", "bash", "ps1", "bat", "cmd", "sql", "html", "htm",
    "css", "scss", "less", "vue", "svelte", "svg", "gradle", "properties", "diff", "patch",
]);

// Windows refuses these names even with an extension; a file called CON.txt is
// as unusable as CON.
const RESERVED_WINDOWS_NAMES = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\..*)?$/i;

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function extensionOf(name) {
    const dot = name.lastIndexOf(".");
    if (dot <= 0 || dot === name.length - 1) return "";
    const ext = name.slice(dot + 1).toLowerCase();
    return /^[a-z0-9]{1,16}$/.test(ext) ? ext : "";
}

/**
 * Reduces any client-supplied name to one harmless file name.
 *
 * The result never contains a path separator, never starts or ends with dots
 * or spaces (Windows strips those silently), never carries control or reserved
 * characters, is never a device name and fits the length cap. An empty or
 * unusable name becomes "archivo".
 *
 * @param {unknown} raw
 * @returns {string}
 */
export function sanitizeAttachmentName(raw) {
    // Both separators collapse to '/', then only the last segment survives:
    // "../x.txt", "..\\x.txt" and "C:/a/x.txt" all become "x.txt".
    const text = String(raw ?? "").replace(/\\/g, "/");
    let base = text.slice(text.lastIndexOf("/") + 1);

    base = base
        .replace(/[\u0000-\u001f\u007f<>:"|?*]/g, "")
        .replace(/\s+/g, " ")
        .replace(/\s+\./g, ".")
        .trim();
    base = base.replace(/^\.+/, "").replace(/[. ]+$/, "");
    if (base.length === 0) base = "archivo";

    if (RESERVED_WINDOWS_NAMES.test(base)) base = `archivo-${base}`;

    if (base.length > MAX_DESK_ATTACHMENT_NAME_CHARS) {
        const ext = extensionOf(base);
        const stem = ext.length > 0 ? base.slice(0, -(ext.length + 1)) : base;
        const keep = MAX_DESK_ATTACHMENT_NAME_CHARS - (ext.length > 0 ? ext.length + 1 : 0);
        base = ext.length > 0
            ? `${stem.slice(0, Math.max(1, keep))}.${ext}`
            : base.slice(0, MAX_DESK_ATTACHMENT_NAME_CHARS);
    }
    return base;
}

/**
 * @param {string} name sanitized attachment name
 * @param {string} [contentType] browser-provided MIME type, advisory only
 * @returns {"image" | "text" | "file"}
 */
export function attachmentKind(name, contentType = "") {
    const ext = extensionOf(String(name ?? ""));
    if (IMAGE_EXTENSIONS.has(ext)) return "image";
    const mime = String(contentType ?? "").toLowerCase();
    if (mime.startsWith("image/")) return "image";
    if (TEXT_EXTENSIONS.has(ext)) return "text";
    if (mime.startsWith("text/")) return "text";
    return "file";
}

/**
 * Attachment store for one desk workspace.
 *
 * @param {{
 *   dataDir: string,
 *   now?: () => Date | number | string,
 *   maxBytes?: number,
 *   log?: { warn?: Function },
 * }} options
 */
export function createDeskAttachmentStore({
    dataDir,
    now = () => new Date(),
    maxBytes = MAX_DESK_ATTACHMENT_BYTES,
    log = console,
} = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new Error("dataDir is required");
    }

    const root = join(dataDir, "desk", "attachments");
    const limit = Number.isFinite(maxBytes) && maxBytes > 0
        ? Math.floor(maxBytes)
        : MAX_DESK_ATTACHMENT_BYTES;

    /** @type {Map<string, { id: string, name: string, size: number, kind: string, path: string, createdAt: string }>} */
    const byId = new Map();

    let tempCounter = 0;

    function clock() {
        const value = typeof now === "function" ? now() : now;
        const date = value instanceof Date ? value : new Date(value);
        return Number.isFinite(date.getTime()) ? date.toISOString() : new Date().toISOString();
    }

    function ensureRoot() {
        mkdirSync(root, { recursive: true });
    }

    function publicInfo(entry) {
        return {
            id: entry.id,
            name: entry.name,
            size: entry.size,
            kind: entry.kind,
            createdAt: entry.createdAt,
        };
    }

    function remember(id, name, size, kind, path) {
        const entry = { id, name, size, kind, path, createdAt: clock() };
        byId.set(id, entry);
        return publicInfo(entry);
    }

    /** Rebuilds one entry from the prefixed file name after a restart. */
    function fromDisk(id) {
        let names;
        try {
            names = readdirSync(root);
        } catch {
            return null;
        }
        const prefix = `${id}-`;
        const match = names.find((name) => name.startsWith(prefix));
        if (!match) return null;
        const path = join(root, match);
        let stat;
        try {
            stat = statSync(path);
        } catch {
            return null;
        }
        if (!stat.isFile()) return null;
        const name = match.slice(prefix.length);
        return remember(id, name, stat.size, attachmentKind(name), path);
    }

    /**
     * Stores one attachment. The bytes are the authority on size.
     *
     * @param {{ name?: unknown, bytes?: Buffer | Uint8Array | string, contentType?: string }} input
     * @returns {{ id: string, name: string, size: number, kind: string, createdAt: string }}
     */
    function save({ name, bytes, contentType = "" } = {}) {
        const safeName = sanitizeAttachmentName(name);
        const buffer = Buffer.isBuffer(bytes)
            ? bytes
            : Buffer.from(bytes ?? "");
        if (buffer.length === 0) {
            throw typedError("INVALID_ATTACHMENT", "attachment is empty");
        }
        if (buffer.length > limit) {
            throw typedError("TOO_LARGE", `attachment exceeds ${limit} bytes`);
        }
        const mime = String(contentType ?? "").slice(0, MAX_CONTENT_TYPE_CHARS);

        const id = `att-${randomBytes(6).toString("hex")}`;
        const fileName = `${id}-${safeName}`;
        const path = join(root, fileName);

        ensureRoot();
        tempCounter += 1;
        const tempPath = `${path}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, buffer);
        try {
            renameWithRetry(tempPath, path);
        } catch (err) {
            try {
                log?.warn?.("[desk] no se pudo guardar un adjunto");
            } catch {
                // Logging never breaks the upload.
            }
            throw err;
        }
        return remember(id, safeName, buffer.length, attachmentKind(safeName, mime), path);
    }

    /**
     * Full record (absolute path included) for one id, or null.
     *
     * @param {string} id
     */
    function get(id) {
        if (typeof id !== "string" || !DESK_ATTACHMENT_ID_PATTERN.test(id)) return null;
        const known = byId.get(id);
        if (known) return { ...known };
        return fromDisk(id);
    }

    return {
        root,
        maxBytes: limit,
        save,
        get,
    };
}
