#!/usr/bin/env node
// idupi-desk: PC actions for the desk agent (G4a).
//
// This is the helper CLI the desk profile is allowed to run. It is a thin I/O
// shell: parsing and formatting are exported pure functions so node:test can
// cover them without a server, and the HTTP work only runs when the file is
// invoked directly. Token and port resolution are reused from lib/term-cli.mjs
// so every PC CLI behaves identically.
//
// Commands:
//   idupi-desk open-terminal <projectId> [--agent <agentId>]
//   idupi-desk open <path|url>
//   idupi-desk copy "<text>"
//   idupi-desk run "<command>"
//
// `run` is the interesting one: the server parks the command in the desk panel
// and answers only after the owner approves it (or immediately in Modo
// confianza). The CLI carries the live turn id from IDUPI_DESK_TURN_ID in one
// header, so a command that was not created by a running desk turn is refused.
//
// The bearer token is read from .idupi-token (or IDUPI_TOKEN) exactly like the
// other CLIs; it is never printed, never put in a URL and never passed as an
// argument.

import http from "node:http";
import { readFileSync, writeSync } from "node:fs";
import { dirname, resolve as resolvePath } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

import { HOST, resolvePort, resolveToken } from "../lib/term-cli.mjs";
import { DESK_TURN_HEADER, DESK_TURN_ID_ENV } from "../lib/desk-agent.mjs";
import {
    MAX_DESK_COMMAND_CHARS,
    MAX_DESK_COPY_CHARS,
} from "../lib/desk-actions.mjs";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const TOKEN_PATH = resolvePath(SCRIPT_DIR, "..", "..", ".idupi-token");

export const USAGE = `idupi-desk — acciones de la PC para el escritorio IDUPI

Uso:
  idupi-desk open-terminal <projectId> [--agent <agentId>]
                                        Abre una terminal en ese proyecto
  idupi-desk open <ruta|url>             Abre un archivo, carpeta o página con la app predeterminada
  idupi-desk copy "<texto>"              Copia el texto al portapapeles
  idupi-desk run "<comando>"             Ejecuta un comando (pide aprobación en el escritorio)

El comando run solo funciona dentro de un pedido activo del escritorio.
`;

// 260 s: the approval may wait 120 s and the approved command may run 60 s,
// with room for scheduling. The Bash tool of the agent is configured above
// this value (BASH_DEFAULT_TIMEOUT_MS) so the turn does not cut it earlier.
const RUN_TIMEOUT_MS = 260_000;
const ACTION_TIMEOUT_MS = 30_000;

/**
 * Parses argv (without node and the script path).
 *
 * @param {string[]} [argv]
 * @returns {{ command: string, projectId?: string, agentId?: string, target?: string, text?: string, error?: string }}
 */
export function parseDeskArgs(argv = []) {
    const args = Array.isArray(argv) ? [...argv] : [];
    const [head, ...rest] = args;
    if (!head || head === "help" || head === "--help" || head === "-h") {
        return { command: "help" };
    }

    if (head === "open-terminal") {
        let projectId = "";
        let agentId = null;
        for (let index = 0; index < rest.length; index += 1) {
            const value = rest[index];
            if (value === "--agent") {
                agentId = rest[index + 1] ?? null;
                if (!agentId) return { command: "error", error: "Falta el valor de --agent." };
                index += 1;
                continue;
            }
            if (!projectId) {
                projectId = value;
                continue;
            }
            return { command: "error", error: `Argumento inesperado: ${value}` };
        }
        if (!projectId) {
            return { command: "error", error: "Uso: idupi-desk open-terminal <projectId> [--agent <agentId>]" };
        }
        return { command: "open-terminal", projectId, ...(agentId ? { agentId } : {}) };
    }

    if (head === "open") {
        const target = rest.join(" ").trim();
        if (!target) return { command: "error", error: "Uso: idupi-desk open <ruta|url>" };
        return { command: "open", target };
    }

    if (head === "copy") {
        const text = rest.join(" ");
        if (text.trim().length === 0) {
            return { command: "error", error: "Uso: idupi-desk copy \"<texto>\"" };
        }
        if (text.length > MAX_DESK_COPY_CHARS) {
            return { command: "error", error: "El texto es demasiado largo." };
        }
        return { command: "copy", text };
    }

    if (head === "run") {
        const command = rest.join(" ").trim();
        if (!command) return { command: "error", error: "Uso: idupi-desk run \"<comando>\"" };
        if (command.length > MAX_DESK_COMMAND_CHARS) {
            return { command: "error", error: "El comando es demasiado largo." };
        }
        return { command: "run", command };
    }

    return { command: "help", unknown: head };
}

/**
 * Header that carries the live desk turn id, when the server launched this
 * CLI for one. The id comes only from the child env the runner set; a file or
 * a command can never mint one.
 */
export function deskTurnHeader(env = process.env) {
    const turnId = env && typeof env === "object" ? env[DESK_TURN_ID_ENV] : undefined;
    if (typeof turnId !== "string" || turnId.length === 0) return {};
    return { [DESK_TURN_HEADER]: turnId };
}

function writeOut(text) {
    writeSync(1, text);
}

function writeErr(text) {
    try {
        writeSync(2, text);
    } catch {
        /* stderr is gone: nothing left to say */
    }
}

function fail(message) {
    writeErr(`${message}\n`);
    process.exitCode = 1;
}

const token = resolveToken({
    env: process.env,
    tokenPath: TOKEN_PATH,
    readFile: readFileSync,
});

