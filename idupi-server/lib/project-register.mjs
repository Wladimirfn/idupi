// Register an existing folder as a project.
//
// One shared core behind both doors:
//   POST /api/v1/projects/add        the desk form and the phone client
//   idupi-desk add-project "<path>"  the chat agent, through the desk routes
//
// The path is cleaned first: one pair of surrounding quotes is removed
// (Explorer's "Copy as path" adds them) and trailing separators are dropped,
// keeping a drive root ("C:\") intact. The name is optional: when it is
// missing or blank the folder's basename becomes the display name.
//
// The shape is injectable so tests never touch the disk: `stat` answers with a
// Stats-like object (or null), `projects` is the live array (or a getter) and
// `save` persists it. Result:
//   { ok: true, project, created } | { ok: false, kind: "missing_path" | "not_found" | "not_directory" }
//
// Privacy: nothing here logs. Callers log the outcome kind only, never the
// path, the name or the owner's words.

import { createHash } from "node:crypto";
import { statSync } from "node:fs";

const DRIVE_ROOT = /^[A-Za-z]:[\\/]$/;
const TRAILING_SEPARATORS = /[\\/]+$/;

/**
 * Trims, removes one pair of matching surrounding quotes and drops trailing
 * separators. A drive root stays a root: "C:/" and "C:\" both normalize to
 * "C:\" instead of degrading to "C:".
 *
 * @param {unknown} value
 * @returns {string}
 */
export function normalizeProjectPath(value) {
    if (typeof value !== "string") return "";
    let result = value.trim();
    if (result.length >= 2) {
        const first = result[0];
        const last = result[result.length - 1];
        if ((first === "\"" && last === "\"") || (first === "'" && last === "'")) {
            result = result.slice(1, -1).trim();
        }
    }
    if (DRIVE_ROOT.test(result)) return `${result[0]}:\\`;
    return result.replace(TRAILING_SEPARATORS, "");
}

/**
 * Last path fragment, used as the display name when the caller sends none.
 * A drive root has no fragment, so the root itself is the name.
 *
 * @param {unknown} value
 * @returns {string}
 */
export function projectBasename(value) {
    const clean = normalizeProjectPath(value);
    if (clean.length === 0 || DRIVE_ROOT.test(clean)) return clean;
    const parts = clean.split(/[\\/]+/).filter(Boolean);
    return parts.length > 0 ? parts[parts.length - 1] : clean;
}

/**
 * Accent- and space-safe id fragment. May be empty; the caller then falls back
 * to a short path hash so an id is never empty.
 *
 * @param {unknown} name
 * @returns {string}
 */
export function projectSlug(name) {
    return String(name ?? "")
        .normalize("NFD")
        .replace(/[\u0300-\u036f]/g, "")
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, "_")
        .replace(/^_+|_+$/g, "");
}

function pathKey(value) {
    return normalizeProjectPath(value).replace(/\//g, "\\").toLowerCase();
}

function shortHash(value) {
    return createHash("sha256").update(value).digest("hex").slice(0, 8);
}

/**
 * Validates and registers an existing folder.
 *
 * The id comes from the name's slug. An entry with the same path
 * (case-insensitive, either separator) is updated in place; a different
 * folder whose slug is already taken gets a short path-hash suffix.
 *
 * @param {{ name?: unknown, path?: unknown }} [input]
 * @param {{
 *   projects?: Array<object> | (() => Array<object>),
 *   stat?: (path: string) => { isDirectory?: boolean | (() => boolean) } | null,
 *   save?: () => void,
 * }} [options]
 * @returns {{ ok: true, project: object, created: boolean } | { ok: false, kind: "missing_path" | "not_found" | "not_directory" }}
 */
export function registerProject(input = {}, {
    projects = [],
    stat = statSync,
    save = () => {},
} = {}) {
    const source = input && typeof input === "object" ? input : {};
    const list = typeof projects === "function" ? projects() : projects;
    const cleanedPath = normalizeProjectPath(source.path);
    if (cleanedPath.length === 0) {
        return { ok: false, kind: "missing_path" };
    }

    let info;
    try {
        info = stat(cleanedPath);
    } catch (err) {
        if (err && (err.code === "ENOENT" || err.code === "ENOTDIR")) {
            return { ok: false, kind: "not_found" };
        }
        throw err;
    }
    if (!info) return { ok: false, kind: "not_found" };
    const isDirectory = typeof info.isDirectory === "function"
        ? info.isDirectory()
        : info.isDirectory !== false;
    if (!isDirectory) return { ok: false, kind: "not_directory" };

    const givenName = typeof source.name === "string" ? source.name.trim() : "";
    const displayName = givenName || projectBasename(cleanedPath);
    const key = pathKey(cleanedPath);
    const baseSlug = projectSlug(displayName) || `project_${shortHash(key)}`;

    // The path is the identity: the same folder updates its entry in place. A
    // different folder whose name slugs to a taken id gets a hashed suffix
    // instead of overwriting the other project.
    const existingIndex = Array.isArray(list)
        ? list.findIndex((project) => project
            && typeof project.path === "string" && pathKey(project.path) === key)
        : -1;
    const idTaken = Array.isArray(list) && list.some((project) => project && project.id === baseSlug);
    const slug = idTaken ? `${baseSlug}_${shortHash(key)}` : baseSlug;

    const project = {
        id: existingIndex >= 0 ? list[existingIndex].id : slug,
        name: displayName,
        path: cleanedPath,
        isActive: false,
        status: "Disponible",
        lastActivity: "Recién agregado",
    };

    if (existingIndex >= 0) list[existingIndex] = project;
    else list.push(project);
    save();

    return { ok: true, project, created: existingIndex < 0 };
}
