// Desk PC actions (G4a).
//
// The desk agent only gets a few named PC actions: open a project terminal,
// open a path or URL with the default app, copy text to the clipboard, and run
// an arbitrary shell command after the owner approves it. This module owns the
// argv/validation behind those actions so nothing here ever goes through a
// shell by surprise:
//
//   - open-terminal resolves a REGISTERED project id, never a free-form path,
//     and creates a plain PTY in that project through the existing manager.
//   - open accepts an http(s) URL or an existing local file/folder; UNC,
//     device paths and NTFS alternate-stream syntax are refused like the PTY
//     manager refuses them. Windows hands files to Explorer, which RUNS
//     executables, scripts, installers and shortcuts, so files with those
//     extensions are refused too: the owner must approve them through
//     `idupi-desk run` instead.
//   - A URL is pre-approved only when its host is loopback or when it carries
//     no query and no fragment: a non-local URL with a query can smuggle a
//     secret into a request the owner never saw.
//   - copy and the default-app opener spawn a fixed executable with an argv
//     array.
//   - run is the ONE deliberate shell execution, and it only happens after the
//     desk approval registry says the owner approved it. Its child env is
//     scrubbed of every server token first.

import { exec, execFile, spawn } from "node:child_process";
import { realpathSync, statSync } from "node:fs";
import { basename, extname, resolve as resolvePath } from "node:path";
import { TURN_GRANT_ENV } from "./phone-turn-grants.mjs";

// The owner approves the exact command text, so the command never exceeds
// what the approval card can show in full.
export const MAX_DESK_COMMAND_CHARS = 2000;
export const MAX_DESK_COMMAND_TIMEOUT_MS = 60_000;
export const MAX_DESK_COMMAND_OUTPUT_CHARS = 32_000;
export const MAX_DESK_COPY_CHARS = 100_000;

// Extensions Explorer may EXECUTE (or launch as an installer/shortcut) when it
// opens a file. `open` is pre-approved, so it must never hand one of these to
// the default app; `idupi-desk run` exists for that and asks the owner first.
// The list is the classic Windows blocked-extension set plus the script types
// Windows associations may run.
export const BLOCKED_OPEN_EXTENSIONS = Object.freeze([
    ".ade", ".adp", ".appref-ms", ".application", ".appx", ".appxbundle",
    ".bat", ".cmd", ".com", ".cpl", ".diagcab", ".exe", ".gadget", ".hta",
    ".inf", ".ins", ".isp", ".iso", ".jar", ".jnlp", ".js", ".jse",
    ".library-ms", ".lnk", ".mad", ".maf", ".mag", ".mam", ".maq", ".mar",
    ".mas", ".mat", ".mau", ".mav", ".maw", ".mcf", ".mda", ".mdb", ".mde",
    ".mdt", ".mdw", ".mdz", ".msc", ".msi", ".msp", ".mst", ".msix",
    ".msixbundle", ".ops", ".pcd", ".pif", ".ps1", ".ps1xml", ".ps2",
    ".ps2xml", ".psc1", ".psc2", ".psm1", ".reg", ".scf", ".scr",
    ".settingcontent-ms", ".sh", ".shb", ".shs", ".sys", ".url", ".vb",
    ".vbe", ".vbs", ".vhd", ".vhdx", ".vsmacros", ".vss", ".vst", ".vsw",
    ".ws", ".wsc", ".wsf", ".wsh",
]);

// Loopback hosts whose URLs may carry a query/fragment: nothing leaves the PC.
const LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "::1"]);

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

// Win32 strips trailing dots and spaces from a file name before resolving it,
// so `evil.exe.` and `evil.exe ` open the real executable: check the effective
// name, never the literal one.
function stripTrailingDotsAndSpaces(name) {
    return String(name ?? "").replace(/[ .]+$/, "");
}

/**
 * The blocked extension of `filePath`, or null. Case-insensitive and applied
 * to the effective (trailing dots/spaces stripped) base name.
 *
 * @param {string} filePath
 * @returns {string | null}
 */
