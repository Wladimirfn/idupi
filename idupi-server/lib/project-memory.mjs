// Project doors, part 1 (G5e): resolve a registered IDUPI project to its
// Engram project and build a short "where you left off" brief.
//
// Everything here is deterministic and injectable: the Engram HTTP calls go
// through `fetchImpl` (a fake in the tests), and reading `<project>/odd/tasks`
// is a bounded read-only scan. Nothing throws to the caller: when Engram is
// down `resumeBrief()` answers `{ available: false }`, because a project door
// with no memory must still open.
//
// Engram 3.7.2 HTTP API used (loopback, no auth):
//   GET  /projects                                   -> { count, projects: [...] }
//   GET  /context?project=<name>                     -> { context: <markdown> }
//   GET  /search?q=<q>&project=<name>&limit=N        -> [ { id, title, content, created_at, ... } ]
//   POST /sessions      { id, project, directory? }  -> 201 { status: "created" }
//   POST /observations  { session_id, project, type, title, content } -> 201 { status: "saved" }

import { closeSync, openSync, readdirSync, readSync, statSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { basename, join } from "node:path";

export const ENGRAM_BASE = "http://127.0.0.1:7437";
export const ENGRAM_TIMEOUT_MS = 2000;
export const MAX_SUMMARY_CHARS = 700;
export const MAX_ODD_BYTES = 4096;
export const SEARCH_QUERY = "progress next step";
export const SEARCH_LIMIT = 5;

const WORKTREES_SUFFIX = "-worktrees";

function singleLine(value, maxChars = 220) {
    const text = String(value ?? "").replace(/\s+/g, " ").trim();
    return text.length > maxChars ? text.slice(0, maxChars - 1).trimEnd() + "…" : text;
}

/** Clips plain text, appending an ellipsis only when something was removed. */
export function clipText(value, maxChars) {
    const text = String(value ?? "");
    if (text.length <= maxChars) return text;
    return text.slice(0, Math.max(0, maxChars - 1)).trimEnd() + "…";
}

/**
 * Path key for directory matching: lowercase, forward slashes, no trailing
 * separators. Empty for non-strings.
 */
export function normalizePathKey(value) {
    if (typeof value !== "string") return "";
    return value.trim().replace(/\\/g, "/").replace(/\/+$/g, "").toLowerCase();
}

/**
 * Collapses a `<repo>-worktrees/<x>` path to `<repo>` so a worktree directory
 * and its main checkout compare equal (Engram registers hundreds of worktree
 * folders as separate directories of one project).
 */
export function canonicalRepoPath(value) {
    const key = normalizePathKey(value);
    if (!key) return "";
    const segments = key.split("/").filter(Boolean);
    const index = segments.findIndex((segment) => segment.endsWith(WORKTREES_SUFFIX));
    if (index < 0) return segments.join("/");
    const repo = segments[index].slice(0, segments[index].length - WORKTREES_SUFFIX.length);
    if (!repo) return segments.join("/");
    // Drop the `-worktrees` segment and the worktree folder right after it.
    const after = segments.slice(index + 2);
    return [...segments.slice(0, index), repo, ...after].filter(Boolean).join("/");
}

/**
 * Name key for the fallback match: lowercase, accents stripped, every run of
 * separators removed. "Órdenes-Web" and "ordenes_web" both become
 * "ordenesweb".
 */
export function normalizeNameKey(value) {
    if (typeof value !== "string") return "";
    return value
        .normalize("NFD")
        .replace(/[\u0300-\u036f]/g, "")
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, "");
}

function observationCount(project) {
    const value = Number(project?.observation_count);
    return Number.isFinite(value) ? value : 0;
}

/** Highest observation_count wins; ties keep the first listed project. */
function pickMostObserved(projects) {
    let best = null;
    for (const project of projects) {
        if (!best || observationCount(project) > observationCount(best)) best = project;
    }
    return best;
}

