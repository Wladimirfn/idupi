// idu-pi CLI resolver (updates-inbox T1, S1).
//
// The updates feature never goes through a shell: the installed `idu-pi`
// command is a PowerShell/cmd shim that runs `node "<repo>\dist\src\cli.js"`,
// so this module reads the shim, extracts the quoted cli.js path and runs it
// with process.execPath. An explicit IDUPI_IDUPI_CLI (path to cli.js) wins with
// no fallback: a typo there must fail loudly instead of silently using another
// installation.
//
// runJson rejects with a stable `code` for every failure mode and keeps argv
// and stdout out of the message (argv is owner data, stdout can be a whole
// feed; neither belongs in a log line).

import { execFile as nodeExecFile } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { homedir as osHomedir } from "node:os";
import { dirname, join, sep } from "node:path";

/** Stable failure codes callers can branch on. */
export const IDUPI_CLI_ERROR_CODES = new Set([
    "IDUPI_CLI_NOT_FOUND",
    "IDUPI_CLI_FAILED",
    "IDUPI_CLI_TIMEOUT",
    "IDUPI_CLI_BAD_JSON",
]);

export const DEFAULT_CLI_TIMEOUT_MS = 120000;

const MAX_OUTPUT_BYTES = 8 * 1024 * 1024;
const MAX_ERROR_CHARS = 200;
const QUOTED_JS = /["']([^"']+\.js)["']/g;

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/** Empty string when the shim cannot be read. */
function readIfPresent(readText, path) {
    try {
        return String(readText(path));
    } catch {
        return "";
    }
}

/**
 * Extracts the last quoted cli.js path from a shim. `%~dp0` (cmd's script
 * directory) is expanded so the sibling `idu-pi.cmd` form resolves too.
 */
function extractCliJs(content, shimPath) {
    let candidate = null;
    for (const match of String(content ?? "").matchAll(QUOTED_JS)) {
        const value = match[1].trim();
        if (/cli\.js$/i.test(value)) candidate = value;
    }
    if (!candidate) return null;
    if (/^%~dp0/i.test(candidate)) {
        const base = dirname(shimPath).replace(/[\\/]+$/, "");
        candidate = base + sep + candidate.replace(/^%~dp0[\\/]?/i, "");
    }
    return candidate;
}

/**
 * @param {{
 *   env?: Record<string, string | undefined>,
 *   homedir?: string,
 *   readText?: (path: string) => string,
 *   pathExists?: (path: string) => boolean,
 *   execFileImpl?: Function,
 *   nodePath?: string,
 * }} [deps]
 */
export function createIduPiCli({
    env = process.env,
    homedir = osHomedir(),
    readText = (path) => readFileSync(path, "utf8"),
    pathExists = (path) => existsSync(path),
    execFileImpl = nodeExecFile,
    nodePath = process.execPath,
} = {}) {
    function localAppData() {
        const fromEnv = env?.LOCALAPPDATA;
        if (typeof fromEnv === "string" && fromEnv.trim().length > 0) return fromEnv;
        return join(homedir, "AppData", "Local");
    }

    function requireCliJs(cliJs, source) {
        if (!pathExists(cliJs)) {
            throw typedError(
                "IDUPI_CLI_NOT_FOUND",
                `the idu-pi shim (${source}) points to a missing cli.js: ${cliJs}`,
            );
        }
        return cliJs;
    }

    /** Resolves the cli.js entry point, or throws IDUPI_CLI_NOT_FOUND. */
    function resolve() {
        const override = env?.IDUPI_IDUPI_CLI;
        if (typeof override === "string" && override.trim().length > 0) {
            const target = override.trim();
            if (pathExists(target)) return target;
            throw typedError(
                "IDUPI_CLI_NOT_FOUND",
                `IDUPI_IDUPI_CLI does not exist: ${target}`,
            );
        }

        const binDir = join(localAppData(), "idu-pi", "bin");
        const ps1Path = join(binDir, "idu-pi.ps1");
        const cmdPath = join(binDir, "idu-pi.cmd");

        if (pathExists(ps1Path)) {
            const cliJs = extractCliJs(readIfPresent(readText, ps1Path), ps1Path);
            if (cliJs) return requireCliJs(cliJs, ps1Path);
        }
        if (pathExists(cmdPath)) {
            const cliJs = extractCliJs(readIfPresent(readText, cmdPath), cmdPath);
            if (cliJs) return requireCliJs(cliJs, cmdPath);
        }
        throw typedError(
            "IDUPI_CLI_NOT_FOUND",
            "idu-pi is not installed: no usable shim under %LOCALAPPDATA%\\idu-pi\\bin",
        );
    }

    /** Short, safe failure text: exit/signal data and a bounded stderr tail. */
    function describeExecError(err, timeoutMs, stderr) {
        if (!err) return { code: "IDUPI_CLI_FAILED", message: "idu-pi failed" };
        if (err.code === "ENOENT") {
            return {
                code: "IDUPI_CLI_NOT_FOUND",
                message: "idu-pi executable not found",
            };
        }
        if (err.killed || err.signal) {
            return {
                code: "IDUPI_CLI_TIMEOUT",
                message: `idu-pi did not answer within ${timeoutMs} ms`,
            };
        }
        const stderrLine = String(stderr ?? err.stderr ?? "")
            .split(/\r?\n/)
            .map((line) => line.trim())
            .filter(Boolean)
            .pop();
        const detail = stderrLine
            ? `: ${stderrLine.slice(0, MAX_ERROR_CHARS)}`
            : "";
        const exit = err.code !== undefined && err.code !== null ? ` (exit ${err.code})` : "";
        return {
            code: "IDUPI_CLI_FAILED",
            message: `idu-pi failed${exit}${detail}`,
        };
    }

    function execNode(cliJs, args, timeoutMs) {
        return new Promise((resolvePromise, reject) => {
            let settled = false;
            const settle = (fn, value) => {
                if (settled) return;
                settled = true;
                fn(value);
            };
            let child;
            try {
                child = execFileImpl(
                    nodePath,
                    [cliJs, ...args],
                    {
                        timeout: timeoutMs,
                        windowsHide: true,
                        maxBuffer: MAX_OUTPUT_BYTES,
                        encoding: "utf8",
                    },
                    (err, stdout, stderr) => {
                        if (err) {
                            const { code, message } = describeExecError(err, timeoutMs, stderr);
                            settle(reject, typedError(code, message));
                            return;
                        }
                        settle(resolvePromise, String(stdout ?? ""));
                    },
                );
            } catch (err) {
                const { code, message } = describeExecError(err, timeoutMs, "");
                settle(reject, typedError(code, message));
                return;
            }
            // One-shot runs get no stdin (same reason as inbox-agent.mjs:
            // a CLI can block while an inherited stdin pipe stays open).
            try {
                child?.stdin?.end?.();
            } catch {
                // A fake or already-exited child has nothing to close.
            }
        });
    }

    /**
     * Runs `node <cli.js> ...args` and parses stdout as JSON.
     * @param {string[]} args
     * @param {{ timeoutMs?: number }} [options]
     */
    async function runJson(args, { timeoutMs = DEFAULT_CLI_TIMEOUT_MS } = {}) {
        const cliJs = resolve();
        const stdout = await execNode(cliJs, args, timeoutMs);
        try {
            return JSON.parse(stdout);
        } catch {
            throw typedError(
                "IDUPI_CLI_BAD_JSON",
                "idu-pi returned output that is not JSON",
            );
        }
    }

    return { resolve, runJson };
}