export function blockedOpenExtension(filePath) {
    const effective = stripTrailingDotsAndSpaces(basename(String(filePath ?? "")));
    if (effective.length === 0) return null;
    const ext = extname(effective).toLowerCase();
    return ext.length > 0 && BLOCKED_OPEN_EXTENSIONS.includes(ext) ? ext : null;
}

// `C:\file.txt:stream` writes an NTFS alternate data stream; Explorer resolves
// it, so a friendly-looking path can carry a second payload. The drive colon is
// the only one allowed.
function hasAlternateStreamSyntax(text) {
    const withoutDrive = /^[A-Za-z]:/.test(text) ? text.slice(2) : text;
    return withoutDrive.includes(":");
}

function urlHostIsLoopback(hostname) {
    const normalized = String(hostname ?? "").replace(/^\[|\]$/g, "").toLowerCase();
    return LOOPBACK_HOSTS.has(normalized);
}

function resolveUrlTarget(text, trusted = false) {
    if (text.length > 2000) return { ok: false, reason: "url is too long" };
    let url;
    try {
        url = new URL(text);
    } catch {
        return { ok: false, reason: "invalid url" };
    }
    if (url.protocol !== "http:" && url.protocol !== "https:") {
        return { ok: false, reason: "only http and https URLs are allowed" };
    }
    // Trust mode: the owner chose not to be asked, so only the protocol
    // check above applies.
    if (trusted) return { ok: true, kind: "url", value: text };
    if (urlHostIsLoopback(url.hostname)) {
        // A local page (the desk panel, the terminal) may legitimately carry
        // the token in its query/fragment.
        return { ok: true, kind: "url", value: text };
    }
    if (url.search.length > 0 || url.hash.length > 0) {
        return {
            ok: false,
            code: "NEEDS_APPROVAL",
            reason: "a non-local URL with a query string or fragment needs owner approval; use idupi-desk run",
        };
    }
    // A secret can also ride in the path or a subdomain. The server token is
    // 64 hex chars; any long hex or base64url run in a non-local URL needs the
    // owner's approval.
    if (SECRET_LIKE_RUN.test(`${url.hostname}${url.pathname}`)) {
        return {
            ok: false,
            code: "NEEDS_APPROVAL",
            reason: "a non-local URL carrying a long secret-like value needs owner approval; use idupi-desk run",
        };
    }
    return { ok: true, kind: "url", value: text };
}

const SECRET_LIKE_RUN = /[0-9a-f]{32,}|[A-Za-z0-9_-]{40,}/i;

/**
 * Decides whether `target` is a URL or a contained local path.
 *
 * Refusals carry an optional `code`:
 *   - `BLOCKED_TYPE`    an executable/script/shortcut file, or NTFS stream
 *                       syntax in the target.
 *   - `NEEDS_APPROVAL`  a non-loopback URL that carries a query or fragment.
 *
 * With `trusted` (the owner's trust mode is on) the executable denylist and
 * the URL approval rules are skipped; UNC, stream syntax and existence checks
 * still apply.
 *
 * @param {{ target?: unknown, cwd?: string, trusted?: boolean }} input
 * @returns {{ ok: true, kind: "url", value: string } | { ok: true, kind: "path", value: string } | { ok: false, reason: string, code?: string }}
 */