/**
 * Resolves a registered project to one Engram project.
 *
 * 1. Directories: every Engram `directories` entry is canonicalized and
 *    compared to the project path (case, slashes and trailing separators are
 *    normalized, and a `<repo>-worktrees/<x>` dir maps to `<repo>`).
 * 2. Name: the project name, id and folder name are normalized and compared
 *    to the Engram project name.
 *
 * Several candidates are allowed; the one with the most observations wins.
 * Returns null when nothing matches.
 *
 * @param {{ id?: string, name?: string, path?: string }} project
 * @param {Array<{ name?: string, directories?: string[], observation_count?: number }>} engramProjects
 */
export function matchEngramProject(project, engramProjects) {
    if (!project || typeof project !== "object") return null;
    const list = Array.isArray(engramProjects) ? engramProjects.filter(Boolean) : [];
    if (list.length === 0) return null;

    const wantedDir = canonicalRepoPath(project.path);
    if (wantedDir) {
        const byDirectory = list.filter((candidate) => (
            Array.isArray(candidate.directories) &&
            candidate.directories.some((dir) => canonicalRepoPath(dir) === wantedDir)
        ));
        if (byDirectory.length > 0) return pickMostObserved(byDirectory);
    }

    const wantedNames = new Set([
        normalizeNameKey(project.name),
        normalizeNameKey(project.id),
        normalizeNameKey(typeof project.path === "string" ? basename(normalizePathKey(project.path).replace(/\//g, "\\")) : ""),
    ].filter(Boolean));
    if (wantedNames.size === 0) return null;

    const byName = list.filter((candidate) => wantedNames.has(normalizeNameKey(candidate.name)));
    return byName.length > 0 ? pickMostObserved(byName) : null;
}

/** One JSON GET with a hard timeout; rejects on non-2xx or timeout. */
export async function fetchEngramJson(path, {
    fetchImpl = globalThis.fetch,
    base = ENGRAM_BASE,
    timeoutMs = ENGRAM_TIMEOUT_MS,
} = {}) {
    if (typeof fetchImpl !== "function") throw new Error("fetch is not available");
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
        const response = await fetchImpl(`${base}${path}`, {
            signal: controller.signal,
            headers: { accept: "application/json" },
        });
        if (!response || response.ok !== true) {
            throw new Error(`engram responded ${response ? response.status : "no response"}`);
        }
        return await response.json();
    } finally {
        clearTimeout(timer);
    }
}

/** One JSON POST with the same timeout discipline. */
async function postEngramJson(path, body, {
    fetchImpl = globalThis.fetch,
    base = ENGRAM_BASE,
    timeoutMs = ENGRAM_TIMEOUT_MS,
} = {}) {
    if (typeof fetchImpl !== "function") throw new Error("fetch is not available");
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
        const response = await fetchImpl(`${base}${path}`, {
            method: "POST",
            signal: controller.signal,
            headers: { "content-type": "application/json", accept: "application/json" },
            body: JSON.stringify(body),
        });
        if (!response || response.ok !== true) {
            throw new Error(`engram responded ${response ? response.status : "no response"}`);
        }
        return await response.json();
    } finally {
        clearTimeout(timer);
    }
}

const GOAL_HEADING = /^\s{0,3}#{1,6}\s*(?:goal|meta|objetivo)\b/i;
const NEXT_HEADING = /^\s{0,3}#{1,6}\s*(?:next steps?|siguiente paso|pr[oó]ximo paso)\b/i;
const PROGRESS_HEADING = /^\s{0,3}#{1,6}\s*(?:progress|avance|estado)\b/i;
const GOAL_INLINE = /^\s*(?:[-*]\s*)?\*{0,2}(?:goal|meta|objetivo)\*{0,2}\s*[:\-]\s*(.+)$/i;
const NEXT_INLINE = /^\s*(?:[-*]\s*)?\*{0,2}(?:next steps?|siguiente paso|pr[oó]ximo paso)\*{0,2}\s*[:\-]\s*(.+)$/i;

function bulletText(line) {
    return line
        .replace(/^[-*+]\s+/, "")
        .replace(/^\d+[.)]\s+/, "")
        .replace(/\*\*/g, "")
        .trim();
}

