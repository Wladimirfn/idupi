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
//   idupi-desk add-project "<path>"
//   idupi-desk open <path|url>
//   idupi-desk copy "<text>"
//   idupi-desk run "<command>"
//   idupi-desk present --template <name> --title <t> [--subtitle <s>]
//                      --images <paths...> [--notes]
//   idupi-desk screen <screenshot|click|move|drag|type|key|scroll|open-app|batch>
//                      (see SCREEN_USAGE below; coordinates are screenshot px)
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
import {
    MAX_APP_NAME_CHARS,
    MAX_BATCH_STEPS,
    MAX_TYPE_CHARS,
} from "../lib/desk-computer.mjs";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const TOKEN_PATH = resolvePath(SCRIPT_DIR, "..", "..", ".idupi-token");

export const SCREEN_USAGE = `Comandos de idupi-desk screen:
  windows                      Lista las ventanas abiertas (título, app, posición; la activa va marcada)
  tabs                         Lista las pestañas abiertas de Brave/Chrome/Edge por ventana
  screenshot [--window|--desktop|--monitor <n>]
                               Captura en un PNG: por defecto el monitor de la
                               ventana activa; --desktop toda la pantalla virtual;
                               --monitor un monitor (0, 1, ...); --window la ventana activa
  click <x> <y> [--right] [--double]
  move <x> <y>
  drag <x1> <y1> <x2> <y2>
  type "<texto>"               Escribe texto en la ventana activa
  key <combinación>            Una tecla o atajo: ctrl+s, alt+tab, enter, win
  scroll <dx> <dy>             Rueda: dy positivo baja, dx positivo va a la derecha
  open-app <nombre>            Abre una app del menú Inicio o instalada (solo el nombre)
  batch <json>                 Hasta ${MAX_BATCH_STEPS} pasos: [{"action":"click","x":10,"y":20}]

Las coordenadas son las de la última captura. La primera acción de un pedido
pide permiso una vez ("IDUPI quiere usar tu PC") salvo en Modo confianza.
Los errores llegan como CÓDIGO: mensaje (INVALID_KEY, INVALID_POINT, ...).`;