export function resolveOpenTarget({ target, cwd, trusted = false } = {}) {
    const text = String(target ?? "").trim();
    if (text.length === 0) return { ok: false, reason: "target is required" };
    if (/^https?:\/\//i.test(text)) {
        return resolveUrlTarget(text, trusted === true);
    }
    // UNC and device paths name another machine or a device namespace; never
    // hand those to the opener.
    if (text.startsWith("\\\\") || text.startsWith("//")) {
        return { ok: false, reason: "unc paths are not allowed" };
    }
    if (hasAlternateStreamSyntax(text)) {
        return {
            ok: false,
            code: "BLOCKED_TYPE",
            reason: "alternate data stream syntax is not allowed; use idupi-desk run so the owner approves it",
        };
    }
    if (typeof cwd !== "string" || cwd.length === 0) {
        return { ok: false, reason: "working directory is required" };
    }
    const full = resolvePath(cwd, text);
    let stat;
    try {
        stat = statSync(full);
    } catch {
        return { ok: false, reason: "target does not exist" };
    }
    if (!stat.isFile() && !stat.isDirectory()) {
        return { ok: false, reason: "target is not a file or folder" };
    }
    // Folders stay allowed: opening a folder only shows its contents. Files go
    // through the executable denylist; a symlink's real target is checked too,
    // so `nota.txt` cannot point at an .exe.
    if (stat.isFile() && trusted !== true) {
        let real = full;
        try {
            real = realpathSync(full);
        } catch {
            // The entry exists (stat succeeded); keep the literal path.
        }
        if (blockedOpenExtension(full) || blockedOpenExtension(real)) {
            return {
                ok: false,
                code: "BLOCKED_TYPE",
                reason: "executable, script and shortcut files cannot be opened with open; use idupi-desk run so the owner approves it",
            };
        }
    }
    return { ok: true, kind: "path", value: full };
}

/** Removes every server secret from an env object before a child sees it. */
export function scrubDeskEnv(env = process.env) {
    const next = { ...env };
    for (const key of Object.keys(next)) {
        if (key === "IDUPI_TOKEN" || /^IDUPI_.*TOKEN/i.test(key) || key === TURN_GRANT_ENV) {
            delete next[key];
        }
    }
    return next;
}

/**
 * Opens a file, folder or http(s) URL with the default application.
 *
 * @param {{
 *   execFileImpl?: Function,
 *   platform?: string,
 * }} [deps]
 * @returns {(target: string) => Promise<void>}
 */
export function createDefaultAppOpener({
    execFileImpl = execFile,
    platform = process.platform,
} = {}) {
    return function openWithDefaultApp(target) {
        const value = String(target ?? "");
        if (value.length === 0) {
            return Promise.reject(typedError("BAD_TARGET", "target is required"));
        }
        let command;
        let args;
        if (platform === "win32") {
            if (/^https?:\/\//i.test(value)) {
                // ShellExecute through the URL handler: no shell string, no
                // `start` parsing rules.
                command = "rundll32.exe";
                args = ["url.dll,FileProtocolHandler", value];
            } else {
                command = "explorer.exe";
                args = [value];
            }
        } else if (platform === "darwin") {
            command = "open";
            args = [value];
        } else {
            command = "xdg-open";
            args = [value];
        }
        return new Promise((resolve, reject) => {
            try {
                execFileImpl(command, args, { windowsHide: true }, (err) => {
                    // explorer.exe answers 1 even when it opens the window;
                    // only a missing opener is a real failure.
                    if (err && err.code === "ENOENT") {
                        reject(typedError("OPENER_UNAVAILABLE", "no default app opener"));
                        return;
                    }
                    resolve();
                });
            } catch (err) {
                reject(err);
            }
        });
    };
}

/**
 * Copies text to the Windows clipboard through clip.exe (argv, stdin).
 *
 * @param {{ spawnImpl?: Function, platform?: string }} [deps]
 * @returns {(text: string) => Promise<void>}
 */