/**
 * Pulls the "Goal" and "Next Steps" lines out of one observation body. Handles
 * both a `**Goal**: ...` inline pair and a `## Next Steps` heading followed by
 * bullets. Deterministic and order-preserving.
 */
export function extractGoalNextSteps(content) {
    const lines = String(content ?? "").split(/\r?\n/);
    let goal = "";
    const nextSteps = [];
    let section = null;

    for (const raw of lines) {
        if (GOAL_HEADING.test(raw)) {
            section = "goal";
            continue;
        }
        if (NEXT_HEADING.test(raw)) {
            section = "next";
            continue;
        }
        const trimmed = raw.trim();
        if (!trimmed) continue;
        if (/^#{1,6}\s/.test(trimmed)) {
            // Any other heading closes the collected section.
            section = null;
            continue;
        }
        const goalInline = trimmed.match(GOAL_INLINE);
        if (goalInline) {
            if (!goal) goal = bulletText(goalInline[1]);
            section = null;
            continue;
        }
        const nextInline = trimmed.match(NEXT_INLINE);
        if (nextInline) {
            nextSteps.push(bulletText(nextInline[1]));
            section = null;
            continue;
        }
        if (section === "goal" && !goal) {
            goal = bulletText(trimmed);
            continue;
        }
        if (section === "next") {
            const text = bulletText(trimmed);
            if (text) nextSteps.push(text);
        }
    }

    return {
        goal: singleLine(goal),
        nextSteps: nextSteps.map((step) => singleLine(step)).filter(Boolean).slice(0, 3),
    };
}

/**
 * Parses the "Next step" and last "Progress" lines out of an ODD feature
 * document (bounded read, at most 4 KB).
 */
export function extractOddProgress(text) {
    const lines = String(text ?? "").split(/\r?\n/);
    let section = null;
    let nextStep = "";
    let lastProgress = "";

    for (const raw of lines) {
        if (NEXT_HEADING.test(raw)) {
            section = "next";
            continue;
        }
        if (PROGRESS_HEADING.test(raw)) {
            section = "progress";
            continue;
        }
        const trimmed = raw.trim();
        if (!trimmed) continue;
        if (/^#{1,6}\s/.test(trimmed)) {
            section = null;
            continue;
        }
        const nextInline = trimmed.match(NEXT_INLINE);
        if (nextInline) {
            if (!nextStep) nextStep = bulletText(nextInline[1]);
            section = null;
            continue;
        }
        if (section === "next" && !nextStep) {
            nextStep = bulletText(trimmed);
            continue;
        }
        if (section === "progress") {
            const text = bulletText(trimmed);
            if (text) lastProgress = text;
        }
    }

    return { nextStep: singleLine(nextStep), lastProgress: singleLine(lastProgress) };
}

/**
 * Reads the newest `<project>/odd/tasks/*.md` read-only (first 4 KB) and
 * answers its "Next step" plus the last progress line. A missing folder, an
 * unreadable file or a document with neither line answers null.
 *
 * @param {string} projectPath
 * @param {{ fs?: { readdirSync: Function, statSync: Function, openSync: Function, readSync: Function, closeSync: Function } }} [deps]
 */
