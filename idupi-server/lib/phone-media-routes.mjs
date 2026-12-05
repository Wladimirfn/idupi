// Phone media upload route (presentations F1): the phone posts one pulled
// image here while executing a `media pull` command. The command id is the
// request folder, so the local paths the phone gets back live together and the
// PC agent can read them from the result.
//
// Dispatch contract mirrors createDeliveryRoutes: index.mjs calls the handler
// right after requireAuth and the handler answers true when the path is ours.
// The body is the raw image; the bike-shedding is in phone-media-store.mjs.

import {
    MAX_PHONE_MEDIA_BYTES,
    PHONE_MEDIA_REQUEST_PATTERN,
} from "./phone-media-store.mjs";

const PREFIX = "/api/v1/phone/media";
const UPLOAD_PATH = `${PREFIX}/upload`;
const DEFAULT_MAX_BODY_BYTES = MAX_PHONE_MEDIA_BYTES;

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

function queryValue(req, key) {
    try {
        return new URL(req.url || "", "http://localhost").searchParams.get(key);
    } catch {
        return null;
    }
}

/** Reads the raw body, rejecting as soon as the byte cap is crossed. */
function readBody(req, maxBytes) {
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
            resolve(Buffer.concat(chunks));
        });
        req.on("error", (err) => {
            if (settled) return;
            settled = true;
            reject(err);
        });
    });
}

/**
 * @param {ReturnType<import("./phone-media-store.mjs").createPhoneMediaStore>} store
 * @param {{ maxBodyBytes?: number }} [options]
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createPhoneMediaRoutes(
    store,
    { maxBodyBytes = DEFAULT_MAX_BODY_BYTES } = {},
) {
    return async function handlePhoneMediaRoute(req, res, pathname) {
        if (pathname !== UPLOAD_PATH) return false;
        if (req.method !== "POST") {
            res.writeHead(405, { "Content-Type": "application/json", Allow: "POST" });
            res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
            return true;
        }

        const request = queryValue(req, "request");
        if (typeof request !== "string" || !PHONE_MEDIA_REQUEST_PATTERN.test(request)) {
            sendError(res, 400, "request must be a phone command id", "INVALID_REQUEST");
            return true;
        }
        const name = queryValue(req, "name");
        if (typeof name !== "string" || name.trim().length === 0) {
            sendError(res, 400, "name is required", "INVALID_NAME");
            return true;
        }

        let bytes;
        try {
            bytes = await readBody(req, maxBodyBytes);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
                return true;
            }
            sendError(res, 400, (err && err.message) || "invalid body", "BAD_REQUEST");
            return true;
        }

        try {
            const media = store.save({ request, name, bytes });
            sendJson(res, 201, { media });
        } catch (err) {
            if (err && (err.code === "TOO_LARGE" || err.code === "TOO_MANY")) {
                sendError(res, 413, err.message, err.code);
                return true;
            }
            if (err && err.code === "INVALID_MEDIA") {
                sendError(res, 400, err.message, err.code);
                return true;
            }
            sendError(res, 500, (err && err.message) || "failed to store media", "INTERNAL");
        }
        return true;
    };
}
