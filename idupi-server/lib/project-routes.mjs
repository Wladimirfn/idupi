// Project doors, part 3 (G5e): the two routes behind the token.
//
//   GET  /api/v1/projects/{id}/resume    -> resumeBrief(project)
//   POST /api/v1/projects/{id}/handoff   -> write the handoff file, open the
//                                           project terminal with the chosen
//                                           agent, open it on the PC and wait
//                                           up to 45 s for the agent's first
//                                           line.
//
// Same dispatch contract as the other split-out handlers: index.mjs calls it
// right after requireAuth and it answers true when the path is its own.
//
// Privacy: every log line here carries the project id, the agent id, an
// outcome kind and counts only. Project names, the owner request, memory text
// and terminal output never reach the log.

import { mkdir, rename, unlink, writeFile } from "node:fs/promises";
import { join } from "node:path";

import {
    MAX_CONVERSATION_ITEMS,
    MAX_REQUEST_CHARS,
    buildHandoffLaunch,
    buildHandoffMarkdown,
    handoffFileName,
    isSafeHandoffPath,
    promptPlanFor,
    sanitizeConversation,
    sanitizeStartWith,
} from "./project-handoff.mjs";

const PREFIX = "/api/v1/projects/";
const MAX_BODY_BYTES = 256 * 1024;
export const HANDOFF_WAIT_MS = 45_000;
const HANDOFF_TAIL_BYTES = 8 * 1024;

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/** Reads a JSON object body, capped like the server's global 1 MiB cap. */
function readJsonBody(req, maxBytes = MAX_BODY_BYTES) {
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

const PROJECT_ACTION = /^\/api\/v1\/projects\/([^/]+)\/(resume|handoff)$/;

function findProject(projects, projectId) {
    const list = Array.isArray(projects) ? projects : [];
    return list.find((project) => (
        project && String(project.id) === String(projectId)
    )) ?? null;
}

/**
 * Waits for the agent's first non-empty line on the PTY, or null after
 * `waitMs` / when the terminal exits first. Subscribes AFTER the handoff has
 * been written so only the agent's own output is seen.
 */
async function captureStartWith(manager, ptyId, { waitMs = HANDOFF_WAIT_MS, handoffPath = null } = {}) {
    return new Promise((resolve) => {
        let settled = false;
        let buffer = "";
        let unsubscribe = () => {};
        let timer = null;

        const finish = (value) => {
            if (settled) return;
            settled = true;
            if (timer) clearTimeout(timer);
            try {
                unsubscribe();
            } catch {
                /* subscriber already gone */
            }
            resolve(value);
        };

        timer = setTimeout(() => finish(null), waitMs);
        try {
            unsubscribe = manager.subscribe(
                ptyId,
                (chunk) => {
                    buffer = (buffer + chunk.toString("utf8")).slice(-HANDOFF_TAIL_BYTES);
                    const line = sanitizeStartWith(buffer, { handoffPath });
                    if (line) finish(line);
                },
                () => finish(null),
            );
        } catch {
            finish(null);
        }
    });
}

/**
 * Writes the handoff file atomically under the server data dir. Refuses a
 * path outside it, and returns the absolute path only when it passed the
 * strict safe-character pattern.
 */
async function writeHandoffFile({ dataDir, project, brief, request, conversation }) {
    const fileName = handoffFileName(project.id);
    const handoffsDir = join(dataDir, "handoffs");
    const filePath = join(handoffsDir, fileName);
    if (!isSafeHandoffPath(filePath)) {
        throw typedError("UNSAFE_PATH", "handoff path failed validation");
    }
    await mkdir(handoffsDir, { recursive: true });
    const markdown = buildHandoffMarkdown({ project, brief, request, conversation });
    const tempPath = `${filePath}.${process.pid}.tmp`;
    await writeFile(tempPath, markdown, "utf8");
    try {
        await rename(tempPath, filePath);
    } catch (err) {
        await unlink(tempPath).catch(() => {});
        throw err;
    }
    return filePath;
}

/**
 * @param {{
 *   projects: () => Array<{ id?: string, name?: string, path?: string }>,
 *   getBrief: (project: object) => Promise<object>,
 *   saveMemory?: ((input: { project: object, request: string }) => Promise<boolean>) | null,
 *   dataDir: string,
 *   manager: { create: Function, subscribe: Function, write: Function },
 *   resolveAgent: (agentId: string) => Promise<{ id: string, command: string, argv: string[] } | null>,
 *   defaultAgentId?: (() => string | null) | null,
 *   openOnPc?: ((target: { id: string, cwd: string }) => Promise<object>) | null,
 *   onHandoff?: ((input: { ptyId: string, project: object }) => void) | null,
 *   waitMs?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createProjectRoutes({
    projects,
    getBrief,
    saveMemory = null,
    dataDir,
    manager,
    resolveAgent,
    defaultAgentId = null,
    openOnPc = null,
    onHandoff = null,
    waitMs = HANDOFF_WAIT_MS,
    log = console,
} = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new Error("dataDir is required");
    }

    async function handleResume(req, res, project) {
        let brief;
        try {
            brief = await getBrief(project);
        } catch {
            brief = { available: false };
        }
        log.info?.(`[project-resume] ok id=${project.id} available=${brief?.available === true}`);
        sendJson(res, 200, { projectId: project.id, ...brief });
    }

    async function handleHandoff(req, res, project) {
        let body;
        try {
            body = await readJsonBody(req);
        } catch (err) {
            sendJson(res, err.code === "TOO_LARGE" ? 413 : 400, {
                status: "error",
                message: err.message,
            });
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendJson(res, 400, { status: "error", message: "body must be a JSON object" });
            return;
        }

        let agentId = typeof body.agentId === "string" ? body.agentId.trim() : "";
        // The shared settings own the default project agent ("Continuar" with
        // no picker choice); an explicit body agentId still wins.
        if (!agentId && typeof defaultAgentId === "function") {
            try {
                const fallback = defaultAgentId();
                agentId = typeof fallback === "string" ? fallback.trim() : "";
            } catch {
                agentId = "";
            }
        }
        if (!agentId) {
            sendJson(res, 400, { status: "error", message: "agentId is required" });
            return;
        }
        const request = typeof body.request === "string" ? body.request.trim() : "";
        if (request.length > MAX_REQUEST_CHARS) {
            sendJson(res, 400, {
                status: "error",
                message: `request exceeds ${MAX_REQUEST_CHARS} chars`,
            });
            return;
        }
        const target = body.target === "phone" || body.target === "both" ? body.target : "pc";
        const conversation = sanitizeConversation(body.conversation);
        if (Array.isArray(body.conversation) && body.conversation.length > MAX_CONVERSATION_ITEMS) {
            // Bounded silently: only the newest 10 rides along.
            log.info?.(`[project-handoff] conversation trimmed id=${project.id}`);
        }

        const agent = await resolveAgent(agentId);
        if (!agent || !Array.isArray(agent.argv) || agent.argv.length === 0) {
            sendJson(res, 400, { status: "error", message: "unknown or unavailable agent" });
            return;
        }

        let brief = null;
        try {
            brief = await getBrief(project);
        } catch {
            brief = null;
        }

        let filePath;
        try {
            filePath = await writeHandoffFile({
                dataDir,
                project,
                brief,
                request,
                conversation,
            });
        } catch (err) {
            log.warn?.(`[project-handoff] file failed id=${project.id} kind=${err.code ?? "write"}`);
            sendJson(res, err.code === "UNSAFE_PATH" ? 400 : 500, {
                status: "error",
                message: err.code === "UNSAFE_PATH"
                    ? "handoff path failed validation"
                    : "no se pudo escribir el archivo de handoff",
            });
            return;
        }

        // The launch argv comes from the server-side agent table. Only the
        // FIXED prompt (which carries the whitelisted file path) is added.
        let launch;
        try {
            launch = buildHandoffLaunch({
                agentId,
                // `command` is the bare CLI word from the catalog; the shell
                // resolves it on PATH exactly like the agent terminal does.
                command: agentCommandWord(agent),
                handoffPath: filePath,
            });
        } catch (err) {
            log.warn?.(`[project-handoff] launch refused id=${project.id} kind=${err.code ?? "plan"}`);
            sendJson(res, 400, { status: "error", message: "handoff refused" });
            return;
        }

        let terminal;
        try {
            terminal = await manager.create({ cwd: project.path, shell: launch.shellArgv });
        } catch (err) {
            log.warn?.(`[project-handoff] pty failed id=${project.id} kind=${err.code ?? "create"}`);
            sendJson(res, 500, {
                status: "error",
                message: "no se pudo abrir la terminal del proyecto",
            });
            return;
        }

        if (launch.mode === "typed" && launch.typedPrompt) {
            // Agents without a verified initial-prompt flag get the fixed
            // prompt typed in once the process is up.
            setTimeout(() => {
                try {
                    manager.write(terminal.id, `${launch.typedPrompt}\r`);
                } catch {
                    /* terminal already gone */
                }
            }, 1500);
        }

        // The caller (index.mjs) turns this into an idle watcher: the handoff
        // is the only place that knows the PTY belongs to a project door.
        if (typeof onHandoff === "function") {
            try {
                onHandoff({ ptyId: terminal.id, project, agentId });
            } catch (err) {
                log.warn?.(`[project-handoff] onHandoff failed id=${project.id} kind=${err?.code ?? "error"}`);
            }
        }

        const openPcPromise = (target === "pc" || target === "both") && typeof openOnPc === "function"
            ? openOnPc({ id: terminal.id, cwd: project.path }).catch(() => null)
            : Promise.resolve(null);

        const startWith = await captureStartWith(manager, terminal.id, { waitMs, handoffPath: filePath });
        await openPcPromise;

        if (typeof saveMemory === "function") {
            try {
                await saveMemory({ project, request });
            } catch {
                /* memory is a nicety; the handoff already happened */
            }
        }

        const mode = promptPlanFor(agentId).mode;
        log.info?.(
            `[project-handoff] ok id=${project.id} agent=${agentId} mode=${mode} ` +
            `target=${target} startWith=${startWith ? "yes" : "no"} ` +
            `conversation=${conversation.length} engram=${brief?.available === true}`,
        );

        sendJson(res, 200, {
            ptyId: terminal.id,
            path: filePath,
            agentId,
            startWith,
            status: "working",
        });
    }

    return async function handleProjectRoute(req, res, pathname) {
        const match = PROJECT_ACTION.exec(pathname);
        if (!match) return false;
        const rawId = match[1];
        const action = match[2];
        let projectId;
        try {
            projectId = decodeURIComponent(rawId);
        } catch {
            projectId = rawId;
        }
        const project = findProject(projects(), projectId);

        if (action === "resume" && req.method === "GET") {
            if (!project) {
                sendJson(res, 404, { status: "error", message: "project not found" });
                return true;
            }
            await handleResume(req, res, project);
            return true;
        }
        if (action === "handoff" && req.method === "POST") {
            if (!project) {
                // Consume the body so the socket is not left half-read.
                req.resume();
                sendJson(res, 404, { status: "error", message: "project not found" });
                return true;
            }
            await handleHandoff(req, res, project);
            return true;
        }
        return false;
    };
}

/**
 * The bare CLI word a shell must run. `agent.argv` from the registry is
 * `["cmd.exe", "/k", command]` on Windows or `["bash", "-lc", command]`
 * elsewhere, so the word is the last element.
 */
export function agentCommandWord(agent) {
    const argv = Array.isArray(agent?.argv) ? agent.argv : [];
    const last = argv[argv.length - 1];
    if (typeof last === "string" && last.trim() && !last.includes(" ")) return last;
    if (typeof agent?.command === "string" && agent.command.trim()) return agent.command;
    return null;
}

export { PREFIX as PROJECT_ROUTE_PREFIX };