export function readOddNextStep(projectPath, { fs = { readdirSync, statSync, openSync, readSync, closeSync } } = {}) {
    if (typeof projectPath !== "string" || projectPath.trim() === "") return null;
    const tasksDir = join(projectPath, "odd", "tasks");

    let names;
    try {
        names = fs.readdirSync(tasksDir).filter((name) => String(name).toLowerCase().endsWith(".md"));
    } catch {
        return null;
    }
    if (names.length === 0) return null;

    let newestPath = null;
    let newestMtime = -1;
    for (const name of names) {
        const full = join(tasksDir, name);
        try {
            const stat = fs.statSync(full);
            if (!stat.isFile()) continue;
            if (stat.mtimeMs > newestMtime) {
                newestMtime = stat.mtimeMs;
                newestPath = full;
            }
        } catch {
            // An unreadable entry is skipped; another document may still work.
        }
    }
    if (!newestPath) return null;

    let text = "";
    try {
        const fd = fs.openSync(newestPath, "r");
        try {
            const buffer = Buffer.alloc(MAX_ODD_BYTES);
            const bytes = fs.readSync(fd, buffer, 0, MAX_ODD_BYTES, 0);
            text = buffer.subarray(0, bytes).toString("utf8");
        } finally {
            fs.closeSync(fd);
        }
    } catch {
        return null;
    }

    const parsed = extractOddProgress(text);
    if (!parsed.nextStep && !parsed.lastProgress) return null;
    return { file: newestPath, ...parsed };
}

function hitTimeMs(hit) {
    const candidates = [hit?.created_at, hit?.last_seen_at, hit?.updated_at];
    for (const value of candidates) {
        const ms = Date.parse(String(value ?? ""));
        if (Number.isFinite(ms)) return ms;
    }
    return Number.NEGATIVE_INFINITY;
}

/** Newest-first observation list; ties keep the incoming order. */
function sortHitsNewestFirst(hits) {
    return (Array.isArray(hits) ? hits : [])
        .map((hit, index) => ({ hit, index, at: hitTimeMs(hit) }))
        .sort((a, b) => (b.at - a.at) || (a.index - b.index))
        .map((entry) => entry.hit);
}

/**
 * Builds the deterministic Spanish-neutral summary:
 *   Meta: <goal>
 *   Siguiente paso: <next step>
 *   Último avance: <last progress>
 * and falls back to the newest observation titles when neither a Goal/Next
 * Steps pair nor an ODD line exists. Always ≤ 700 chars, plain text.
 */
export function buildResumeSummary({ hits = [], odd = null } = {}) {
    const ordered = sortHitsNewestFirst(hits);
    let goal = "";
    let nextStep = "";

    for (const hit of ordered) {
        const parsed = extractGoalNextSteps(hit?.content);
        if (!goal && parsed.goal) goal = parsed.goal;
        if (!nextStep && parsed.nextSteps.length > 0) nextStep = parsed.nextSteps[0];
        if (goal && nextStep) break;
    }
    if (!nextStep && odd?.nextStep) nextStep = odd.nextStep;

    const parts = [];
    if (goal) parts.push(`Meta: ${goal}`);
    if (nextStep) parts.push(`Siguiente paso: ${nextStep}`);
    if (odd?.lastProgress) parts.push(`Último avance: ${odd.lastProgress}`);

    if (parts.length === 0) {
        const titles = ordered
            .map((hit) => singleLine(hit?.title, 120))
            .filter(Boolean)
            .slice(0, 3);
        if (titles.length > 0) parts.push(`Últimas notas: ${titles.join("; ")}`);
    }

    return clipText(parts.join("\n"), MAX_SUMMARY_CHARS);
}

function newestActivityAt(hits) {
    let newest = null;
    let newestMs = Number.NEGATIVE_INFINITY;
    for (const hit of Array.isArray(hits) ? hits : []) {
        const ms = hitTimeMs(hit);
        if (ms > newestMs) {
            newestMs = ms;
            newest = String(hit?.created_at ?? hit?.last_seen_at ?? hit?.updated_at ?? "");
        }
    }
    return Number.isFinite(newestMs) ? newest : null;
}

