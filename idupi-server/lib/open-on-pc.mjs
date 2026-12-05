// "Continuar en PC" (G3): opens a visible console window on the PC that runs
// `idupi-term attach <id>`, so the owner can sit down and keep working on the
// SAME live PTY the phone is showing.
//
// Everything here is server-side: the terminal id and the cwd come from the
// manager entry, never from the request body. The only client input is the id
// in the URL, and it must already name a live terminal before this runs.
//
// Two window strategies:
//   - Windows Terminal (`wt -w new nt ...`) when it is on PATH or in the
//     per-user WindowsApps alias directory;
//   - otherwise `cmd /c start "IDUPI" node idupi-term.mjs attach <id>`.
//
// The child is spawned detached so the window outlives the request, and its
// environment is scrubbed of the agent harness variables a server started from
// a coding agent inherits (and TERM is pinned: a `dumb` value leaked into PTYs
// once and broke the shells).

import { spawn as nodeSpawn } from "node:child_process";
import { existsSync } from "node:fs";
import { basename, join } from "node:path";
import { fileURLToPath } from "node:url";

const DEFAULT_SCRIPT = fileURLToPath(new URL("../bin/idupi-term.mjs", import.meta.url));
const TERM_VALUE = "xterm-256color";
// Manager ids are `pty-` + hex, but the pattern is the check that keeps any
// unexpected value out of the cmd command string.
const ID_PATTERN = /^[A-Za-z0-9_-]+$/;
const STRIPPED_ENV = [/^CLAUDE_CODE_/i, /^CLAUDECODE$/i, /^AI_AGENT$/i];

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/**
 * Child environment for the window: the harness variables are removed and TERM
 * is set to a value every terminal emulator on the PC understands.
 */
export function sanitizeChildEnv(env = process.env) {
    const clean = {};
    for (const [key, value] of Object.entries(env || {})) {
        if (STRIPPED_ENV.some((pattern) => pattern.test(key))) continue;
        clean[key] = value;
    }
    clean.TERM = TERM_VALUE;
    return clean;
}

/** Window title suffix: the project folder name, or a neutral fallback. */
export function labelFor(cwd) {
    const trimmed = String(cwd ?? "").replace(/[\\/]+$/, "");
    // The cmd.exe fallback runs with verbatim arguments, where `%`, `^`, `&`
    // or `!` in a folder name could still be interpreted: keep a safe subset.
    const safe = basename(trimmed).replace(/[^\p{L}\p{N} ._-]/gu, "").trim().slice(0, 60);
    return safe || "terminal";
}

/**
 * Locates a Windows executable by name: PATH first, then the per-user
 * WindowsApps alias directory where `wt.exe` lives. Injectable so tests never
 * touch the real filesystem.
 */
export function defaultFindExecutable(name, env = process.env) {
    if (process.platform !== "win32") return null;
    const dirs = String(env.PATH || "")
        .split(";")
        .filter(Boolean);
    if (env.LOCALAPPDATA) {
        dirs.push(join(env.LOCALAPPDATA, "Microsoft", "WindowsApps"));
    }
    for (const dir of dirs) {
        for (const ext of ["", ".exe", ".cmd", ".bat"]) {
            const candidate = join(dir, `${name}${ext}`);
            try {
                if (existsSync(candidate)) return candidate;
            } catch {
                /* unreadable directory: keep looking */
            }
        }
    }
    return null;
}

/**
 * Pure argv plan for one launcher. All values are server-owned; the id is
 * validated here as the last line of defence. Returns
 * `{ command, args, windowsVerbatimArguments? }`.
 */
export function buildLaunchPlan({
    launcher,
    id,
    label,
    nodePath,
    scriptPath,
    wtPath = "wt.exe",
    cmdPath = "cmd.exe",
}) {
    if (!ID_PATTERN.test(String(id ?? ""))) {
        throw typedError("BAD_REQUEST", "invalid terminal id");
    }
    if (launcher === "wt") {
        return {
            command: wtPath,
            args: [
                "-w", "new",
                "nt",
                "--title", `IDUPI · ${label}`,
                nodePath,
                scriptPath,
                "attach",
                id,
            ],
        };
    }
    if (launcher === "cmd") {
        // `start` only exists inside cmd, which re-parses the string. Every
        // value is quoted and the id is pattern-checked, so nothing the caller
        // controls is interpolated raw.
        return {
            command: cmdPath,
            args: [
                "/d", "/s", "/c",
                `start "IDUPI · ${label}" "${nodePath}" "${scriptPath}" attach ${id}`,
            ],
            windowsVerbatimArguments: true,
        };
    }
    throw typedError("BAD_CONFIG", `unknown launcher: ${launcher}`);
}

/**
 * Builds the launcher used by `POST /api/v1/pty/:id/open-on-pc`.
 *
 * @param {object} [options]
 * @param {Function} [options.spawn] child_process.spawn, injectable for tests.
 * @param {(name: string, env: object) => string | null} [options.findExecutable]
 * @param {string} [options.nodePath] node binary the window runs.
 * @param {string} [options.scriptPath] absolute idupi-term.mjs.
 * @param {object} [options.env] environment the server was started with.
 * @param {string} [options.platform]
 * @param {{ warn?: Function }} [options.log] receives the id and outcome only.
 * @returns {(target: { id: string, cwd?: string }) => Promise<{ launcher: "wt" | "cmd" }>}
 */
export function createOpenOnPcLauncher({
    spawn = nodeSpawn,
    findExecutable = defaultFindExecutable,
    nodePath = process.execPath,
    scriptPath = DEFAULT_SCRIPT,
    env = process.env,
    platform = process.platform,
    log = console,
} = {}) {
    return async function launchOnPc({ id, cwd } = {}) {
        if (platform !== "win32") {
            throw typedError("UNSUPPORTED", "abrir en el PC solo está disponible en Windows");
        }
        const wtPath = findExecutable("wt", env);
        const launcher = wtPath ? "wt" : "cmd";
        const plan = buildLaunchPlan({
            launcher,
            id,
            label: labelFor(cwd),
            nodePath,
            scriptPath,
            wtPath: wtPath || "wt.exe",
            cmdPath: env.ComSpec || "cmd.exe",
        });
        await new Promise((resolve, reject) => {
            let child;
            try {
                child = spawn(plan.command, plan.args, {
                    detached: true,
                    stdio: "ignore",
                    windowsHide: launcher === "wt",
                    env: sanitizeChildEnv(env),
                    windowsVerbatimArguments: plan.windowsVerbatimArguments === true,
                });
            } catch (err) {
                reject(typedError("SPAWN_FAILED", err && err.message));
                return;
            }
            child.once("error", (err) => {
                reject(typedError("SPAWN_FAILED", err && err.message));
            });
            // 'spawn' means the OS accepted the process; the window itself is
            // the child's business from here on.
            child.once("spawn", () => {
                // An error after a successful spawn must not crash the server.
                child.on("error", (err) => {
                    log.warn?.(`[open-on-pc] ${id} post-spawn error: ${err && (err.code || err.message)}`);
                });
                child.unref();
                resolve();
            });
        });
        log.info?.(`[open-on-pc] ${id} -> ${launcher}`);
        return { launcher };
    };
}
