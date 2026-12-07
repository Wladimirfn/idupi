// ============================================================================
// idupi-server/scripts/smoke/agent-catalog-terminal-agents.mjs
//
// Smoke check for the gemini, qwen, cmdc, kimi and mcode catalog adapters
// against the real CLIs and settings installed on this PC.
//
// It runs the same catalog service the server uses (stale-while-revalidate,
// provider filtering included) but never imports or starts the IDUPI server.
//
// Privacy: it prints provider ids (with their active flag), model counts and
// the catalog status per agent. It never prints model names, settings values,
// environment values, users or tokens.
//
// Usage (from the repo root):
//   node idupi-server/scripts/smoke/agent-catalog-terminal-agents.mjs
// ============================================================================

import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";

import { createAgentCatalog } from "../../lib/agent-catalog.mjs";
import { createCmdcAdapter } from "../../lib/agent-catalog/cmdc.mjs";
import { createGeminiAdapter } from "../../lib/agent-catalog/gemini.mjs";
import { createKimiAdapter } from "../../lib/agent-catalog/kimi.mjs";
import { createMcAdapter } from "../../lib/agent-catalog/mcode.mjs";
import { createQwenAdapter } from "../../lib/agent-catalog/qwen.mjs";
import { PROBE_TIMEOUT_MS } from "../../lib/agent-catalog/probe.mjs";

const silentLog = { info() {}, warn() {}, error() {} };
const npmRoot = join(process.env.APPDATA ?? join(homedir(), "AppData", "Roaming"), "npm", "node_modules");

/**
 * Runs one CLI without a shell. The npm .cmd shims cannot be spawned directly
 * on Windows, so the Node entry point behind each shim is used when present.
 */
function runCli(entryPath, fallbackName) {
    return (args) => new Promise((resolve) => {
        const command = existsSync(entryPath) ? process.execPath : fallbackName;
        const argv = existsSync(entryPath) ? [entryPath, ...args] : args;
        try {
            execFile(command, argv, {
                windowsHide: true,
                timeout: PROBE_TIMEOUT_MS,
                maxBuffer: 64 * 1024 * 1024,
                encoding: "utf8",
            }, (err, stdout, stderr) => {
                resolve({
                    code: !err ? 0 : (Number.isInteger(err.code) ? err.code : 1),
                    stdout: String(stdout ?? ""),
                    stderr: String(stderr ?? ""),
                    spawnError: Boolean(err && (err.code === "ENOENT" || err.code === "EACCES")),
                });
            });
        } catch {
            resolve({ code: 1, stdout: "", stderr: "", spawnError: true });
        }
    });
}

const readText = (path) => readFile(path, "utf8");
const home = homedir();

const adapters = [
    createGeminiAdapter({
        readText,
        settingsPath: join(home, ".gemini", "settings.json"),
        bundleDir: join(npmRoot, "@google", "gemini-cli", "bundle"),
        log: silentLog,
    }),
    createQwenAdapter({
        readText,
        settingsPath: join(home, ".qwen", "settings.json"),
        packageDir: join(npmRoot, "@qwen-code", "qwen-code"),
        log: silentLog,
    }),
    createCmdcAdapter({
        run: runCli(join(npmRoot, "command-code", "dist", "index.mjs"), "cmdc"),
    }),
    createKimiAdapter({
        readText,
        configPath: join(home, ".kimi-code", "config.toml"),
        log: silentLog,
    }),
    createMcAdapter({
        readText,
        configPath: join(home, ".minimax", "config.yaml"),
        authPaths: [
            join(home, ".minimax", "auth", "prod", "en", "mcode-public", "auth.json"),
            join(home, ".minimax", "auth", "prod", "cn", "mcode-public", "auth.json"),
        ],
        exists: existsSync,
        log: silentLog,
    }),
];

async function main() {
    const catalog = createAgentCatalog({ adapters, watch: false, log: silentLog });
    try {
        await catalog.refresh();
        const snapshot = catalog.getSnapshot();
        let failed = false;
        for (const agent of snapshot.agents) {
            const providers = agent.providers
                .map((provider) => `${provider.id}${provider.keyActive ? "*" : ""}`)
                .join(",") || "-";
            const counts = agent.providers
                .filter((provider) => provider.keyActive)
                .map((provider) => {
                    const count = agent.models.filter((model) => model.provider === provider.id).length;
                    return `${provider.id}:${count}`;
                })
                .join(",") || "-";
            console.log(
                `${agent.id.padEnd(7)} status=${agent.status.padEnd(8)} providers=${providers}`
                + ` models=${agent.models.length} byProvider=${counts}`,
            );
            if (agent.status === "error") failed = true;
        }
        process.exitCode = failed ? 1 : 0;
    } finally {
        catalog.stop();
    }
}

main().catch((err) => {
    console.log(`FAIL ${String(err?.code || err?.name || "unknown")}`);
    process.exitCode = 1;
});