export const USAGE = `idupi-desk — acciones de la PC para el escritorio IDUPI

Uso:
  idupi-desk open-terminal <projectId> [--agent <agentId>]
                                        Abre una terminal en ese proyecto
  idupi-desk add-project "<ruta>"       Registra una carpeta existente como proyecto
  idupi-desk open <ruta|url>             Abre un archivo, carpeta o página con la app predeterminada
  idupi-desk copy "<texto>"              Copia el texto al portapapeles
  idupi-desk run "<comando>"             Ejecuta un comando (pide aprobación en el escritorio)
  idupi-desk present --template <nombre> --title <título> [--subtitle <subtítulo>]
                     --images <rutas...> [--notes]
                                        Arma una presentación con esas imágenes y la entrega
                                        al teléfono por Entregas
  idupi-desk screen <comando>           Controla la PC: captura, mouse, teclado y apps
                                        (los comandos están abajo)

El comando run solo funciona dentro de un pedido activo del escritorio.
present usa una plantilla de idupi-server/data/presentation-templates
(la plantilla neutra se llama "idupi").

${SCREEN_USAGE}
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

    if (head === "add-project") {
        const target = rest.join(" ").trim();
        if (!target) return { command: "error", error: "Uso: idupi-desk add-project \"<ruta>\"" };
        return { command: "add-project", target };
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
        // `command` names the action; the shell text travels in its own field.
        return { command: "run", shellCommand: command };
    }

    if (head === "present") return parsePresentArgs(rest);
    if (head === "screen") return parseScreenArgs(rest);

    return { command: "help", unknown: head };
}


function screenNumber(raw) {
    if (typeof raw !== "string" || !/^-?\d+$/.test(raw)) return null;
    const value = Number(raw);
    return Number.isSafeInteger(value) && value >= 0 && value <= 100_000 ? value : null;
}

/**
 * `screen <action> ...`: parsing only. The server validates again and owns
 * every safety rule, so this stays a thin argv-to-JSON translation.
 */
function parseScreenArgs(rest) {
    const [head, ...tail] = rest;
    if (!head) return { command: "error", error: SCREEN_USAGE };
    const action = head.toLowerCase();

    if (action === "screenshot") {
        let windowOnly = false;
        let desktop = false;
        let monitor = null;
        for (let index = 0; index < tail.length; index += 1) {
            const token = tail[index];
            if (token === "--window") {
                windowOnly = true;
                continue;
            }
            if (token === "--desktop") {
                desktop = true;
                continue;
            }
            if (token === "--monitor") {
                const raw = tail[index + 1];
                const value = screenNumber(raw);
                if (value === null) return { command: "error", error: SCREEN_USAGE };
                monitor = value;
                index += 1;
                continue;
            }
            return { command: "error", error: SCREEN_USAGE };
        }
        const choices = [windowOnly, desktop, monitor !== null].filter(Boolean).length;
        if (choices > 1) return { command: "error", error: SCREEN_USAGE };
        return {
            command: "screen",
            action,
            window: windowOnly,
            desktop,
            ...(monitor !== null ? { monitor } : {}),
        };
    }

    if (action === "windows" || action === "tabs") {
        if (tail.length !== 0) return { command: "error", error: SCREEN_USAGE };
        return { command: "screen", action };
    }

    if (action === "click") {
        const numbers = [];
        let right = false;
        let double = false;
        for (const token of tail) {
            if (token === "--right") {
                right = true;
                continue;
            }
            if (token === "--double") {
                double = true;
                continue;
            }
            const value = screenNumber(token);
            if (value === null) return { command: "error", error: SCREEN_USAGE };
            numbers.push(value);
        }
        if (numbers.length !== 2) return { command: "error", error: SCREEN_USAGE };
        return {
            command: "screen",
            action,
            x: numbers[0],
            y: numbers[1],
            right,
            double,
        };
    }

    if (action === "move") {
        const numbers = tail.map(screenNumber);
        if (numbers.length !== 2 || numbers.some((value) => value === null)) {
            return { command: "error", error: SCREEN_USAGE };
        }
        return { command: "screen", action, x: numbers[0], y: numbers[1] };
    }

    if (action === "scroll") {
        // Scroll accepts signed deltas within the server's cap.
        if (tail.length !== 2 || tail.some((raw) => !/^-?\d+$/.test(raw))) {
            return { command: "error", error: SCREEN_USAGE };
        }
        const dx = Number(tail[0]);
        const dy = Number(tail[1]);
        if (!Number.isSafeInteger(dx) || !Number.isSafeInteger(dy) ||
            Math.abs(dx) > 50 || Math.abs(dy) > 50 || (dx === 0 && dy === 0)) {
            return { command: "error", error: SCREEN_USAGE };
        }
        return { command: "screen", action, dx, dy };
    }

    if (action === "drag") {
        const numbers = tail.map(screenNumber);
        if (numbers.length !== 4 || numbers.some((value) => value === null)) {
            return { command: "error", error: SCREEN_USAGE };
        }
        return {
            command: "screen",
            action,
            x1: numbers[0],
            y1: numbers[1],
            x2: numbers[2],
            y2: numbers[3],
        };
    }

    if (action === "type") {
        const text = tail.join(" ");
        if (text.trim().length === 0) return { command: "error", error: SCREEN_USAGE };
        if (text.length > MAX_TYPE_CHARS) {
            return { command: "error", error: "El texto es demasiado largo." };
        }
        if (/[\r\n]/.test(text)) {
            return { command: "error", error: "type escribe una sola línea; usa key enter para enviar." };
        }
        return { command: "screen", action, text };
    }

    if (action === "key") {
        const combo = tail.join(" ").trim();
        if (combo.length === 0) return { command: "error", error: SCREEN_USAGE };
        return { command: "screen", action, combo };
    }

    if (action === "open-app") {
        const name = tail.join(" ").trim();
        if (name.length === 0) return { command: "error", error: SCREEN_USAGE };
        if (name.length > MAX_APP_NAME_CHARS) {
            return { command: "error", error: "El nombre de la app es demasiado largo." };
        }
        return { command: "screen", action, name };
    }

    if (action === "batch") {
        const raw = tail.join(" ");
        if (raw.length === 0 || raw.length > 10_000) {
            return { command: "error", error: SCREEN_USAGE };
        }
        let steps;
        try {
            steps = JSON.parse(raw);
        } catch {
            return { command: "error", error: "batch necesita un JSON válido." };
        }
        if (!Array.isArray(steps) || steps.length === 0 || steps.length > MAX_BATCH_STEPS) {
            return {
                command: "error",
                error: `batch necesita entre 1 y ${MAX_BATCH_STEPS} pasos.`,
            };
        }
        if (steps.some((step) => !step || typeof step !== "object" || Array.isArray(step))) {
            return { command: "error", error: "Cada paso de batch debe ser un objeto." };
        }
        return { command: "screen", action, steps };
    }

    return { command: "error", error: SCREEN_USAGE };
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

async function runAddProject(parsed) {
    const res = await postAction("/api/v1/desk/actions/add-project", { path: parsed.target });
    if (!res) return;
    if (res.status !== 200) {
        const code = res.json?.code;
        if (code === "MISSING_PATH") {
            fail("Escribe o elige una carpeta.");
            return;
        }
        if (code === "NOT_DIRECTORY") {
            fail("La ruta no es una carpeta.");
            return;
        }
        if (code === "NOT_FOUND") {
            fail("La ruta no existe en tu PC.");
            return;
        }
        fail("No pude registrar el proyecto.");
        return;
    }
    const name = res.json?.project?.name || parsed.target;
    const id = res.json?.project?.id || "";
    const label = id ? `${name} (${id})` : name;
    writeOut(res.json?.created === false
        ? `El proyecto ${label} ya estaba registrado; actualicé sus datos.\n`
        : `Proyecto agregado: ${label}.\n`);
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
    const res = await postAction("/api/v1/desk/actions/run", { command: parsed.shellCommand }, RUN_TIMEOUT_MS);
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


const SCREENSHOT_TIMEOUT_MS = 30_000;
// Two cards can stack in one call: the per-turn grant and a risky-action
// confirmation, each with a 120 s deadline. The Bash tool cap is 300 s.
const COMPUTER_TIMEOUT_MS = 270_000;

// Fixed fallbacks: the server normally sends its own Spanish message, and the
// CLI prints "CODE: message" so the agent can correct the argument instead of
// retrying a generic failure.
const SCREEN_ERROR_DEFAULTS = Object.freeze({
    INVALID_KEY: "La combinación de teclas no es válida.",
    INVALID_TEXT: "El texto no es válido.",
    INVALID_POINT: "Las coordenadas no son válidas.",
    INVALID_APP: "El nombre de la app no es válido.",
    INVALID_BATCH: "El lote de pasos no es válido.",
    INPUT_FAILED: "No pude simular la entrada en la PC.",
    APP_FAILED: "No pude abrir esa app.",
    APP_NOT_FOUND: "No encontré esa app en el menú Inicio ni en las apps instaladas.",
    INVALID_MONITOR: "Ese monitor no existe.",
    INVALID_CAPTURE: "Elige una sola forma de captura.",
});

/**
 * Typed screen error as the agent reads it: "CODE: fixed message". Returns
 * null for codes this CLI does not map, so the caller keeps its own message.
 *
 * @param {string} code
 * @param {string} [message] server-provided fixed message
 * @returns {string | null}
 */
export function screenErrorText(code, message) {
    if (typeof code !== "string" || !Object.prototype.hasOwnProperty.call(SCREEN_ERROR_DEFAULTS, code)) {
        return null;
    }
    const detail = typeof message === "string" ? message.replace(/\s+/g, " ").trim() : "";
    return `${code}: ${detail.length > 0 ? detail : SCREEN_ERROR_DEFAULTS[code]}`;
}

function screenFailure(res) {
    const code = res.json?.code;
    const decision = res.json?.decision;
    const typed = screenErrorText(code, res.json?.error);
    if (typed) {
        fail(typed);
        return;
    }
    switch (code) {
        case "COMPUTER_DENIED":
            if (decision === "timeout") {
                fail("El permiso para usar la PC venció sin respuesta; no se hizo nada.");
                return;
            }
            if (decision === "cancelled") {
                fail("El pedido terminó antes del permiso; no se hizo nada.");
                return;
            }
            fail("El dueño no autorizó usar la PC en este pedido; no se hizo nada.");
            return;
        case "RISK_DENIED":
            if (decision === "timeout") {
                fail("La acción riesgosa venció sin respuesta; no se hizo nada.");
                return;
            }
            fail("La acción riesgosa no fue aprobada; no se hizo nada.");
            return;
        case "BLOCKED_TARGET":
            fail("No puedo actuar sobre esa ventana (gestor de contraseñas, seguridad de Windows o banca). No hice nada.");
            return;
        case "STOPPED":
            fail("El control de la PC está detenido para este pedido.");
            return;
        case "RATE_LIMIT":
            fail("Demasiadas acciones seguidas; espera un momento.");
            return;
        case "SCREEN_UNAVAILABLE":
            fail("No pude ver la pantalla de la PC.");
            return;
        case "NO_SHOT":
            fail("Primero toma una captura con `idupi-desk screen screenshot`.");
            return;
        default:
            fail("No pude completar la acción en la PC.");
    }
}

async function postComputer(action, body, timeoutMs) {
    let res;
    try {
        res = await apiRequest(
            "POST",
            `/api/v1/desk/computer/${action}`,
            body,
            timeoutMs,
            deskTurnHeader(process.env),
        );
    } catch {
        fail(serverUnreachable());
        return null;
    }
    if (res.status === 401) {
        fail("El token de la PC no es válido.");
        return null;
    }
    if (res.status === 409 && res.json?.code === "NO_ACTIVE_TURN") {
        fail("Esta acción necesita un pedido activo del escritorio.");
        return null;
    }
    return res;
}

function formatScale(value) {
    const number = Number(value);
    return Number.isFinite(number) ? String(Math.round(number * 100) / 100) : "1";
}

async function runScreen(parsed) {
    if (parsed.action === "screenshot") {
        const body = {
            window: parsed.window === true,
            desktop: parsed.desktop === true,
            ...(parsed.monitor !== undefined ? { monitor: parsed.monitor } : {}),
        };
        const res = await postComputer("screenshot", body, SCREENSHOT_TIMEOUT_MS);
        if (!res) return;
        if (res.status !== 200) {
            screenFailure(res);
            return;
        }
        const result = res.json ?? {};
        const width = Number(result.width) || 0;
        const height = Number(result.height) || 0;
        const screen = result.screen && Number(result.screen.width) > 0 ? result.screen : null;
        const screenText = screen ? `; pantalla ${screen.width}×${screen.height}` : "";
        const where = result.mode === "window"
            ? "; ventana activa"
            : result.mode === "monitor" && Number.isInteger(result.monitor)
                ? `; monitor ${result.monitor}`
                : result.mode === "desktop"
                    ? "; escritorio completo"
                    : "";
        writeOut(
            `Captura guardada: ${result.path} (${width}×${height} px${where}${screenText}; escala ${formatScale(result.scale)}).\n`,
        );
        return;
    }

    const body = parsed.action === "batch"
        ? { steps: parsed.steps }
        : { ...parsed };
    delete body.command;
    delete body.action;
    const res = await postComputer(parsed.action, body, COMPUTER_TIMEOUT_MS);
    if (!res) return;
    if (res.status !== 200) {
        screenFailure(res);
        return;
    }
    const result = res.json ?? {};
    if (parsed.action === "windows") {
        const rows = Array.isArray(result.windows) ? result.windows : [];
        if (rows.length === 0) {
            writeOut("Sin ventanas visibles.\n");
            return;
        }
        const lines = rows.map((row) => {
            const where = Number(row.width) > 0
                ? ` (${Number(row.x) || 0},${Number(row.y) || 0} ${Number(row.width) || 0}x${Number(row.height) || 0})`
                : "";
            const active = row.foreground === true ? " [activa]" : "";
            const proc = typeof row.process === "string" && row.process.length > 0 ? ` [${row.process}]` : "";
            return `- ${row.title}${proc}${where}${active}`;
        });
        const omitted = Number(result.blockedOmitted) || 0;
        writeOut(`${lines.join("\n")}\n`);
        if (omitted > 0) writeOut(`(${omitted} ventana(s) omitidas por protección.)\n`);
        return;
    }
    if (parsed.action === "tabs") {
        const rows = Array.isArray(result.windows) ? result.windows : [];
        if (rows.length === 0) {
            writeOut("Sin pestañas de navegador detectadas.\n");
            return;
        }
        const blocks = rows.map((row) => {
            const tabs = (Array.isArray(row.tabs) ? row.tabs : []).map((name) => `  - ${name}`);
            return [`Ventana: ${row.window}`, ...tabs].join("\n");
        });
        writeOut(`${blocks.join("\n\n")}\n`);
        return;
    }
    // Arguments are never echoed: typed text stays out of the transcript the
    // panel shows. (Window/tab titles above are the listing the owner asked
    // this command for.)
    if (parsed.action === "batch") {
        writeOut(`Listo: ${Number(result.performed) || 0} pasos.\n`);
        return;
    }
    if (parsed.action === "open-app") {
        const name = typeof result.app === "string" && result.app.length > 0 ? result.app : "la app";
        writeOut(`Listo: abrí ${name}.\n`);
        return;
    }
    writeOut("Listo.\n");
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
    if (parsed.command === "add-project") return runAddProject(parsed);
    if (parsed.command === "open") return runOpen(parsed);
    if (parsed.command === "copy") return runCopy(parsed);
    if (parsed.command === "run") return runCommand(parsed);
    if (parsed.command === "present") return runPresent(parsed);
    if (parsed.command === "screen") return runScreen(parsed);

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
