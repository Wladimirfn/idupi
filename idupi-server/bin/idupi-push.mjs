#!/usr/bin/env node
// idupi-push: publishes a file from the PC so the phone can install it (APK) or
// save and open it (anything else) (apk-delivery T1, deliveries-everything T1).
// Thin I/O shell: argument parsing and formatting live in this file as exported
// pure helpers (a dedicated lib module was outside the T1 file set), while the
// actual delivery work is the server's (lib/delivery-routes.mjs). Token and port
// resolution are REUSED from lib/term-cli.mjs so both CLIs behave identically.

import { readFileSync, writeSync } from "node:fs";
import http from "node:http";
import { basename, dirname, resolve as resolvePath } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

import { HOST, resolvePort, resolveToken } from "../lib/term-cli.mjs";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
// Same layout as bin/idupi-term.mjs and server-auth.mjs: the token file lives
// at the repository root, two levels above idupi-server/bin/.
const TOKEN_PATH = resolvePath(SCRIPT_DIR, "..", "..", ".idupi-token");

const USAGE = `idupi-push — entrega archivos de la PC al teléfono

Uso:
  idupi-push <archivo> [--name <nombre mostrado>]
                             Publica el archivo para el teléfono (APK o cualquier otro)
  idupi-push ls              Lista las entregas publicadas
  idupi-push help            Muestra esta ayuda
`;

const SERVER_UNREACHABLE =
    `No se pudo conectar con IDUPI en ${HOST}:`;
const SERVER_UNREACHABLE_HINT =
    ". ¿Está corriendo? (idupi-server/scripts/start-server.ps1)";
const TOKEN_REJECTED = "Token rechazado: revisa .idupi-token.";
const PUSH_USAGE = "Uso: idupi-push <archivo> [--name <nombre mostrado>]";

let port = 8788;
let token = "";

/**
 * Parses the command line. `argv` excludes `node` and the script path.
 *
 * @param {string[]} [argv]
 * @returns {{ command: "push", file: string, name?: string } | { command: "list" } | { command: "help", error?: string }}
 */
export function parseArgs(argv = []) {
    const args = Array.isArray(argv) ? [...argv] : [];
    if (args.length === 0) {
        return { command: "help", error: "Falta el archivo." };
    }

    const [head, ...rest] = args;
    if (head === "ls" || head === "list") {
        if (rest.length > 0) {
            return { command: "help", error: "Uso: idupi-push ls" };
        }
        return { command: "list" };
    }
    if (head === "help" || head === "--help" || head === "-h") {
        return { command: "help" };
    }
    if (head.startsWith("-")) {
        return { command: "help", error: `Opción desconocida: ${head}` };
    }

    let name;
    for (let i = 0; i < rest.length; i += 1) {
        const arg = rest[i];
        if (arg === "--name") {
            const value = rest[i + 1];
            if (value === undefined || value.startsWith("-")) {
                return { command: "help", error: "Falta el nombre después de --name." };
            }
            name = value;
            i += 1;
            continue;
        }
        if (arg.startsWith("--name=")) {
            name = arg.slice("--name=".length);
            if (name.length === 0) {
                return { command: "help", error: "Falta el nombre después de --name." };
            }
            continue;
        }
        return {
            command: "help",
            error: arg.startsWith("-")
                ? `Opción desconocida: ${arg}`
                : PUSH_USAGE,
        };
    }

    return name === undefined
        ? { command: "push", file: head }
        : { command: "push", file: head, name };
}

/**
 * Melody-free size label for the confirmation line: one decimal, binary MB.
 *
 * @param {number} bytes
 * @returns {string}
 */
export function formatSize(bytes) {
    const value = Number(bytes);
    if (!Number.isFinite(value) || value < 0) return "0.0";
    return (value / (1024 * 1024)).toFixed(1);
}

/**
 * @param {Array<{id: string, name: string, kind?: string, size: number, createdAt: string}>} deliveries
 * @returns {string}
 */
export function formatDeliveryList(deliveries) {
    if (!Array.isArray(deliveries) || deliveries.length === 0) {
        return "No hay entregas.";
    }
    const lines = [`Entregas (${deliveries.length}):`];
    for (const delivery of deliveries) {
        const kind = delivery.kind === "file" ? "file" : "apk";
        lines.push(
            `  ${delivery.id}  ${kind}  ${delivery.name}  ` +
            `${formatSize(delivery.size)} MB  ${delivery.createdAt}`,
        );
    }
    return lines.join("\n");
}

function serverUnreachable() {
    return SERVER_UNREACHABLE + port + SERVER_UNREACHABLE_HINT;
}

function writeOut(text) {
    try {
        writeSync(1, Buffer.from(text, "utf8"));
    } catch {
        try {
            process.stdout.write(text);
        } catch {
            /* stdout is gone: nothing left to say */
        }
    }
}

function fail(message) {
    try {
        writeSync(2, Buffer.from(message + "\n", "utf8"));
    } catch {
        try {
            process.stderr.write(message + "\n");
        } catch {
            /* stderr is gone: nothing left to say */
        }
    }
    process.exit(1);
}

// --- HTTP client -----------------------------------------------------------

function apiRequest(method, path, body) {
    return new Promise((resolve, reject) => {
        const payload = body === undefined
            ? null
            : Buffer.from(JSON.stringify(body), "utf8");
        const headers = { Authorization: `Bearer ${token}` };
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
        // A hung server must not hang a push forever.
        req.setTimeout(20_000, () => req.destroy(new Error("timeout")));
        req.on("error", reject);
        if (payload) req.write(payload);
        req.end();
    });
}

async function pushFile(file, name) {
    const body = name === undefined ? { path: file } : { path: file, name };
    let res;
    try {
        res = await apiRequest("POST", "/api/v1/deliveries", body);
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status === 400) {
        const detail = res.json?.error || res.json?.message || "archivo inválido";
        fail(`No se pudo enviar: ${detail}`);
    }
    if (res.status !== 201) fail(`IDUPI respondió HTTP ${res.status}.`);
    const entry = res.json || {};
    const shownName = entry.name || basename(file);
    writeOut(
        `Enviado al teléfono: ${shownName} ` +
        `(${formatSize(entry.size)} MB, id ${entry.id})\n`,
    );
}

async function listDeliveries() {
    let res;
    try {
        res = await apiRequest("GET", "/api/v1/deliveries");
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status !== 200) fail(`IDUPI respondió HTTP ${res.status}.`);
    writeOut(formatDeliveryList(res.json?.deliveries) + "\n");
}

async function main() {
    const parsed = parseArgs(process.argv.slice(2));
    if (parsed.command === "help") {
        if (parsed.error) {
            writeOut(parsed.error + "\n\n" + USAGE);
            process.exit(1);
        }
        writeOut(USAGE);
        return;
    }

    try {
        port = resolvePort(process.env);
    } catch {
        fail("IDUPI_PORT inválido.");
    }
    token = resolveToken({
        env: process.env,
        tokenPath: TOKEN_PATH,
        readFile: readFileSync,
    });
    if (!token) {
        fail("Falta el token: define IDUPI_TOKEN o crea .idupi-token.");
    }

    if (parsed.command === "list") {
        await listDeliveries();
        return;
    }

    await pushFile(resolvePath(process.cwd(), parsed.file), parsed.name);
}

const invokedDirectly = process.argv[1]
    ? import.meta.url === pathToFileURL(resolvePath(process.argv[1])).href
    : false;

if (invokedDirectly) {
    main().catch((err) => {
        fail(`Error inesperado: ${err?.message || String(err)}`);
    });
}
