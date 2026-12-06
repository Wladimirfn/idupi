// Project creation (round 2): create a folder under the projects root and
// register it, without the client having to browse the filesystem first.
//
//   POST /api/v1/projects/create {name} -> 201 {project}
//
// The root is the `IDUPI_PROJECTS_ROOT` setting when present, otherwise
// `%USERPROFILE%\Projects` (`$HOME/Projects` elsewhere). The name is a single
// folder name: no path separators, no "..", at most 64 characters. An existing
// folder answers 409 and nothing is registered.
//
// Privacy: log lines carry an outcome kind only; names and paths never reach
// the log.

import { existsSync, mkdirSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve, sep } from "node:path";

export const PROJECT_CREATE_PATH = "/api/v1/projects/create";
export const PROJECTS_ROOT_ENV = "IDUPI_PROJECTS_ROOT";
export const DEFAULT_PROJECTS_DIR = "Projects";
export const MAX_PROJECT_NAME_CHARS = 64;

const DEFAULT_MAX_JSON_BYTES = 64 * 1024;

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

function readJsonBody(req, maxBytes) {
    return new Promise((resolveBody, reject) => {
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
                resolveBody(JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}"));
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

/** Projects root: the `IDUPI_PROJECTS_ROOT` setting, else ~/Projects. */
export function resolveProjectsRoot({ env = process.env, home = homedir() } = {}) {
    const raw = typeof env?.[PROJECTS_ROOT_ENV] === "string"
        ? env[PROJECTS_ROOT_ENV].trim()
        : "";
    return raw ? resolve(raw) : join(home, DEFAULT_PROJECTS_DIR);
}

/**
 * A single folder name: trimmed, 1..64 chars, no "/" or "\", no "..", no
 * control characters, and not "." or "..". Throws INVALID_NAME.
 */
export function validateProjectName(value) {
    if (typeof value !== "string") {
        throw typedError("INVALID_NAME", "name is required");
    }
    const name = value.trim();
    if (name.length === 0) {
        throw typedError("INVALID_NAME", "name is required");
    }
    if (name.length > MAX_PROJECT_NAME_CHARS) {
        throw typedError(
            "INVALID_NAME",
            `name exceeds ${MAX_PROJECT_NAME_CHARS} characters`,
        );
    }
    if (name === "." || name === "..") {
        throw typedError("INVALID_NAME", "name must be a folder name");
    }
    if (name.includes("/") || name.includes("\\")) {
        throw typedError("INVALID_NAME", "name must not contain path separators");
    }
    if (name.includes("..")) {
        throw typedError("INVALID_NAME", "name must not contain '..'");
    }
    if (/[\x00-\x1f\x7f]/.test(name)) {
        throw typedError("INVALID_NAME", "name contains invalid characters");
    }
    return name;
}

/** Deterministic project id from a display name. */
export function projectSlug(name) {
    const slug = String(name ?? "")
        .toLowerCase()
        .trim()
        .replace(/[^a-z0-9]+/g, "_")
        .replace(/^_+|_+$/g, "");
    return slug || "project";
}

/** Keeps ids unique without touching an existing project. */
export function uniqueProjectId(existing, base) {
    const ids = new Set(
        (Array.isArray(existing) ? existing : [])
            .map((project) => (project && typeof project.id === "string" ? project.id : null))
            .filter(Boolean),
    );
    if (!ids.has(base)) return base;
    let suffix = 2;
    while (ids.has(`${base}_${suffix}`)) suffix += 1;
    return `${base}_${suffix}`;
}

/**
 * Creates `<root>/<name>` and returns the target path. Throws INVALID_NAME
 * when the target escapes the root, EXISTS when the folder is already there.
 */
export function createProjectFolder({ name, root }) {
    const folder = validateProjectName(name);
    const base = resolve(String(root ?? ""));
    const target = resolve(join(base, folder));
    if (target !== base && !target.startsWith(base + sep)) {
        throw typedError("INVALID_NAME", "name must stay inside the projects root");
    }
    if (existsSync(target)) {
        throw typedError("EXISTS", "the project folder already exists");
    }
    mkdirSync(base, { recursive: true });
    try {
        mkdirSync(target);
    } catch (err) {
        if (err && err.code === "EEXIST") {
            throw typedError("EXISTS", "the project folder already exists");
        }
        throw err;
    }
    return { name: folder, path: target };
}

/**
 * @param {{
 *   projects?: () => Array<object>,
 *   saveProjects?: () => void,
 *   projectsRoot?: string | (() => string),
 *   maxJsonBytes?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} [options]
 */
export function createProjectCreateRoute({
    projects = () => [],
    saveProjects = () => {},
    projectsRoot = () => resolveProjectsRoot(),
    maxJsonBytes = DEFAULT_MAX_JSON_BYTES,
    log = console,
} = {}) {
    async function handleCreate(req, res) {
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
            sendError(res, 400, "body must be a JSON object", "BAD_REQUEST");
            return;
        }

        let created;
        try {
            const root = typeof projectsRoot === "function" ? projectsRoot() : projectsRoot;
            created = createProjectFolder({ name: body.name, root });
        } catch (err) {
            if (err?.code === "EXISTS") {
                log?.info?.("[project-create] refused kind=exists");
                sendError(res, 409, "the project folder already exists", "EXISTS");
                return;
            }
            if (err?.code === "INVALID_NAME") {
                log?.info?.("[project-create] refused kind=invalid_name");
                sendError(res, 400, err.message, "INVALID_NAME");
                return;
            }
            log?.warn?.(`[project-create] failed kind=${err?.code ?? "internal"}`);
            sendError(res, 500, "could not create the project folder", "INTERNAL");
            return;
        }

        const list = typeof projects === "function" ? projects() : projects;
        const project = {
            id: uniqueProjectId(list, projectSlug(created.name)),
            name: created.name,
            path: created.path,
            isActive: false,
            status: "Disponible",
            lastActivity: "Recién creado",
        };
        try {
            list.push(project);
            saveProjects();
        } catch (err) {
            log?.warn?.(`[project-create] save failed kind=${err?.code ?? "internal"}`);
            sendError(res, 500, "the project folder was created but could not be registered", "INTERNAL");
            return;
        }
        log?.info?.("[project-create] created");
        sendJson(res, 201, { project });
    }

    return async function handleProjectCreateRoute(req, res, pathname) {
        if (pathname !== PROJECT_CREATE_PATH) return false;
        if (req.method !== "POST") {
            methodNotAllowed(res, "POST");
            return true;
        }
        await handleCreate(req, res);
        return true;
    };
}
