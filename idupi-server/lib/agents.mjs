// CLI agent discovery for the "open a project terminal with the preferred
// agent" feature (G1).
//
// The catalog below is the ONLY source of launch commands. An agent id that
// arrives from the phone is looked up here; the client can pick an agent, but
// it never supplies the command string that ends up spawned.
//
// Detection probes the PC PATH (where on Windows, which elsewhere). The probe
// is injectable so tests never start a real process.

import { execFile } from "node:child_process";

const DEFAULT_CACHE_MS = 60_000;
const PROBE_TIMEOUT_MS = 4_000;

/**
 * Every agent IDUPI can open a project terminal with. `command` is the
 * executable probed on PATH and the word the PTY shell runs. No client input
 * ever reaches it.
 */
export const AGENT_CATALOG = [
    { id: "claude", label: "Claude Code", command: "claude" },
    { id: "opencode", label: "OpenCode", command: "opencode" },
    { id: "codex", label: "Codex", command: "codex" },
    { id: "gemini", label: "Gemini", command: "gemini" },
    { id: "qwen", label: "Qwen", command: "qwen" },
    { id: "pi", label: "Pi", command: "pi" },
    { id: "cmdc", label: "Command Code", command: "cmdc" },
    { id: "kimi", label: "Kimi Code", command: "kimi" },
    { id: "mcode", label: "MiniMax Code", command: "mcode" },
];

/**
 * Handler-independent probe: runs `where <command>` on Windows and
 * `which <command>` everywhere else, and answers whether PATH resolves it.
 * A missing finder, a timeout or a non-zero exit all mean "not available".
 */
export function defaultProbe(command) {
    return new Promise((resolve) => {
        const finder = process.platform === "win32" ? "where" : "which";
        try {
            execFile(
                finder,
                [String(command)],
                { windowsHide: true, timeout: PROBE_TIMEOUT_MS },
                (err, stdout) => {
                    resolve(!err && String(stdout ?? "").trim().length > 0);
                },
            );
        } catch {
            resolve(false);
        }
    });
}

/**
 * argv that launches one agent inside the PTY. On Windows the CLI is usually a
 * `.cmd` shim, which CreateProcess cannot run directly, so it goes through
 * cmd.exe; `cmd /k` keeps a usable prompt after the agent exits. Elsewhere the
 * command runs through the login shell so PATH/PATHEXT are applied the same
 * way a user's terminal would apply them.
 */
export function agentShellArgv(command) {
    if (process.platform === "win32") return ["cmd.exe", "/k", String(command)];
    return ["bash", "-lc", String(command)];
}

/**
 * Detection registry: caches the probe results for `cacheMs`; `redetect()`
 * always probes again. `commandFor(id)` is the create-time guard: it answers
 * the server-side launch argv only for a currently available agent id.
 *
 * @param {object} [options]
 * @param {(command: string) => Promise<boolean>} [options.probe]
 * @param {{ warn?: Function }} [options.log]
 * @param {() => number} [options.now]
 * @param {number} [options.cacheMs]
 */
export function createAgentRegistry({
    probe = defaultProbe,
    log = console,
    now = () => Date.now(),
    cacheMs = DEFAULT_CACHE_MS,
} = {}) {
    let cache = null; // { at, value }

    async function detect() {
        const results = [];
        for (const entry of AGENT_CATALOG) {
            let available = false;
            try {
                available = (await probe(entry.command)) === true;
            } catch (err) {
                log.warn?.(`[agents] probe ${entry.command} failed: ${err && err.message}`);
                available = false;
            }
            results.push({
                id: entry.id,
                label: entry.label,
                command: entry.command,
                available,
            });
        }
        return results;
    }

    async function list() {
        const at = now();
        if (cache && at - cache.at < cacheMs) return cache.value;
        const value = await detect();
        cache = { at, value };
        return value;
    }

    async function redetect() {
        const value = await detect();
        cache = { at: now(), value };
        return value;
    }

    /** Launch plan for a detected agent id, or null when unknown/unavailable. */
    async function commandFor(agentId) {
        if (typeof agentId !== "string" || agentId === "") return null;
        const agents = await list();
        const found = agents.find((agent) => agent.id === agentId && agent.available);
        if (!found) return null;
        return { id: found.id, command: found.command, argv: agentShellArgv(found.command) };
    }

    return { list, redetect, commandFor };
}
