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
//   idupi-desk present --template <name> --title <t> [--subtitle <s>]
//                      --images <paths...> [--notes]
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
import {
    MAX_PRESENTATION_IMAGES,
    MAX_PRESENTATION_SUBTITLE_CHARS,
    MAX_PRESENTATION_TITLE_CHARS,
} from "../lib/presentation-builder.mjs";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const TOKEN_PATH = resolvePath(SCRIPT_DIR, "..", "..", ".idupi-token");

export const USAGE = `idupi-desk — acciones de la PC para el escritorio IDUPI

Uso:
  idupi-desk open-terminal <projectId> [--agent <agentId>]
                                        Abre una terminal en ese proyecto
  idupi-desk open <ruta|url>             Abre un archivo, carpeta o página con la app predeterminada
  idupi-desk copy "<texto>"              Copia el texto al portapapeles
  idupi-desk run "<comando>"             Ejecuta un comando (pide aprobación en el escritorio)
  idupi-desk present --template <nombre> --title <título> [--subtitle <subtítulo>]
                     --images <rutas...> [--notes]
                                        Arma una presentación con esas imágenes y la entrega
                                        al teléfono por Entregas

El comando run solo funciona dentro de un pedido activo del escritorio.
present usa una plantilla de idupi-server/data/presentation-templates
(la plantilla neutra se llama "idupi").
`;

// 260 s: the approval may wait 120 s and the approved command may run 60 s,
// with room for scheduling. The Bash tool of the agent is configured above
// this value (BASH_DEFAULT_TIMEOUT_MS) so the turn does not cut it earlier.
const RUN_TIMEOUT_MS = 260_000;
const ACTION_TIMEOUT_MS = 30_000;
// Building a deck with python-pptx takes seconds; the phone delivery snapshot
// copies it. 150 s leaves room without making a stuck build look alive forever.
const PRESENT_TIMEOUT_MS = 150_000;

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

    if (head === "present") return parsePresentArgs(rest);

    return { command: "help", unknown: head };
}

const PRESENT_USAGE =
    "Uso: idupi-desk present --template <nombre> --title <título> " +
    "[--subtitle <subtítulo>] --images <rutas...> [--notes]";

/**
 * `present --template <name> --title <t> [--subtitle <s>] --images <paths...>
 * [--notes]`: one deck from already-pulled images. The template is looked up
 * by name on the server; image paths must be absolute local files.
 */
function parsePresentArgs(rest) {
    let template = null;
    let title = null;
    let subtitle = null;
    let notes = false;
    const images = [];

    for (let index = 0; index < rest.length; index += 1) {
        const token = rest[index];
        if (token === "--notes") {
            notes = true;
            continue;
        }
        if (token === "--template" || token === "--title" || token === "--subtitle") {
            const value = rest[index + 1];
            if (typeof value !== "string" || value.trim().length === 0 || value.startsWith("--")) {
                return { command: "error", error: PRESENT_USAGE };
            }
            if (token === "--template") template = value.trim();
            if (token === "--title") title = value.trim();
            if (token === "--subtitle") subtitle = value.trim();
            index += 1;
            continue;
        }
        if (token === "--images") {
            let cursor = index + 1;
            while (cursor < rest.length && !rest[cursor].startsWith("--")) {
                if (rest[cursor].trim().length > 0) images.push(rest[cursor]);
                cursor += 1;
            }
            if (images.length === 0) return { command: "error", error: PRESENT_USAGE };
            index = cursor - 1;
            continue;
        }
        return { command: "error", error: PRESENT_USAGE };
    }

    if (!template || !title || images.length === 0) {
        return { command: "error", error: PRESENT_USAGE };
    }
    if (template.length > 80) {
        return { command: "error", error: "El nombre de la plantilla es demasiado largo." };
    }
    if (title.length > MAX_PRESENTATION_TITLE_CHARS) {
        return { command: "error", error: "El título es demasiado largo." };
    }
    if (subtitle !== null && subtitle.length > MAX_PRESENTATION_SUBTITLE_CHARS) {
        return { command: "error", error: "El subtítulo es demasiado largo." };
    }
    if (images.length > MAX_PRESENTATION_IMAGES) {
        return {
            command: "error",
            error: `Puedes usar hasta ${MAX_PRESENTATION_IMAGES} imágenes.`,
        };
    }
    return {
        command: "present",
        template,
        title,
        ...(subtitle !== null ? { subtitle } : {}),
        images,
        notes,
    };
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
        fail(res.json?.code === "TURN_ENDED"
            ? "El pedido terminó antes de que la aprobación llegara; no se ejecutó nada."
            : "Este comando necesita un pedido activo del escritorio.");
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
        const code = res.json?.code;
        if (code === "BLOCKED_TYPE") {
            fail("No abro ejecutables, scripts ni accesos directos desde open. Usa `idupi-desk run` (pide aprobación del dueño).");
            return;
        }
        if (code === "NEEDS_APPROVAL") {
            fail("Esa URL necesita aprobación: usa `idupi-desk run` (pide aprobación del dueño).");
            return;
        }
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
        const code = res.json?.code;
        if (code === "HIDDEN_CHARACTERS") {
            fail("El comando contiene caracteres ocultos; no se ejecutó.");
        } else if (res.status === 413) {
            fail("El comando es demasiado largo.");
        } else {
            fail("No pude ejecutar el comando.");
        }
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

async function runPresent(parsed) {
    const res = await postAction(
        "/api/v1/desk/presentations",
        {
            template: parsed.template,
            title: parsed.title,
            ...(parsed.subtitle ? { subtitle: parsed.subtitle } : {}),
            images: parsed.images,
            notes: parsed.notes === true,
        },
        PRESENT_TIMEOUT_MS,
    );
    if (!res) return;
    if (res.status === 401) {
        fail("El token de la PC no es válido.");
        return;
    }
    if (res.status === 201) {
        const id = res.json?.delivery?.id;
        const slides = Number.isInteger(res.json?.slides) ? res.json.slides : 0;
        if (typeof id !== "string" || id.length === 0) {
            fail("IDUPI no confirmó la entrega.");
            return;
        }
        const count = slides === 1 ? "1 diapositiva" : `${slides} diapositivas`;
        writeOut(`Presentación lista (${count}). Entrega: ${id}.\n`);
        return;
    }

    const code = res.json?.code;
    if (code === "UNKNOWN_TEMPLATE") {
        const names = Array.isArray(res.json?.templates) ? res.json.templates : [];
        const available = names.length > 0
            ? ` Disponibles: ${names.join(", ")}.`
            : " No hay plantillas guardadas todavía.";
        fail(`No existe la plantilla "${parsed.template}".${available}`);
        return;
    }
    if (code === "PYTHON_MISSING") {
        fail("Falta Python con python-pptx en la PC para armar presentaciones.");
        return;
    }
    if (code === "TOO_MANY_IMAGES") {
        fail(`Puedes usar hasta ${MAX_PRESENTATION_IMAGES} imágenes.`);
        return;
    }
    if (res.status === 413) {
        fail("La presentación es demasiado grande para el servidor.");
        return;
    }
    const detail = typeof res.json?.error === "string" ? `: ${res.json.error}` : "";
    fail(`No pude armar la presentación (HTTP ${res.status})${detail}.`);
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
    if (parsed.command === "present") return runPresent(parsed);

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