let port = 8788;
try {
    port = resolvePort(process.env);
} catch (err) {
    fail(`IDUPI_PORT inválido: ${err?.message || err}`);
}

function apiRequest(method, path, body, timeoutMs = ACTION_TIMEOUT_MS, extraHeaders = null) {
    return new Promise((resolve, reject) => {
        const payload = body === undefined
            ? null
            : Buffer.from(JSON.stringify(body), "utf8");
        const headers = {
            Authorization: `Bearer ${token}`,
            ...(extraHeaders && typeof extraHeaders === "object" ? extraHeaders : {}),
        };
        if (payload) {
            headers["Content-Type"] = "application/json";
            headers["Content-Length"] = String(payload.length);
        }
        const req = http.request(
            // agent: false keeps one request/response from holding the process
            // open through the global keep-alive pool.
            { host: HOST, port, method, path, headers, agent: false },
            (res) => {
                const chunks = [];
                res.on("data", (chunk) => chunks.push(chunk));
                res.on("error", reject);
                res.on("end", () => {
                    const text = Buffer.concat(chunks).toString("utf8");
                    let json = null;
                    if (text) {
                        try {
                            json = JSON.parse(text);
                        } catch {
                            /* non-JSON error bodies are reported by status */
                        }
                    }
                    resolve({ status: res.statusCode, json, text });
                });
            },
        );
        req.setTimeout(timeoutMs, () => req.destroy(new Error("timeout")));
        req.on("error", reject);
        if (payload) req.write(payload);
        req.end();
    });
}

function serverUnreachable() {
    return "El servidor IDUPI no está disponible. Enciéndelo en la PC.";
}

async function postAction(path, body, timeoutMs) {
    let res;
    try {
        res = await apiRequest("POST", path, body, timeoutMs, deskTurnHeader(process.env));
    } catch {
        fail(serverUnreachable());
        return null;
    }
    if (res.status === 401) {
        fail("El token de la PC no es válido.");
        return null;
    }
    if (res.status === 409) {
        fail("Este comando necesita un pedido activo del escritorio.");
        return null;
    }
    return res;
}

async function runOpenTerminal(parsed) {
    const res = await postAction("/api/v1/desk/actions/open-terminal", {
        projectId: parsed.projectId,
        ...(parsed.agentId ? { agentId: parsed.agentId } : {}),
    });
    if (!res) return;
    if (res.status !== 200) {
        fail(res.status === 404 ? "No encontré ese proyecto." : "No pude abrir la terminal en ese proyecto.");
        return;
    }
    const project = res.json?.project?.name || parsed.projectId;
    const terminalId = res.json?.terminal?.id || "";
    writeOut(`Terminal abierta en ${project}${terminalId ? ` (${terminalId})` : ""}.\n`);
}

async function runOpen(parsed) {
    const res = await postAction("/api/v1/desk/actions/open", { target: parsed.target });
    if (!res) return;
    if (res.status !== 200) {
        fail("No pude abrir eso en la PC.");
        return;
    }
    writeOut("Listo, lo abrí en la PC.\n");
}

async function runCopy(parsed) {
    const res = await postAction("/api/v1/desk/actions/copy", { text: parsed.text });
    if (!res) return;
    if (res.status !== 200) {
        fail("No pude copiar el texto al portapapeles.");
        return;
    }
    writeOut("Texto copiado al portapapeles.\n");
}

async function runCommand(parsed) {
    const res = await postAction("/api/v1/desk/actions/run", { command: parsed.command }, RUN_TIMEOUT_MS);
    if (!res) return;
    if (res.status !== 200) {
        fail(res.status === 413 ? "El comando es demasiado largo." : "No pude ejecutar el comando.");
        return;
    }
    const status = res.json?.status;
    if (status === "rejected") {
        fail("La aprobación fue rechazada en el escritorio.");
        return;
    }
    if (status === "timeout") {
        fail("La aprobación venció sin respuesta; no se ejecutó nada.");
        return;
    }
    if (status === "cancelled") {
        fail("El pedido terminó antes de que la aprobación llegara; no se ejecutó nada.");
        return;
    }
    if (status !== "ok") {
        fail("El servidor no confirmó la ejecución.");
        return;
    }
    const output = typeof res.json?.output === "string" ? res.json.output : "";
    if (output.length > 0) writeOut(output.endsWith("\n") ? output : output + "\n");
    if (Number.isInteger(res.json?.exitCode) && res.json.exitCode !== 0) {
        writeOut(`[código de salida: ${res.json.exitCode}]\n`);
    }
}

async function main() {
    const parsed = parseDeskArgs(process.argv.slice(2));

    if (parsed.command === "help" || parsed.command === "error") {
        if (parsed.command === "error") writeErr(`${parsed.error}\n\n`);
        writeOut(USAGE);
        if (parsed.command === "error") process.exitCode = 1;
        return;
    }
    if (!token) {
        fail("Falta el token de la PC. Inicia el servidor IDUPI una vez para generarlo.");
        return;
    }

    if (parsed.command === "open-terminal") return runOpenTerminal(parsed);
    if (parsed.command === "open") return runOpen(parsed);
    if (parsed.command === "copy") return runCopy(parsed);
    if (parsed.command === "run") return runCommand(parsed);

    writeOut(USAGE);
}

const invokedDirectly = process.argv[1]
    ? import.meta.url === pathToFileURL(resolvePath(process.argv[1])).href
    : false;

if (invokedDirectly) {
    main().catch((err) => {
        fail(`Error inesperado: ${err?.message || String(err)}`);
    });
}