/**
 * Resolves a project against Engram and builds its resume brief.
 *
 * Never throws. When Engram cannot be reached the answer is exactly
 * `{ available: false }`; otherwise it carries the matched Engram project
 * name, the newest activity timestamp, the ≤ 700-char summary and the sources
 * that actually contributed (`engram`, `odd`).
 *
 * @param {{ id?: string, name?: string, path?: string }} project
 * @param {{
 *   fetchImpl?: Function,
 *   base?: string,
 *   timeoutMs?: number,
 *   readOdd?: (projectPath: string) => ({ nextStep?: string, lastProgress?: string } | null),
 *   log?: { warn?: Function },
 * }} [options]
 */
export async function resumeBrief(project, {
    fetchImpl = globalThis.fetch,
    base = ENGRAM_BASE,
    timeoutMs = ENGRAM_TIMEOUT_MS,
    readOdd = (projectPath) => readOddNextStep(projectPath),
    log = console,
} = {}) {
    if (!project || typeof project !== "object") return { available: false };

    let listed;
    try {
        listed = await fetchEngramJson("/projects", { fetchImpl, base, timeoutMs });
    } catch {
        return { available: false };
    }

    const engramProjects = Array.isArray(listed?.projects) ? listed.projects : [];
    const match = matchEngramProject(project, engramProjects);

    let odd = null;
    try {
        odd = readOdd(project.path) ?? null;
    } catch {
        odd = null;
    }

    let hits = [];
    if (match && typeof match.name === "string" && match.name.length > 0) {
        const name = encodeURIComponent(match.name);
        const [contextResult, searchResult] = await Promise.allSettled([
            fetchEngramJson(`/context?project=${name}`, { fetchImpl, base, timeoutMs }),
            fetchEngramJson(
                `/search?q=${encodeURIComponent(SEARCH_QUERY)}&project=${name}&limit=${SEARCH_LIMIT}`,
                { fetchImpl, base, timeoutMs },
            ),
        ]);
        if (searchResult.status === "fulfilled" && Array.isArray(searchResult.value)) {
            hits = searchResult.value;
        }
        if (contextResult.status !== "fulfilled") {
            log?.warn?.("[project-memory] context unavailable");
        }
    }

    const sources = [];
    if (match) sources.push("engram");
    if (odd) sources.push("odd");

    let summary = "";
    try {
        summary = buildResumeSummary({ hits, odd });
    } catch {
        summary = "";
    }

    return {
        available: true,
        engramProject: match && typeof match.name === "string" ? match.name : null,
        lastActivityAt: newestActivityAt(hits),
        summary,
        sources,
    };
}

/**
 * Saves a small "IDUPI handoff" observation in the project's Engram memory, so
 * the next resume knows a hop happened. Best effort: a missing/failing Engram
 * answers false instead of failing the route. The request text goes to the
 * owner's own memory, never to a log.
 */
export async function saveHandoffObservation({
    projectName,
    projectPath = null,
    request = "",
    fetchImpl = globalThis.fetch,
    base = ENGRAM_BASE,
    timeoutMs = ENGRAM_TIMEOUT_MS,
    now = () => new Date(),
} = {}) {
    if (typeof projectName !== "string" || projectName.length === 0) return false;
    const sessionId = `ses_idupi_${randomBytes(6).toString("hex")}`;
    const content = clipText(
        `Handoff: ${clipText(singleLine(request, 500), 500)}\nAt: ${now().toISOString()}`,
        600,
    );
    try {
        await postEngramJson("/sessions", {
            id: sessionId,
            project: projectName,
            ...(typeof projectPath === "string" && projectPath ? { directory: projectPath } : {}),
        }, { fetchImpl, base, timeoutMs });
        await postEngramJson("/observations", {
            session_id: sessionId,
            project: projectName,
            type: "note",
            title: "IDUPI handoff",
            content,
        }, { fetchImpl, base, timeoutMs });
        return true;
    } catch {
        return false;
    }
}