export function createClipboardCopier({
    spawnImpl = spawn,
    platform = process.platform,
} = {}) {
    return function copyToClipboard(text) {
        const value = String(text ?? "");
        if (value.length === 0) {
            return Promise.reject(typedError("EMPTY_TEXT", "text is required"));
        }
        const command = platform === "win32"
            ? "clip.exe"
            : platform === "darwin"
                ? "pbcopy"
                : "xclip";
        const args = platform === "win32" || platform === "darwin"
            ? []
            : ["-selection", "clipboard"];
        return new Promise((resolve, reject) => {
            let child;
            try {
                child = spawnImpl(command, args, {
                    stdio: ["pipe", "ignore", "ignore"],
                    windowsHide: true,
                });
            } catch (err) {
                reject(err);
                return;
            }
            child.on?.("error", (err) => {
                reject(typedError(
                    err && err.code === "ENOENT" ? "CLIPBOARD_UNAVAILABLE" : "CLIPBOARD_FAILED",
                    err && err.code === "ENOENT"
                        ? "no clipboard tool found"
                        : "clipboard copy failed",
                ));
            });
            child.on?.("close", (code) => {
                if (Number.isInteger(code) && code !== 0) {
                    reject(typedError("CLIPBOARD_FAILED", "clipboard copy failed"));
                    return;
                }
                resolve();
            });
            try {
                child.stdin?.end(value, "utf8");
            } catch (err) {
                reject(err);
            }
        });
    };
}

/**
 * Runs an approved owner command. This is the one deliberate shell execution
 * in the desk: the command string is exactly what the owner approved, in the
 * turn's working directory, with the secret env removed and a hard timeout.
 *
 * @param {{
 *   execImpl?: Function,
 *   env?: Record<string, string | undefined>,
 *   timeoutMs?: number,
 *   maxOutputChars?: number,
 * }} [deps]
 * @returns {(command: string, options: { cwd: string }) => Promise<{ exitCode: number | null, output: string, timedOut: boolean }>}
 */
export function createDeskCommandRunner({
    execImpl = exec,
    env = process.env,
    timeoutMs = MAX_DESK_COMMAND_TIMEOUT_MS,
    maxOutputChars = MAX_DESK_COMMAND_OUTPUT_CHARS,
} = {}) {
    const limitMs = Number.isFinite(timeoutMs) && timeoutMs > 0
        ? Math.floor(timeoutMs)
        : MAX_DESK_COMMAND_TIMEOUT_MS;
    const outputLimit = Number.isFinite(maxOutputChars) && maxOutputChars > 0
        ? Math.floor(maxOutputChars)
        : MAX_DESK_COMMAND_OUTPUT_CHARS;
    const cleanEnv = scrubDeskEnv(env);

    return function runDeskCommand(command, { cwd } = {}) {
        const text = String(command ?? "").trim();
        if (text.length === 0) {
            return Promise.reject(typedError("INVALID_COMMAND", "command is required"));
        }
        if (text.length > MAX_DESK_COMMAND_CHARS) {
            return Promise.reject(typedError("INVALID_COMMAND", "command is too long"));
        }
        if (typeof cwd !== "string" || cwd.length === 0) {
            return Promise.reject(typedError("INVALID_CWD", "working directory is required"));
        }
        return new Promise((resolve) => {
            execImpl(
                text,
                {
                    cwd,
                    env: cleanEnv,
                    timeout: limitMs,
                    maxBuffer: 4 * 1024 * 1024,
                    windowsHide: true,
                },
                (error, stdout, stderr) => {
                    const combined = `${stdout ?? ""}${stderr ?? ""}`.trim();
                    const output = combined.length > outputLimit
                        ? combined.slice(0, outputLimit) + "\n[… salida truncada]"
                        : combined;
                    const exitCode = error
                        ? (Number.isInteger(error.code) ? error.code : null)
                        : 0;
                    resolve({
                        exitCode,
                        output,
                        timedOut: Boolean(error && error.killed),
                    });
                },
            );
        });
    };
}

function findProject(projects, projectId) {
    const list = Array.isArray(projects) ? projects : [];
    const wanted = String(projectId ?? "").trim();
    if (wanted.length === 0) return null;
    const exact = list.find((project) => project && project.id === wanted);
    if (exact) return exact;
    // Forgiving name match, never a path: the prompt lists ids, but an owner
    // request may repeat the visible name.
    const byName = list.find((project) => (
        project && typeof project.name === "string" &&
        project.name.toLowerCase() === wanted.toLowerCase()
    ));
    return byName ?? null;
}

