// Phone media staging store (presentations F1): the phone pulls images from
// its WhatsApp folders and camera roll and uploads them here, one folder per
// pull request (the phone command id). The PC agent then reads those local
// files, builds a presentation and delivers it back through Entregas.
//
// Boundaries kept by this module:
//   - The request id is the command id (`phc-…`); nothing else may become a
//     folder name, so a client cannot choose a path.
//   - Names are sanitized down to one harmless file name with the same rule the
//     desk attachments use (no directories, no control or reserved characters,
//     no Windows device names, bounded length) and prefixed with opaque bytes,
//     so two images with the same name never collide.
//   - 20 MiB per image and 40 images per request, decided from the bytes
//     actually received.
//   - File names and paths never reach the log: only counts belong to logs.

import { randomBytes } from "node:crypto";
import { mkdirSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { sanitizeAttachmentName } from "./desk-workspace.mjs";
import { renameWithRetry } from "./atomic-rename.mjs";

export const PHONE_MEDIA_REQUEST_PATTERN = /^phc-[0-9a-f]{12}$/;
export const MAX_PHONE_MEDIA_BYTES = 20 * 1024 * 1024;
export const MAX_PHONE_MEDIA_PER_REQUEST = 40;

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/**
 * @param {{
 *   dataDir: string,
 *   maxBytes?: number,
 *   maxPerRequest?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createPhoneMediaStore({
    dataDir,
    maxBytes = MAX_PHONE_MEDIA_BYTES,
    maxPerRequest = MAX_PHONE_MEDIA_PER_REQUEST,
    log = console,
} = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new Error("dataDir is required");
    }

    const root = join(dataDir, "media");
    const limit = Number.isFinite(maxBytes) && maxBytes > 0
        ? Math.floor(maxBytes)
        : MAX_PHONE_MEDIA_BYTES;
    const countLimit = Number.isInteger(maxPerRequest) && maxPerRequest > 0
        ? maxPerRequest
        : MAX_PHONE_MEDIA_PER_REQUEST;

    let tempCounter = 0;

    function folderFor(requestId) {
        if (typeof requestId !== "string" || !PHONE_MEDIA_REQUEST_PATTERN.test(requestId)) {
            throw typedError("INVALID_REQUEST", "request must be a phone command id");
        }
        return join(root, requestId);
    }

    function countIn(folder) {
        try {
            return readdirSync(folder).filter((name) => !name.endsWith(".tmp")).length;
        } catch {
            return 0;
        }
    }

    /**
     * Stores one pulled image under its request folder.
     *
     * @param {{ request: string, name?: unknown, bytes?: Buffer | Uint8Array | string }} input
     * @returns {{ name: string, size: number, path: string }}
     */
    function save({ request, name, bytes } = {}) {
        const folder = folderFor(request);
        const safeName = sanitizeAttachmentName(name);
        const buffer = Buffer.isBuffer(bytes) ? bytes : Buffer.from(bytes ?? "");
        if (buffer.length === 0) {
            throw typedError("INVALID_MEDIA", "media file is empty");
        }
        if (buffer.length > limit) {
            throw typedError("TOO_LARGE", `media exceeds ${limit} bytes`);
        }
        if (countIn(folder) >= countLimit) {
            throw typedError("TOO_MANY", `request already holds ${countLimit} files`);
        }

        mkdirSync(folder, { recursive: true });
        const fileName = `${randomBytes(4).toString("hex")}-${safeName}`;
        const path = join(folder, fileName);
        tempCounter += 1;
        const tempPath = `${path}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, buffer);
        try {
            renameWithRetry(tempPath, path);
        } catch (err) {
            log?.warn?.("[phone-media] no se pudo guardar una imagen");
            throw err;
        }
        // Count only: the name and path are the owner's data.
        log?.info?.(`[phone-media] ${request}: ${countIn(folder)} archivo(s)`);
        return { name: safeName, size: buffer.length, path };
    }

    /** Files saved for one request, oldest first; empty when the folder is gone. */
    function list(requestId) {
        const folder = folderFor(requestId);
        let names;
        try {
            names = readdirSync(folder);
        } catch {
            return [];
        }
        const files = [];
        for (const name of names) {
            if (name.endsWith(".tmp")) continue;
            const path = join(folder, name);
            try {
                const info = statSync(path);
                if (info.isFile()) files.push({ name, size: info.size, path });
            } catch {
                // A file that vanished between readdir and stat is not ours.
            }
        }
        return files.sort((a, b) => a.name.localeCompare(b.name));
    }

    return {
        root,
        maxBytes: limit,
        maxPerRequest: countLimit,
        folderFor,
        save,
        list,
    };
}
