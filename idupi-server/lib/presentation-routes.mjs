// Presentation route (presentations F1): the desk agent calls
// `idupi-desk present`; the CLI posts the template, title and image paths here,
// the server builds the .pptx inside the desk workspace and registers it as a
// normal delivery so the phone receives it through Entregas.
//
// Behind requireAuth like every other route. The delivery registry owns the
// snapshot and the id; this module only builds and hands the file over.

import { randomBytes } from "node:crypto";
import { mkdirSync } from "node:fs";
import { join } from "node:path";

const PREFIX = "/api/v1/desk/presentations";
const DEFAULT_MAX_JSON_BYTES = 64 * 1024;

function typedError(code, message, extra = null) {
    const err = new Error(message);
    err.code = code;
    if (extra && typeof extra === "object") Object.assign(err, extra);
    return err;
}

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code, extra = null) {
    sendJson(res, status, { error: message, code, ...(extra || {}) });
}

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

function fileStamp(now) {
    const date = now instanceof Date ? now : new Date(now);
    const ms = Number.isFinite(date.getTime()) ? date.getTime() : Date.now();
    const shifted = new Date(ms);
    const pad = (value) => String(value).padStart(2, "0");
    return [
        shifted.getUTCFullYear(),
        pad(shifted.getUTCMonth() + 1),
        pad(shifted.getUTCDate()),
        "-",
        pad(shifted.getUTCHours()),
        pad(shifted.getUTCMinutes()),
        pad(shifted.getUTCSeconds()),
    ].join("");
}

/**
 * @param {{
 *   builder: ReturnType<import("./presentation-builder.mjs").createPresentationBuilder>,
 *   registry: ReturnType<import("./delivery-registry.mjs").createDeliveryRegistry>,
 *   workspaceRoot: string,
 *   now?: () => Date,
 *   maxJsonBytes?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createPresentationRoutes({
    builder,
    registry,
    workspaceRoot,
    now = () => new Date(),
    maxJsonBytes = DEFAULT_MAX_JSON_BYTES,
    log = console,
} = {}) {
    if (!builder || typeof builder.build !== "function") {
        throw new Error("builder is required");
    }
    if (!registry || typeof registry.register !== "function") {
        throw new Error("registry is required");
    }
    if (typeof workspaceRoot !== "string" || workspaceRoot.length === 0) {
        throw new Error("workspaceRoot is required");
    }

    async function createPresentation(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
                return;
            }
            sendError(res, 400, (err && err.message) || "invalid body", "BAD_REQUEST");
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "INVALID_REQUEST");
            return;
        }
        if (typeof body.template !== "string" || body.template.trim().length === 0) {
            sendError(res, 400, "template is required", "INVALID_TEMPLATE");
            return;
        }
        if (typeof body.title !== "string" || body.title.trim().length === 0) {
            sendError(res, 400, "title is required", "INVALID_TITLE");
            return;
        }
        if (!Array.isArray(body.images) || body.images.length === 0) {
            sendError(res, 400, "images must be a non-empty array", "INVALID_IMAGE");
            return;
        }
        if (body.subtitle !== undefined && typeof body.subtitle !== "string") {
            sendError(res, 400, "subtitle must be a string", "INVALID_SUBTITLE");
            return;
        }

        const folder = join(workspaceRoot, "presentations");
        let outPath;
        try {
            mkdirSync(folder, { recursive: true });
            const stamp = fileStamp(typeof now === "function" ? now() : now);
            outPath = join(folder, `${stamp}-${randomBytes(4).toString("hex")}.pptx`);
        } catch (err) {
            sendError(res, 500, (err && err.message) || "cannot prepare the workspace", "INTERNAL");
            return;
        }

        let built;
        try {
            built = await builder.build({
                template: body.template.trim(),
                title: body.title.trim(),
                subtitle: typeof body.subtitle === "string" ? body.subtitle.trim() : "",
                images: body.images,
                notes: body.notes === true,
                outPath,
            });
        } catch (err) {
            const code = (err && err.code) || "BUILD_FAILED";
            const message = (err && err.message) || "presentation build failed";
            const extra = err && Array.isArray(err.available)
                ? { templates: err.available }
                : null;
            if (code === "UNKNOWN_TEMPLATE") {
                sendError(res, 400, message, code, extra);
                return;
            }
            if (code === "INVALID_TITLE" || code === "INVALID_SUBTITLE" ||
                code === "INVALID_IMAGE" || code === "TOO_MANY_IMAGES" ||
                code === "INVALID_PATH") {
                sendError(res, 400, message, code, extra);
                return;
            }
            if (code === "PYTHON_MISSING") {
                sendError(res, 503, message, code);
                return;
            }
            log?.warn?.(`[presentation] no se pudo construir (${code})`);
            sendError(res, 500, message, code, extra);
            return;
        }

        let delivery;
        try {
            delivery = await registry.register(built.path, { name: built.name });
        } catch (err) {
            sendError(
                res,
                500,
                (err && err.message) || "cannot deliver the presentation",
                (err && err.code) || "DELIVERY_FAILED",
            );
            return;
        }

        // Counts only: the title and file names are the owner's content.
        log?.info?.(`[presentation] entrega ${delivery.id} (${built.slides} diapositivas)`);
        sendJson(res, 201, {
            delivery,
            slides: built.slides,
            template: built.template,
        });
    }

    return async function handlePresentationRoute(req, res, pathname) {
        if (pathname !== PREFIX) return false;
        if (req.method !== "POST") {
            res.writeHead(405, { "Content-Type": "application/json", Allow: "POST" });
            res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
            return true;
        }
        await createPresentation(req, res);
        return true;
    };
}