/**
 * Default `openProjectTerminal({ projectId, agentId })` implementation.
 *
 * `agentId` is resolved through the server-side agent table (G1) to the
 * launch argv; the command never comes from the agent or the panel. Without a
 * resolver, or without an agentId, the terminal is a plain shell in the
 * validated project directory. When `openOnPc` (G3) is wired the terminal
 * opens in a PC console window; otherwise the web terminal page is opened.
 *
 * @param {{
 *   projects: () => Array<object>,
 *   createTerminal: (input: { cwd: string, shell?: string[] }) => Promise<object>,
 *   resolveAgent?: ((agentId: string) => Promise<{ argv: string[] } | null>) | null,
 *   defaultAgentId?: (() => string | null) | string | null,
 *   openOnPc?: ((target: { id: string, cwd?: string }) => Promise<object>) | null,
 *   openExternal?: ((url: string) => Promise<void>) | null,
 *   terminalPageUrl?: ((terminal: object) => string) | null,
 * }} options
 */
export function createProjectTerminalOpener({
    projects,
    createTerminal,
    resolveAgent = null,
    defaultAgentId = null,
    openOnPc = null,
    openExternal = null,
    terminalPageUrl = null,
} = {}) {
    return async function openProjectTerminal({ projectId, agentId = null } = {}) {
        const list = typeof projects === "function" ? projects() : projects;
        const project = findProject(list, projectId);
        if (!project) {
            throw typedError("UNKNOWN_PROJECT", "project not found");
        }
        if (!project.path || typeof project.path !== "string") {
            throw typedError("PROJECT_UNAVAILABLE", "project has no path");
        }
        let stat;
        try {
            stat = statSync(project.path);
        } catch {
            throw typedError("PROJECT_UNAVAILABLE", "project directory is not available");
        }
        if (!stat.isDirectory()) {
            throw typedError("PROJECT_UNAVAILABLE", "project path is not a directory");
        }

        let wantedAgent = typeof agentId === "string" && agentId.trim().length > 0
            ? agentId.trim()
            : null;
        // No explicit picker choice: the shared settings decide the default
        // project agent ("Continuar en terminal").
        if (!wantedAgent && defaultAgentId) {
            const fallback = typeof defaultAgentId === "function"
                ? defaultAgentId()
                : defaultAgentId;
            wantedAgent = typeof fallback === "string" && fallback.trim().length > 0
                ? fallback.trim()
                : null;
        }
        let shell;
        if (wantedAgent && typeof resolveAgent === "function") {
            const agent = await resolveAgent(wantedAgent);
            if (!agent || !Array.isArray(agent.argv) || agent.argv.length === 0) {
                throw typedError("UNKNOWN_AGENT", "unknown or unavailable agent");
            }
            shell = agent.argv;
        }
        const terminal = await createTerminal(
            shell ? { cwd: project.path, shell } : { cwd: project.path },
        );

        let openedOnPc = false;
        if (typeof openOnPc === "function" && terminal && typeof terminal.id === "string") {
            try {
                await openOnPc({ id: terminal.id, cwd: project.path });
                openedOnPc = true;
            } catch {
                // Fall back to the web terminal page below.
            }
        }

        let openedInBrowser = false;
        if (!openedOnPc && typeof openExternal === "function" && typeof terminalPageUrl === "function") {
            const url = terminalPageUrl(terminal);
            if (typeof url === "string" && url.length > 0) {
                try {
                    await openExternal(url);
                    openedInBrowser = true;
                } catch {
                    // The terminal exists either way; opening the page is a
                    // courtesy, not the action's success condition.
                }
            }
        }

        return {
            project: { id: project.id, name: project.name ?? project.id },
            terminal,
            agentId: wantedAgent,
            agentApplied: Boolean(shell),
            openedOnPc,
            openedInBrowser,
        };
    };
}
