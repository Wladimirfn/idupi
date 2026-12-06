#!/usr/bin/env node
// idupi-phone: query and control the phone from the PC (phone-agent, T1).
//
// This file is the thin I/O shell, same shape as bin/idupi-push.mjs: argument
// parsing and formatting are exported pure helpers so node:test can cover them
// without a server, and the HTTP work only runs when the file is invoked
// directly. Token and port resolution are reused from lib/term-cli.mjs so all
// PC CLIs behave identically.

import { readFileSync, writeSync } from "node:fs";
import http from "node:http";
import { dirname, resolve as resolvePath } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

import { HOST, resolvePort, resolveToken } from "../lib/term-cli.mjs";
import { validateHostPort } from "../lib/adb-connection.mjs";
import {
    DEVICE_ACTION_SLUG_PATTERN,
    DEVICE_ACTIONS,
    DEVICE_ADB_CODE_PATTERN,
    DEVICE_BRIGHTNESS_MAX,
    DEVICE_BRIGHTNESS_MIN,
    DEVICE_CARE_OPS,
    DEVICE_DO_ACTIONS,
    DEVICE_DO_OPTIONAL_VALUE_ACTIONS,
    DEVICE_DO_VALUE_ACTIONS,
    DEVICE_HOST_PATTERN,
    DEVICE_KEY_PATTERN,
    DEVICE_KEYS,
    DEVICE_PIN_PATTERN,
    DEVICE_PORT_MAX,
    DEVICE_PORT_MIN,
    DEVICE_SENSOR_PATTERN,
    DEVICE_TARGET_TEMPERATURE_MAX,
    DEVICE_TARGET_TEMPERATURE_MIN,
    DEVICE_URL_PATTERN,
    GUARDIAN_ACTIONS,
    GUARDIAN_LEVELS,
    MAX_DEVICE_CMD_CHARS,
    MAX_DEVICE_ID_CHARS,
    MAX_DEVICE_LABEL_CHARS,
    MAX_DEVICE_VALUE_CHARS,
    SETTINGS_SCREENS,
    SHELL_BACKGROUND_MODES,
    SHELL_INFO_TOPICS,
    SHELL_MAX_FREE_RAM_PACKAGES,
    SHELL_STANDBY_BUCKETS,
    SYSTEM_ACTIONS,
    SYSTEM_ALARM_PATTERN,
    SYSTEM_DARK_MODE_VALUES,
    SYSTEM_DND_VALUES,
    SYSTEM_MEDIA_VALUES,
    SYSTEM_RINGER_VALUES,
    SYSTEM_TOGGLE_VALUES,
    SYSTEM_TORCH_VALUES,
    SYSTEM_URL_PATTERN,
    SYSTEM_VOLUME_KEYWORDS,
    SYSTEM_VOLUME_STREAMS,
    MAX_SYSTEM_LABEL_CHARS,
    MAX_SYSTEM_URL_CHARS,
    MIN_SYSTEM_TIMER_SECONDS,
    MAX_SYSTEM_TIMER_SECONDS,
    MESSAGE_APPS,
    MEDIA_FILTERS,
    MAX_MEDIA_LIST_LIMIT,
    MAX_MEDIA_PULL_IDS,
    MAX_MEDIA_SINCE_MINUTES,
    isProtectedShellPackage,
    isValidPackageName,
} from "../lib/phone-store.mjs";
import { TURN_GRANT_ENV, TURN_GRANT_HEADER } from "../lib/phone-turn-grants.mjs";
import { MAX_TURN_TEXT_CHARS } from "../lib/phone-agent-turns.mjs";
import { DESK_TURN_ID_ENV } from "../lib/desk-agent.mjs";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
// Same layout as bin/idupi-term.mjs and bin/idupi-push.mjs: the token file
// lives at the repository root, two levels above idupi-server/bin/.
const TOKEN_PATH = resolvePath(SCRIPT_DIR, "..", "..", ".idupi-token");

const USAGE = `idupi-phone — estado y control del teléfono desde la PC

Uso:
  idupi-phone status [--json]           Estado del teléfono (batería, señal, red, memoria, apps)
  idupi-phone screen [--json]           Texto de lo que se ve en la pantalla
  idupi-phone tap <texto>               Toca el nodo con ese texto
  idupi-phone tap --id <id>             Toca el nodo con ese resource id
  idupi-phone tap --xy <x> <y>          Toca esas coordenadas
  idupi-phone long-press <texto>        Mantiene presionado (mismas formas que tap)
  idupi-phone type <texto> [--submit]   Escribe texto (--submit también envía)
  idupi-phone scroll <up|down|left|right>
  idupi-phone back | home | recents | notifications
  idupi-phone quick-settings            Abre los ajustes rápidos
  idupi-phone open <app>                Abre una app (paquete o nombre visible)
  idupi-phone settings <device-care|storage|battery|apps>
                                        Abre esa pantalla de Ajustes por intent
  idupi-phone settings app <paquete>    Abre los Ajustes de esa app (almacenamiento)
  idupi-phone system state              Estado actual (linterna, volumen, brillo, Wi-Fi, BT, DND, etc.)
  idupi-phone system torch <on|off|toggle>
  idupi-phone system volume <media|ring|alarm|notification|call> <0-100|up|down|mute|unmute>
  idupi-phone system ringer <normal|vibrate|silent>
  idupi-phone system media <play|pause|play_pause|next|previous|stop>
  idupi-phone system open-url <https://...|geo:...|mailto:...>
  idupi-phone system alarm <HH:MM> [--label <texto>]
  idupi-phone system timer <segundos> [--label <texto>]
  idupi-phone system wifi|bluetooth|power-saver|rotation <on|off>
  idupi-phone system brightness <0-100|auto>
  idupi-phone system dnd <on|off|priority|alarms>
  idupi-phone system dark-mode <on|off|auto>
  idupi-phone reply <conversationKey> <texto>
                                        Responde por la acción rápida de esa conversación
  idupi-phone open-alert <conversationKey|alertId>
                                        Abre el mensaje original o su app
  idupi-phone message <app> <to> <texto...>
                                        Envía un mensaje a un contacto (la app:
                                        whatsapp|telegram|messenger|instagram|sms)
  idupi-phone contacts <query>          Busca contactos y chats por nombre
  idupi-phone media list [--app whatsapp|camera|all] [--since <30m|2h|minutos>] [--limit N]
                                        Lista las imágenes recientes del teléfono
  idupi-phone media pull <ids...>       Sube esas imágenes a la PC y devuelve sus rutas
  idupi-phone desk ask "<texto>"        Reenvía el pedido al escritorio IDUPI de la PC
                                        y espera la respuesta (si tarda, queda en el panel)
  idupi-phone shell info <storage|memory|battery|packages|processes>
                                        Lee el estado del dispositivo con la shell del teléfono
  idupi-phone shell scan                Analiza apps, caché, uso y candidatas a limpiar
  idupi-phone shell trim-caches         Borra la caché de todas las apps (dice el espacio liberado)
  idupi-phone shell free-ram [paquete...]
                                        Libera la RAM y detiene los paquetes que indiques
  idupi-phone shell standby <paquete> <active|working_set|frequent|rare|restricted>
                                        Ajusta el nivel de standby de una app
  idupi-phone shell force-stop <paquete>
                                        Detiene una app
  idupi-phone shell background <paquete> <allow|ignore>
                                        Permite o limita la ejecución en segundo plano
  idupi-phone shell disable <paquete>   Deshabilita una app (pide tu aprobación)
  idupi-phone shell enable <paquete>    Vuelve a habilitar una app
  idupi-phone shell uninstall <paquete> Desinstala una app (pide tu aprobación)
  idupi-phone shell batch '<json>' | @archivo.json
                                        Ejecuta varios pasos con UNA sola aprobación
  idupi-phone guardian list             Apps vigiladas por el guardián
  idupi-phone guardian add <paquete> <none|background|strict|stop>
                                        Agrega o cambia el nivel de una app vigilada
  idupi-phone guardian remove <paquete>
                                        Quita una app de la lista de vigiladas
  idupi-phone guardian run              Aplica ahora los niveles de la lista
  idupi-phone devices list              Dispositivos de tu Wi-Fi y Xiaomi (TVs, parlantes, players, luces)
  idupi-phone devices scan              Busca dispositivos nuevos en la Wi-Fi
  idupi-phone devices get <id> [sensor]
                                        Lee los sensores de un equipo Xiaomi (uno o todos)
  idupi-phone devices pair <id>         Vincula un dispositivo (acepta el aviso en la TV)
  idupi-phone devices pin <id> <pin>    Envía el PIN que muestra la TV (Android TV / Google TV)
  idupi-phone devices do <id> <acción> [valor]
                                        Controla un dispositivo: power_off, power_on,
                                        volume_get, volume_up [pasos 1-50], volume_down [pasos 1-50],
                                        volume_set <0-100>, mute <on|off>,
                                        key <home|back|up|down|left|right|ok|play|pause|menu>,
                                        launch <app>, open_url <url>, input <nombre>, info;
                                        en equipos Xiaomi: power <on|off>, mode <n>,
                                        fan_level <n>, brightness <1-100>,
                                        target_temperature <16-32>, action <orden>
  idupi-phone devices set <id> [--room <sala>] [--nickname <nombre>]
                                        Etiqueta un dispositivo con su sala y/o nombre
  idupi-phone devices care <id> <options|info|updates|optimize>
                                        Lee o ejecuta el cuidado de una TV
  idupi-phone devices explain <id> <key>
                                        Explica una opción de cuidado (riesgo, reversión)
  idupi-phone devices apply <id> <key>
                                        Aplica una opción de cuidado (pide tu aprobación)
  idupi-phone devices revert <id> <key>
                                        Deshace una opción aplicada (pide tu aprobación)
  idupi-phone devices adb-pair <id> <puerto> <código> [--host <ip>]
                                        Empareja ADB inalámbrico con una Android TV
  idupi-phone devices adb-connect <id> [puerto]
                                        Conecta ADB inalámbrico con la TV
  idupi-phone devices adb-shell <id> <comando...>
                                        Ejecuta un comando adb en la TV (pide tu aprobación)
  idupi-phone wait <ms>                 Espera en el teléfono (0..10000)
  idupi-phone calendar [agenda] [--days N] [--json]
                                        Agenda de los calendarios del teléfono (7 días por defecto)
  idupi-phone calendar free [--days N] [--min M]
                                        Espacios libres (mínimo 30 min por defecto)
  idupi-phone calendar propose --title T --start ISO [--end ISO] [--all-day]
                               [--location L] [--notes N]
                                        Propone un evento; se escribe solo si lo apruebas en el teléfono
  idupi-phone calendar proposals        Propuestas pendientes de aprobación
  idupi-phone health [summary] [--days N] [--json]
                                        Salud de los últimos N días (7 por defecto)
  idupi-phone health sources            Fuentes de salud y apps instaladas
  idupi-phone health refresh [--wait]   Lee Huawei Health en el teléfono (pantalla oculta)
  idupi-phone health digest [--refresh] [--json]
                                        Resumen diario del agente (salud, bienestar y agenda)
  idupi-phone health adb [status|pair <host:puerto> <código>|connect <host:puerto>]
                                        Estado y emparejamiento de ADB inalámbrico
  idupi-phone log                       Últimos comandos
  idupi-phone approvals [--json]        Aprobaciones pendientes en el teléfono
  idupi-phone xiaomi link               Vincula tu cuenta Xiaomi con ayuda de la PC
                                        (abre el enlace en el teléfono; nunca imprime
                                        tokens ni claves)
  idupi-phone xiaomi status [--json]    Estado del enlace Xiaomi en curso
  idupi-phone help                      Muestra esta ayuda

El control debe estar activo en la app: permiso de accesibilidad e interruptor
maestro. Los comandos expiran a los 60 s si el teléfono no los toma a tiempo.
Los comandos riesgosos esperan tu aprobación en el teléfono (10 min); si no
respondes, no se ejecutan.
`;

const SERVER_UNREACHABLE =
    `No se pudo conectar con IDUPI en ${HOST}:`;
const SERVER_UNREACHABLE_HINT =
    ". ¿Está corriendo? (idupi-server/scripts/start-server.ps1)";
const TOKEN_REJECTED = "Token rechazado: revisa .idupi-token.";
const NO_RESPONSE =
    "El teléfono no respondió: ¿está activo el control desde la PC?";
const EXPIRED = "El comando expiró sin ejecutarse: el teléfono no lo tomó a tiempo.";
const DEADLINE_MS = 65_000;
// Uploading pulled images takes longer than a tap: the CLI waits up to four
// minutes for a media pull (the phone keeps uploading, the command is already
// delivered so its queue TTL does not apply).
const MEDIA_PULL_BUDGET_MS = 4 * 60 * 1000;
const WAIT_BUDGET_SECONDS = 30;
const HTTP_TIMEOUT_MS = 40_000;

const GLOBAL_SHORTCUTS = {
    back: "back",
    home: "home",
    recents: "recents",
    notifications: "notifications",
    "quick-settings": "quick_settings",
    quick_settings: "quick_settings",
};

let port = 8788;
let token = "";

// --- pure parsing ----------------------------------------------------------

function targetUsage(label) {
    return `Uso: idupi-phone ${label} <texto> | --id <id> | --xy <x> <y>`;
}

/**
 * @param {"tap" | "long_press"} type
 * @param {string[]} rest
 */
function parseTargetCommand(type, rest) {
    const label = type === "tap" ? "tap" : "long-press";
    const usage = targetUsage(label);
    let id = null;
    let xy = null;
    const words = [];

    for (let index = 0; index < rest.length; index += 1) {
        const token = rest[index];
        if (token === "--id") {
            const value = rest[index + 1];
            if (typeof value !== "string" || value.trim().length === 0) {
                return { command: "help", error: usage };
            }
            id = value.trim();
            index += 1;
            continue;
        }
        if (token === "--xy") {
            const x = Number(rest[index + 1]);
            const y = Number(rest[index + 2]);
            if (
                !Number.isInteger(x) || x < 0 ||
                !Number.isInteger(y) || y < 0
            ) {
                return { command: "help", error: usage };
            }
            xy = { x, y };
            index += 2;
            continue;
        }
        if (token.startsWith("--")) return { command: "help", error: usage };
        words.push(token);
    }

    const forms = [id !== null, xy !== null, words.length > 0].filter(Boolean).length;
    if (forms !== 1) return { command: "help", error: usage };
    if (id !== null) return { command: type, target: { id } };
    if (xy) return { command: type, target: xy };
    return { command: type, target: { text: words.join(" ") } };
}

const DESK_USAGE = 'Uso: idupi-phone desk ask "<texto>"';
const DESK_ASK_TIMEOUT_MESSAGE = "Enviado. Sigue en el panel del escritorio.";
const DESK_ASK_BUDGET_MS = 90_000;
const DESK_ASK_POLL_WAIT_SECONDS = 20;

/** Parses the single forwarding verb the phone bubble may use. */
function parseDeskArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const [action, ...words] = args;
    if (action !== "ask") return { command: "help", error: DESK_USAGE };
    const text = words.join(" ").trim();
    if (text.length === 0) return { command: "help", error: DESK_USAGE };
    if (text.length > MAX_TURN_TEXT_CHARS) {
        return { command: "help", error: `El pedido supera ${MAX_TURN_TEXT_CHARS} caracteres.` };
    }
    return { command: "desk", action: "ask", text };
}

/**
 * Parses the command line. `argv` excludes `node` and the script path.
 *
 * @param {string[]} [argv]
 * @returns {object} a command descriptor, or { command: "help", error }
 */
export function parseArgs(argv = []) {
    const args = Array.isArray(argv) ? [...argv] : [];
    if (args.length === 0) {
        return { command: "help", error: "Falta el comando. Prueba: idupi-phone status" };
    }

    const [head, ...rest] = args;
    if (head === "help" || head === "--help" || head === "-h") {
        return { command: "help" };
    }

    if (head === "status" || head === "screen") {
        if (rest.length === 0) return { command: head, json: false };
        if (rest.length === 1 && rest[0] === "--json") return { command: head, json: true };
        return { command: "help", error: `Uso: idupi-phone ${head} [--json]` };
    }

    if (head === "tap") return parseTargetCommand("tap", rest);
    if (head === "long-press") return parseTargetCommand("long_press", rest);

    if (head === "type") {
        let submit = false;
        const words = [];
        for (const token of rest) {
            if (token === "--submit") {
                submit = true;
                continue;
            }
            if (token.startsWith("--")) {
                return { command: "help", error: "Uso: idupi-phone type <texto> [--submit]" };
            }
            words.push(token);
        }
        const text = words.join(" ");
        if (text.trim().length === 0) {
            return { command: "help", error: "Uso: idupi-phone type <texto> [--submit]" };
        }
        return { command: "type", text, submit };
    }

    if (head === "scroll") {
        if (rest.length !== 1 || !["up", "down", "left", "right"].includes(rest[0])) {
            return { command: "help", error: "Uso: idupi-phone scroll <up|down|left|right>" };
        }
        return { command: "scroll", direction: rest[0] };
    }

    if (head === "open") {
        const app = rest.join(" ").trim();
        if (app.length === 0) {
            return { command: "help", error: "Uso: idupi-phone open <app>" };
        }
        return { command: "open", app };
    }

    if (head === "settings") {
        // phone-dashboard T7: fixed allowlist; `app` is the only screen that
        // takes a package, and the package must be a package id.
        if (rest.length === 1 && SETTINGS_SCREENS.includes(rest[0])) {
            return { command: "settings", screen: rest[0] };
        }
        if (rest.length === 2 && rest[0] === "app" && isValidPackageName(rest[1])) {
            return { command: "settings", screen: "app", package: rest[1] };
        }
        return { command: "help", error: SETTINGS_USAGE };
    }

    if (head === "shell") return parseShellArgs(rest);
    if (head === "system") return parseSystemArgs(rest);
    if (head === "guardian") return parseGuardianArgs(rest);
    if (head === "devices") return parseDevicesArgs(rest);
    if (head === "reply") return parseReplyArgs(rest);
    if (head === "open-alert") return parseOpenAlertArgs(rest);
    if (head === "message") return parseMessageArgs(rest);
    if (head === "contacts") return parseContactsArgs(rest);
    if (head === "media") return parseMediaArgs(rest);
    if (head === "desk") return parseDeskArgs(rest);

    if (head === "wait") {
        if (rest.length !== 1 || !/^\d+$/.test(rest[0])) {
            return { command: "help", error: "Uso: idupi-phone wait <ms> (0..10000)" };
        }
        const ms = Number(rest[0]);
        if (!Number.isInteger(ms) || ms < 0 || ms > 10_000) {
            return { command: "help", error: "Uso: idupi-phone wait <ms> (0..10000)" };
        }
        return { command: "wait", ms };
    }

    if (head === "log") {
        if (rest.length > 0) return { command: "help", error: "Uso: idupi-phone log" };
        return { command: "log" };
    }

    if (head === "approvals") {
        if (rest.length === 0) return { command: "approvals", json: false };
        if (rest.length === 1 && rest[0] === "--json") {
            return { command: "approvals", json: true };
        }
        return { command: "help", error: "Uso: idupi-phone approvals [--json]" };
    }

    if (head === "calendar") return parseCalendarArgs(rest);
    if (head === "health") return parseHealthArgs(rest);
    if (head === "xiaomi") return parseXiaomiArgs(rest);

    if (Object.prototype.hasOwnProperty.call(GLOBAL_SHORTCUTS, head)) {
        if (rest.length > 0) {
            return { command: "help", error: `Uso: idupi-phone ${head}` };
        }
        return { command: "global", action: GLOBAL_SHORTCUTS[head] };
    }

    if (head.startsWith("-")) {
        return { command: "help", error: `Opción desconocida: ${head}` };
    }
    return { command: "help", error: `Comando desconocido: ${head}` };
}

const SETTINGS_USAGE =
    "Uso: idupi-phone settings <device-care|storage|battery|apps> | " +
    "idupi-phone settings app <paquete>";

const SHELL_USAGE =
    "Uso: idupi-phone shell info <storage|memory|battery|packages|processes> | " +
    "idupi-phone shell scan | " +
    "idupi-phone shell trim-caches | " +
    "idupi-phone shell free-ram [paquete...] | " +
    "idupi-phone shell standby <paquete> <" + SHELL_STANDBY_BUCKETS.join("|") + "> | " +
    "idupi-phone shell force-stop <paquete> | " +
    "idupi-phone shell background <paquete> <allow|ignore> | " +
    "idupi-phone shell disable <paquete> | idupi-phone shell enable <paquete> | " +
    "idupi-phone shell uninstall <paquete> | " +
    "idupi-phone shell batch '<json>' | @archivo.json";

const SHELL_BATCH_USAGE =
    "Uso: idupi-phone shell batch '<json array>' | idupi-phone shell batch @archivo.json";

const GUARDIAN_USAGE =
    "Uso: idupi-phone guardian list | " +
    "idupi-phone guardian add <paquete> <" + GUARDIAN_LEVELS.join("|") + "> | " +
    "idupi-phone guardian remove <paquete> | " +
    "idupi-phone guardian run";

const DEVICES_USAGE =
    "Uso: idupi-phone devices list | idupi-phone devices scan | " +
    "idupi-phone devices get <id> [sensor] | " +
    "idupi-phone devices pair <id> | " +
    "idupi-phone devices pin <id> <pin> | " +
    "idupi-phone devices do <id> <" + DEVICE_DO_ACTIONS.join("|") + "> [valor] | " +
    "idupi-phone devices set <id> [--room <sala>] [--nickname <nombre>] | " +
    "idupi-phone devices care <id> <" + DEVICE_CARE_OPS.join("|") + "> | " +
    "idupi-phone devices explain|apply|revert <id> <key> | " +
    "idupi-phone devices adb-pair <id> <puerto> <código> [--host <ip>] | " +
    "idupi-phone devices adb-connect <id> [puerto] | " +
    "idupi-phone devices adb-shell <id> <comando...>";

/**
 * Parses the typed shell surface (phone-shell T4). Only the contract's actions
 * are accepted; a package is validated here so an obvious typo fails before the
 * request leaves the PC, while the server and the helper re-validate anyway.
 */
function parseShellArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const [action, ...tail] = args;
    const fail = () => ({ command: "help", error: SHELL_USAGE });
    const shellPackage = (value, { allowProtected = false } = {}) => {
        if (!isValidPackageName(value)) return null;
        if (!allowProtected && isProtectedShellPackage(action, value)) return null;
        return value;
    };

    if (action === "info") {
        if (tail.length !== 1 || !SHELL_INFO_TOPICS.includes(tail[0])) return fail();
        return { command: "shell", action: "info", topic: tail[0] };
    }
    if (action === "scan") {
        if (tail.length !== 0) return fail();
        return { command: "shell", action: "scan" };
    }
    if (action === "trim-caches") {
        if (tail.length !== 0) return fail();
        return { command: "shell", action: "trim-caches" };
    }
    if (action === "free-ram") {
        // 0..20 packages, each a valid id; the protected list never enters a
        // kill list (the server validates the same list again).
        if (tail.length > SHELL_MAX_FREE_RAM_PACKAGES) return fail();
        const packages = [];
        for (const token of tail) {
            if (!isValidPackageName(token)) return fail();
            if (isProtectedShellPackage("force-stop", token)) return fail();
            packages.push(token);
        }
        return packages.length > 0
            ? { command: "shell", action: "free-ram", packages }
            : { command: "shell", action: "free-ram" };
    }
    if (action === "standby") {
        if (tail.length !== 2 || !SHELL_STANDBY_BUCKETS.includes(tail[1])) return fail();
        const packageName = shellPackage(tail[0]);
        if (packageName === null) return fail();
        return { command: "shell", action: "standby", package: packageName, bucket: tail[1] };
    }
    if (
        action === "force-stop" || action === "disable" ||
        action === "enable" || action === "uninstall"
    ) {
        if (tail.length !== 1) return fail();
        const packageName = shellPackage(tail[0], { allowProtected: action === "enable" });
        if (packageName === null) return fail();
        return { command: "shell", action, package: packageName };
    }
    if (action === "background") {
        if (tail.length !== 2 || !SHELL_BACKGROUND_MODES.includes(tail[1])) return fail();
        const packageName = shellPackage(tail[0]);
        if (packageName === null) return fail();
        return { command: "shell", action, package: packageName, mode: tail[1] };
    }
    if (action === "batch") {
        // One plan: a JSON array argument, or `@path` to read it from a file.
        if (tail.length !== 1) {
            return { command: "help", error: SHELL_BATCH_USAGE };
        }
        const source = tail[0];
        let steps;
        try {
            const text = source.startsWith("@")
                ? readFileSync(resolvePath(process.cwd(), source.slice(1)), "utf8")
                : source;
            steps = JSON.parse(text);
        } catch {
            return { command: "help", error: SHELL_BATCH_USAGE };
        }
        if (!Array.isArray(steps)) {
            return { command: "help", error: SHELL_BATCH_USAGE };
        }
        return { command: "shell", action: "batch", steps };
    }
    return fail();
}

/**
 * `guardian list|add <pkg> <level>|remove <pkg>|run`: the guardian watch list is
 * a closed surface like `shell`. The phone re-validates it before storing.
 */
function parseGuardianArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const fail = () => ({ command: "help", error: GUARDIAN_USAGE });
    const [action, ...tail] = args;
    if (!GUARDIAN_ACTIONS.includes(action)) return fail();
    if (action === "list" || action === "run") {
        if (tail.length !== 0) return fail();
        return { command: "guardian", action };
    }
    if (action === "add") {
        if (tail.length !== 2) return fail();
        if (!isValidPackageName(tail[0]) || !GUARDIAN_LEVELS.includes(tail[1])) return fail();
        return { command: "guardian", action: "add", package: tail[0], level: tail[1] };
    }
    // remove
    if (tail.length !== 1 || !isValidPackageName(tail[0])) return fail();
    return { command: "guardian", action: "remove", package: tail[0] };
}

const SYSTEM_USAGE =
    "Uso: idupi-phone system <state|torch|volume|ringer|media|open-url|alarm|timer|wifi|bluetooth|brightness|dnd|power-saver|rotation|dark-mode> [args]";

function parseSystemArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const fail = (msg = SYSTEM_USAGE) => ({ command: "help", error: msg });
    const [action, ...tail] = args;
    if (!SYSTEM_ACTIONS.includes(action)) return fail();
    switch (action) {
        case "state":
            return tail.length === 0 ? { command: "system", action } : fail();
        case "torch":
            return tail.length === 1 && SYSTEM_TORCH_VALUES.includes(tail[0])
                ? { command: "system", action, value: tail[0] }
                : fail("Uso: idupi-phone system torch <on|off|toggle>");
        case "volume": {
            if (tail.length !== 2) {
                return fail("Uso: idupi-phone system volume <media|ring|alarm|notification|call> <0-100|up|down|mute|unmute>");
            }
            const [stream, val] = tail;
            const pct = /^\d{1,3}$/.test(val) && Number(val) >= 0 && Number(val) <= 100;
            if (!SYSTEM_VOLUME_STREAMS.includes(stream) || (!pct && !SYSTEM_VOLUME_KEYWORDS.includes(val))) {
                return fail("Uso: idupi-phone system volume <media|ring|alarm|notification|call> <0-100|up|down|mute|unmute>");
            }
            return { command: "system", action, stream, value: pct ? String(Number(val)) : val };
        }
        case "ringer":
            return tail.length === 1 && SYSTEM_RINGER_VALUES.includes(tail[0])
                ? { command: "system", action, value: tail[0] }
                : fail("Uso: idupi-phone system ringer <normal|vibrate|silent>");
        case "media":
            return tail.length === 1 && SYSTEM_MEDIA_VALUES.includes(tail[0])
                ? { command: "system", action, value: tail[0] }
                : fail("Uso: idupi-phone system media <play|pause|play_pause|next|previous|stop>");
        case "open-url": {
            const url = tail.length === 1 ? tail[0] : "";
            if (
                url.length === 0 ||
                url.length > MAX_SYSTEM_URL_CHARS ||
                /[\s\x00-\x1f\x7f]/.test(url) ||
                !SYSTEM_URL_PATTERN.test(url)
            ) {
                return fail("Uso: idupi-phone system open-url <https://...|http://...|geo:...|mailto:...>");
            }
            return { command: "system", action, value: url };
        }
        case "alarm":
        case "timer": {
            if (tail.length < 1) {
                return fail(action === "alarm"
                    ? "Uso: idupi-phone system alarm <HH:MM> [--label <texto>]"
                    : "Uso: idupi-phone system timer <segundos> [--label <texto>]");
            }
            const rawValue = tail[0];
            let label = null;
            if (tail.length > 1) {
                if (tail[1] !== "--label" || tail.length < 3) return fail();
                label = tail.slice(2).join(" ").trim();
                if (label.length === 0 || label.length > MAX_SYSTEM_LABEL_CHARS) return fail();
            }
            if (action === "alarm") {
                if (!SYSTEM_ALARM_PATTERN.test(rawValue)) {
                    return fail("Uso: idupi-phone system alarm <HH:MM> [--label <texto>]");
                }
            } else {
                const sec = /^\d{1,6}$/.test(rawValue) ? Number(rawValue) : NaN;
                if (!Number.isInteger(sec) || sec < MIN_SYSTEM_TIMER_SECONDS || sec > MAX_SYSTEM_TIMER_SECONDS) {
                    return fail("Uso: idupi-phone system timer <segundos 1..86400> [--label <texto>]");
                }
            }
            const parsed = { command: "system", action, value: action === "timer" ? String(Number(rawValue)) : rawValue };
            if (label) parsed.label = label;
            return parsed;
        }
        case "wifi":
        case "bluetooth":
        case "power-saver":
        case "rotation":
            return tail.length === 1 && SYSTEM_TOGGLE_VALUES.includes(tail[0])
                ? { command: "system", action, value: tail[0] }
                : fail(`Uso: idupi-phone system ${action} <on|off>`);
        case "dark-mode":
            return tail.length === 1 && SYSTEM_DARK_MODE_VALUES.includes(tail[0])
                ? { command: "system", action, value: tail[0] }
                : fail("Uso: idupi-phone system dark-mode <on|off|auto>");
        case "dnd":
            return tail.length === 1 && SYSTEM_DND_VALUES.includes(tail[0])
                ? { command: "system", action, value: tail[0] }
                : fail("Uso: idupi-phone system dnd <on|off|priority|alarms>");
        case "brightness": {
            const val = tail.length === 1 ? tail[0] : "";
            const pct = /^\d{1,3}$/.test(val) && Number(val) >= 0 && Number(val) <= 100;
            if (val !== "auto" && !pct) {
                return fail("Uso: idupi-phone system brightness <0-100|auto>");
            }
            return { command: "system", action, value: pct ? String(Number(val)) : "auto" };
        }
        default:
            return fail();
    }
}

/** One device id/name argument: non-empty and within the contract cap. */
function deviceId(value) {
    if (typeof value !== "string") return null;
    if (value.trim().length === 0 || value.length > MAX_DEVICE_ID_CHARS) return null;
    return value;
}

/** Pre-flight check of a `do` value; the server repeats the same rule. */
function isValidDeviceValue(action, value) {
    if (typeof value !== "string") return false;
    if (value.trim().length === 0 || value.length > MAX_DEVICE_VALUE_CHARS) return false;
    switch (action) {
        case "volume_set":
            return /^\d{1,3}$/.test(value) && Number(value) >= 0 && Number(value) <= 100;
        case "volume_up":
        case "volume_down":
            // Optional step count: 1..50 presses.
            return /^\d{1,2}$/.test(value) && Number(value) >= 1 && Number(value) <= 50;
        case "mute":
            return value === "on" || value === "off";
        case "key":
            return DEVICE_KEYS.includes(value);
        case "open_url":
            return DEVICE_URL_PATTERN.test(value);
        case "power":
            return value === "on" || value === "off";
        case "mode":
            // A mode number from the device's value-list.
            return /^\d{1,3}$/.test(value);
        case "fan_level":
            return /^\d{1,3}$/.test(value);
        case "brightness":
            return /^\d{1,3}$/.test(value) &&
                Number(value) >= DEVICE_BRIGHTNESS_MIN &&
                Number(value) <= DEVICE_BRIGHTNESS_MAX;
        case "target_temperature":
            return /^\d{1,2}$/.test(value) &&
                Number(value) >= DEVICE_TARGET_TEMPERATURE_MIN &&
                Number(value) <= DEVICE_TARGET_TEMPERATURE_MAX;
        case "action":
            return DEVICE_ACTION_SLUG_PATTERN.test(value);
        default:
            // launch / input: any bounded label.
            return true;
    }
}

/** Pre-flight TCP port check for the adb actions. */
function devicePort(value) {
    if (typeof value !== "string" || !/^\d{1,5}$/.test(value)) return null;
    const port = Number(value);
    if (!Number.isInteger(port) || port < DEVICE_PORT_MIN || port > DEVICE_PORT_MAX) return null;
    return port;
}

/** Pre-flight adb host check; the server repeats it. */
function deviceHost(value) {
    if (typeof value !== "string") return null;
    return DEVICE_HOST_PATTERN.test(value) ? value : null;
}

/** Pre-flight adb-shell command check; the server repeats it. */
function isValidDeviceCmd(value) {
    return typeof value === "string" && value.trim().length > 0 &&
        value.length <= MAX_DEVICE_CMD_CHARS && !value.includes("\0");
}

/**
 * `devices list|scan|pair <id>|pin <id> <pin>|do <id> <action> [value]|set ...|care ...`:
 * the closed LAN-device surface. `id` may be a name, so quote it when it has
 * spaces; the phone resolves it like a contact.
 */
function parseDevicesArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const fail = () => ({ command: "help", error: DEVICES_USAGE });
    const [action, ...tail] = args;
    if (!DEVICE_ACTIONS.includes(action)) return fail();

    if (action === "list" || action === "scan") {
        if (tail.length !== 0) return fail();
        return { command: "devices", action };
    }
    if (action === "pair") {
        if (tail.length !== 1) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        return { command: "devices", action: "pair", id };
    }
    if (action === "get") {
        // get <id> [sensor]: the optional sensor is one 2..40 char key.
        if (tail.length < 1 || tail.length > 2) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        const parsed = { command: "devices", action: "get", id };
        if (tail.length === 2) {
            if (!DEVICE_SENSOR_PATTERN.test(tail[1])) return fail();
            parsed.sensor = tail[1];
        }
        return parsed;
    }
    if (action === "pin") {
        if (tail.length !== 2) return fail();
        const id = deviceId(tail[0]);
        if (id === null || !DEVICE_PIN_PATTERN.test(tail[1])) return fail();
        return { command: "devices", action: "pin", id, pin: tail[1] };
    }
    if (action === "set") {
        // set <id> [--room <room>] [--nickname <name>]: at least one label.
        if (tail.length < 1) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        const label = (value) => (
            typeof value === "string" && !value.startsWith("--") &&
            value.trim().length > 0 && value.length <= MAX_DEVICE_LABEL_CHARS
        );
        let room = null;
        let nickname = null;
        for (let index = 1; index < tail.length; index += 1) {
            const token = tail[index];
            const value = tail[index + 1];
            if (token === "--room") {
                if (room !== null || !label(value)) return fail();
                room = value;
                index += 1;
                continue;
            }
            if (token === "--nickname") {
                if (nickname !== null || !label(value)) return fail();
                nickname = value;
                index += 1;
                continue;
            }
            return fail();
        }
        if (room === null && nickname === null) return fail();
        const parsed = { command: "devices", action: "set", id };
        if (room !== null) parsed.room = room;
        if (nickname !== null) parsed.nickname = nickname;
        return parsed;
    }
    if (action === "care") {
        // care <id> <options|info|updates|optimize>
        if (tail.length !== 2 || !DEVICE_CARE_OPS.includes(tail[1])) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        return { command: "devices", action: "care", id, op: tail[1] };
    }
    if (action === "explain" || action === "apply" || action === "revert") {
        // explain|apply|revert <id> <key>
        if (tail.length !== 2) return fail();
        const id = deviceId(tail[0]);
        if (id === null || !DEVICE_KEY_PATTERN.test(tail[1])) return fail();
        return { command: "devices", action, id, key: tail[1] };
    }
    if (action === "adb-pair") {
        // adb-pair <id> <port> <code> [--host ip]
        if (tail.length < 3) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        const port = devicePort(tail[1]);
        if (port === null || !DEVICE_ADB_CODE_PATTERN.test(tail[2])) return fail();
        const extra = tail.slice(3);
        let host = null;
        if (extra.length > 0) {
            if (extra.length !== 2 || extra[0] !== "--host") return fail();
            host = deviceHost(extra[1]);
            if (host === null) return fail();
        }
        const parsed = { command: "devices", action: "adb-pair", id, port, code: tail[2] };
        if (host !== null) parsed.host = host;
        return parsed;
    }
    if (action === "adb-connect") {
        // adb-connect <id> [port]
        if (tail.length < 1 || tail.length > 2) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        const parsed = { command: "devices", action: "adb-connect", id };
        if (tail.length === 2) {
            const port = devicePort(tail[1]);
            if (port === null) return fail();
            parsed.port = port;
        }
        return parsed;
    }
    if (action === "adb-shell") {
        // adb-shell <id> <cmd...>: the remaining words are the command.
        if (tail.length < 2) return fail();
        const id = deviceId(tail[0]);
        if (id === null) return fail();
        const cmd = tail.slice(1).join(" ");
        if (!isValidDeviceCmd(cmd)) return fail();
        return { command: "devices", action: "adb-shell", id, cmd };
    }

    // do <id> <action> [value...]
    if (tail.length < 2) return fail();
    const id = deviceId(tail[0]);
    if (id === null) return fail();
    const doAction = tail[1];
    if (!DEVICE_DO_ACTIONS.includes(doAction)) return fail();
    const valueTokens = tail.slice(2);
    if (DEVICE_DO_VALUE_ACTIONS.includes(doAction)) {
        if (valueTokens.length === 0) return fail();
        const value = valueTokens.join(" ");
        if (!isValidDeviceValue(doAction, value)) return fail();
        return { command: "devices", action: "do", id, do: { action: doAction, value } };
    }
    if (DEVICE_DO_OPTIONAL_VALUE_ACTIONS.includes(doAction)) {
        // `volume_up`/`volume_down` take an optional step count.
        if (valueTokens.length === 0) {
            return { command: "devices", action: "do", id, do: { action: doAction } };
        }
        const value = valueTokens.join(" ");
        if (!isValidDeviceValue(doAction, value)) return fail();
        return { command: "devices", action: "do", id, do: { action: doAction, value } };
    }
    if (valueTokens.length > 0) return fail();
    return { command: "devices", action: "do", id, do: { action: doAction } };
}

/**
 * `reply <conversationKey> <text...>`: the key is one argv element (quote it
 * when the shell would split it), the text is the remaining words joined.
 */
function parseReplyArgs(rest) {
    const usage = "Uso: idupi-phone reply <conversationKey> <texto>";
    const args = Array.isArray(rest) ? rest : [];
    if (args.length < 2) return { command: "help", error: usage };
    const conversationKey = args[0];
    if (typeof conversationKey !== "string" || conversationKey.trim().length === 0) {
        return { command: "help", error: usage };
    }
    const text = args.slice(1).join(" ");
    if (text.trim().length === 0) return { command: "help", error: usage };
    return { command: "reply", conversationKey, text };
}

/**
 * `open-alert <conversationKey|alertId>`: the Android conversation key always
 * has the `app|conversation` shape; anything else is treated as an alert id.
 */
function parseOpenAlertArgs(rest) {
    const usage = "Uso: idupi-phone open-alert <conversationKey|alertId>";
    const args = Array.isArray(rest) ? rest : [];
    if (args.length !== 1) return { command: "help", error: usage };
    const value = args[0];
    if (typeof value !== "string" || value.trim().length === 0) {
        return { command: "help", error: usage };
    }
    return value.includes("|")
        ? { command: "open-alert", conversationKey: value }
        : { command: "open-alert", alertId: value };
}

const MESSAGE_USAGE =
    "Uso: idupi-phone message <" + MESSAGE_APPS.join("|") + "> <to> <texto...>";

/**
 * `message <app> <to> <text...>`: the recipient is one argv element (quote it
 * when it has spaces), the text is the remaining words joined. `to` is the name
 * as the owner said it; the phone resolves it with its contact matcher.
 */
function parseMessageArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    if (args.length < 3) return { command: "help", error: MESSAGE_USAGE };
    const [app, to, ...words] = args;
    if (!MESSAGE_APPS.includes(app)) return { command: "help", error: MESSAGE_USAGE };
    if (typeof to !== "string" || to.trim().length === 0) {
        return { command: "help", error: MESSAGE_USAGE };
    }
    const text = words.join(" ");
    if (text.trim().length === 0) return { command: "help", error: MESSAGE_USAGE };
    return { command: "message", app, to, text };
}

/**
 * `contacts <query>`: the query is the remaining words joined, so an unquoted
 * name works. The phone answers `name<TAB>score<TAB>sources<TAB>phone`.
 */
function parseContactsArgs(rest) {
    const usage = "Uso: idupi-phone contacts <query>";
    const args = Array.isArray(rest) ? rest : [];
    const query = args.join(" ");
    if (query.trim().length === 0) return { command: "help", error: usage };
    return { command: "contacts", query };
}

const MEDIA_USAGE =
    "Uso: idupi-phone media list [" +
    "--app " + MEDIA_FILTERS.join("|") + "] [--since <30m|2h|minutos>] [--limit N] | " +
    "idupi-phone media pull <ids...>";

/** `--since`: plain minutes, or `30m` / `2h`. Returns minutes or null. */
function mediaSinceMinutes(raw) {
    const match = /^(\d+)(m|h)?$/.exec(String(raw ?? "").trim().toLowerCase());
    if (!match) return null;
    const value = Number(match[1]);
    const minutes = match[2] === "h" ? value * 60 : value;
    if (!Number.isInteger(minutes) || minutes < 1 || minutes > MAX_MEDIA_SINCE_MINUTES) {
        return null;
    }
    return minutes;
}

/**
 * `media list|pull` (presentations F1): list reads the images the phone has
 * (WhatsApp folders and/or camera roll), newest first; pull uploads the chosen
 * ids to the PC and prints the local paths. A pull takes 1..30 ids.
 */
function parseMediaArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const [action, ...tail] = args;
    if (action === "pull") {
        if (tail.length < 1 || tail.length > MAX_MEDIA_PULL_IDS) {
            return { command: "help", error: MEDIA_USAGE };
        }
        const ids = [];
        for (const token of tail) {
            if (!/^\d{1,20}$/.test(token)) {
                return { command: "help", error: MEDIA_USAGE };
            }
            if (!ids.includes(token)) ids.push(token);
        }
        return { command: "media", action: "pull", ids };
    }
    if (action !== undefined && action !== "list") {
        return { command: "help", error: MEDIA_USAGE };
    }

    let app = "all";
    let since = undefined;
    let limit;
    for (let index = 0; index < tail.length; index += 1) {
        const token = tail[index];
        if (token === "--app") {
            const value = tail[index + 1];
            if (typeof value !== "string" || !MEDIA_FILTERS.includes(value)) {
                return { command: "help", error: MEDIA_USAGE };
            }
            app = value;
            index += 1;
            continue;
        }
        if (token === "--since") {
            const minutes = mediaSinceMinutes(tail[index + 1]);
            if (minutes === null) {
                return { command: "help", error: MEDIA_USAGE };
            }
            since = minutes;
            index += 1;
            continue;
        }
        if (token === "--limit") {
            const value = tail[index + 1];
            if (!/^\d+$/.test(String(value ?? ""))) {
                return { command: "help", error: MEDIA_USAGE };
            }
            const parsedLimit = Number(value);
            if (
                !Number.isInteger(parsedLimit) || parsedLimit < 1 ||
                parsedLimit > MAX_MEDIA_LIST_LIMIT
            ) {
                return { command: "help", error: MEDIA_USAGE };
            }
            limit = parsedLimit;
            index += 1;
            continue;
        }
        return { command: "help", error: MEDIA_USAGE };
    }

    const parsed = { command: "media", action: "list", app };
    if (since !== undefined) parsed.since = since;
    if (limit !== undefined) parsed.limit = limit;
    return parsed;
}

const CALENDAR_USAGE =
    "Uso: idupi-phone calendar [agenda] [--days N] [--json] | " +
    "idupi-phone calendar free [--days N] [--min M] | " +
    "idupi-phone calendar propose --title T --start ISO [--end ISO] [--all-day] " +
    "[--location L] [--notes N] | idupi-phone calendar proposals";

/** Calendar subcommands share one parser; values are plain argv entries. */
function parseCalendarArgs(rest) {
    const args = Array.isArray(rest) ? [...rest] : [];
    if (args.length === 0) {
        return { command: "calendar", action: "agenda", days: 7, json: false };
    }
    const [sub, ...tail] = args;
    // "agenda" is optional: `calendar --days 3` means `calendar agenda --days 3`.
    if (sub.startsWith("--")) return parseAgendaArgs(args);
    if (sub === "agenda") return parseAgendaArgs(tail);
    if (sub === "free") return parseFreeArgs(tail);
    if (sub === "propose") return parseProposeArgs(tail);
    if (sub === "proposals") {
        if (tail.length > 0) return { command: "help", error: CALENDAR_USAGE };
        return { command: "calendar", action: "proposals" };
    }
    return { command: "help", error: CALENDAR_USAGE };
}

function parseDays(raw, fallback, max) {
    if (raw === undefined) return fallback;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 1 || value > max) return null;
    return value;
}

function parseAgendaArgs(tail) {
    let days = 7;
    let json = false;
    for (let index = 0; index < tail.length; index += 1) {
        const token = tail[index];
        if (token === "--json") {
            json = true;
            continue;
        }
        if (token === "--days") {
            const value = parseDays(tail[index + 1], 7, 30);
            if (value === null) return { command: "help", error: CALENDAR_USAGE };
            days = value;
            index += 1;
            continue;
        }
        return { command: "help", error: CALENDAR_USAGE };
    }
    return { command: "calendar", action: "agenda", days, json };
}

function parseFreeArgs(tail) {
    let days = 7;
    let min = 30;
    for (let index = 0; index < tail.length; index += 1) {
        const token = tail[index];
        if (token === "--days") {
            const value = parseDays(tail[index + 1], 7, 62);
            if (value === null) return { command: "help", error: CALENDAR_USAGE };
            days = value;
            index += 1;
            continue;
        }
        if (token === "--min") {
            const value = parseDays(tail[index + 1], 30, 1440);
            if (value === null) return { command: "help", error: CALENDAR_USAGE };
            min = value;
            index += 1;
            continue;
        }
        return { command: "help", error: CALENDAR_USAGE };
    }
    return { command: "calendar", action: "free", days, min };
}

function parseProposeArgs(tail) {
    let title = null;
    let start = null;
    let end = null;
    let allDay = false;
    let location = null;
    let notes = null;

    const valueAt = (index) => {
        const value = tail[index];
        if (typeof value !== "string" || value.trim().length === 0) return null;
        if (value.startsWith("--")) return null;
        return value.trim();
    };
    const fail = () => ({ command: "help", error: CALENDAR_USAGE });

    for (let index = 0; index < tail.length; index += 1) {
        const token = tail[index];
        if (token === "--all-day") {
            allDay = true;
            continue;
        }
        if (token === "--title") {
            title = valueAt(index + 1);
            if (title === null) return fail();
            index += 1;
            continue;
        }
        if (token === "--start") {
            start = valueAt(index + 1);
            if (start === null || Number.isNaN(Date.parse(start))) return fail();
            index += 1;
            continue;
        }
        if (token === "--end") {
            end = valueAt(index + 1);
            if (end === null || Number.isNaN(Date.parse(end))) return fail();
            index += 1;
            continue;
        }
        if (token === "--location") {
            location = valueAt(index + 1);
            if (location === null) return fail();
            index += 1;
            continue;
        }
        if (token === "--notes") {
            notes = valueAt(index + 1);
            if (notes === null) return fail();
            index += 1;
            continue;
        }
        return fail();
    }

    if (title === null || start === null) return fail();
    return {
        command: "calendar",
        action: "propose",
        title,
        start,
        end,
        allDay,
        location,
        notes,
    };
}

const HEALTH_USAGE =
    "Uso: idupi-phone health [summary] [--days N] [--json] | " +
    "idupi-phone health sources | idupi-phone health refresh [--wait] | " +
    "idupi-phone health digest [--refresh] [--json] | " +
    "idupi-phone health adb [status | pair <host:puerto> <código> | connect <host:puerto>]";

function parseHealthDays(raw) {
    if (raw === undefined) return 7;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 1 || value > 120) return null;
    return value;
}

/** Health subcommands all share this parser; values are plain argv entries. */
function parseHealthArgs(rest) {
    const args = Array.isArray(rest) ? [...rest] : [];
    if (args.length === 0) return { command: "health", action: "summary", days: 7, json: false };
    const [sub, ...tail] = args;
    if (sub.startsWith("--")) return parseHealthSummaryArgs(args);
    if (sub === "summary" || sub === "hoy") return parseHealthSummaryArgs(tail);
    if (sub === "sources") {
        if (tail.length === 1 && tail[0] === "--json") {
            return { command: "health", action: "sources", json: true };
        }
        if (tail.length > 0) return { command: "help", error: HEALTH_USAGE };
        return { command: "health", action: "sources", json: false };
    }
    if (sub === "refresh") return parseHealthRefreshArgs(tail);
    if (sub === "digest") return parseHealthDigestArgs(tail);
    if (sub === "adb") return parseHealthAdbArgs(tail);
    return { command: "help", error: HEALTH_USAGE };
}

function parseHealthSummaryArgs(tail) {
    let days = 7;
    let json = false;
    for (let index = 0; index < tail.length; index += 1) {
        const token = tail[index];
        if (token === "--json") {
            json = true;
            continue;
        }
        if (token === "--days") {
            const value = parseHealthDays(tail[index + 1]);
            if (value === null) return { command: "help", error: HEALTH_USAGE };
            days = value;
            index += 1;
            continue;
        }
        return { command: "help", error: HEALTH_USAGE };
    }
    return { command: "health", action: "summary", days, json };
}

function parseHealthRefreshArgs(tail) {
    let wait = false;
    let json = false;
    for (const token of tail) {
        if (token === "--wait") {
            wait = true;
            continue;
        }
        if (token === "--json") {
            json = true;
            continue;
        }
        return { command: "help", error: HEALTH_USAGE };
    }
    return { command: "health", action: "refresh", wait, json };
}

function parseHealthDigestArgs(tail) {
    let refresh = false;
    let json = false;
    for (const token of tail) {
        if (token === "--refresh") {
            refresh = true;
            continue;
        }
        if (token === "--json") {
            json = true;
            continue;
        }
        return { command: "help", error: HEALTH_USAGE };
    }
    return { command: "health", action: "digest", refresh, json };
}

function parseHealthAdbArgs(tail) {
    if (tail.length === 0) return { command: "health", action: "adb", adbAction: "status" };
    const [sub, ...rest] = tail;
    if (sub === "status") {
        if (rest.length === 1 && rest[0] === "--json") {
            return { command: "health", action: "adb", adbAction: "status", json: true };
        }
        if (rest.length > 0) return { command: "help", error: HEALTH_USAGE };
        return { command: "health", action: "adb", adbAction: "status", json: false };
    }
    if (sub === "pair") {
        if (rest.length !== 2) return { command: "help", error: HEALTH_USAGE };
        if (!validateHostPort(rest[0])) return { command: "help", error: HEALTH_USAGE };
        if (!/^\d{6}$/.test(rest[1])) return { command: "help", error: HEALTH_USAGE };
        return {
            command: "health",
            action: "adb",
            adbAction: "pair",
            hostPort: rest[0],
            code: rest[1],
        };
    }
    if (sub === "connect") {
        if (rest.length !== 1) return { command: "help", error: HEALTH_USAGE };
        if (!validateHostPort(rest[0])) return { command: "help", error: HEALTH_USAGE };
        return {
            command: "health",
            action: "adb",
            adbAction: "connect",
            hostPort: rest[0],
        };
    }
    return { command: "help", error: HEALTH_USAGE };
}

const XIAOMI_USAGE = "Uso: idupi-phone xiaomi link | idupi-phone xiaomi status [--json]";

/**
 * `xiaomi link` starts a PC-assisted account link; `xiaomi status` reports the
 * one in flight. Neither prints a token or a key: `link` prints the URL the
 * phone must open and then polls the state until it is ready/failed.
 */
function parseXiaomiArgs(rest) {
    const args = Array.isArray(rest) ? rest : [];
    const [action, ...tail] = args;
    if (action === "link") {
        if (tail.length > 0) return { command: "help", error: XIAOMI_USAGE };
        return { command: "xiaomi", action: "link" };
    }
    if (action === "status") {
        if (tail.length === 0) return { command: "xiaomi", action: "status", json: false };
        if (tail.length === 1 && tail[0] === "--json") {
            return { command: "xiaomi", action: "status", json: true };
        }
        return { command: "help", error: XIAOMI_USAGE };
    }
    return { command: "help", error: XIAOMI_USAGE };
}

// --- pure formatting -------------------------------------------------------

/** One decimal, binary units. Invalid input degrades to "?". */
export function formatBytes(bytes) {
    const value = Number(bytes);
    if (!Number.isFinite(value) || value < 0) return "?";
    const units = ["B", "KB", "MB", "GB", "TB"];
    let scaled = value;
    let unit = 0;
    while (scaled >= 1024 && unit < units.length - 1) {
        scaled /= 1024;
        unit += 1;
    }
    if (unit === 0) return `${Math.round(scaled)} B`;
    return `${scaled.toFixed(1)} ${units[unit]}`;
}

/** Minutes as "42 min" or "1 h 5 min". */
export function formatDuration(totalMinutes) {
    const minutes = Number(totalMinutes);
    if (!Number.isFinite(minutes) || minutes < 0) return "?";
    const whole = Math.round(minutes);
    if (whole < 60) return `${whole} min`;
    const hours = Math.floor(whole / 60);
    const rest = whole % 60;
    return rest === 0 ? `${hours} h` : `${hours} h ${rest} min`;
}

function formatAgo(seconds) {
    if (seconds < 60) return `hace ${seconds} s`;
    if (seconds < 3600) return `hace ${Math.round(seconds / 60)} min`;
    if (seconds < 86_400) return `hace ${Math.round(seconds / 3600)} h`;
    return `hace ${Math.round(seconds / 86_400)} d`;
}

function numberOrNull(value) {
    const number = Number(value);
    return Number.isFinite(number) ? number : null;
}

/**
 * Pretty summary of GET /api/v1/phone/status.
 *
 * @param {{ latest?: object | null, history?: object[], online?: boolean, lastSeenAt?: string | null }} payload
 * @param {number} [nowMs]
 * @returns {string}
 */
export function formatPhoneStatus(payload, nowMs = Date.now()) {
    const latest = payload && typeof payload === "object" ? payload.latest : null;
    if (!latest || typeof latest !== "object") {
        return "Sin datos del teléfono todavía.";
    }

    const lines = [];
    const rawSeen = payload.lastSeenAt || latest.receivedAt;
    const seenMs = typeof rawSeen === "string" ? Date.parse(rawSeen) : Number.NaN;
    const ago = Number.isFinite(seenMs)
        ? formatAgo(Math.max(0, Math.round((nowMs - seenMs) / 1000)))
        : null;
    const connected = payload.online === true;
    lines.push(
        connected
            ? `Teléfono: en línea${ago ? ` (visto ${ago})` : ""}`
            : `Teléfono: sin conexión${ago ? ` (visto ${ago})` : ""}`,
    );

    const battery = latest.battery;
    if (battery && typeof battery === "object") {
        const percent = numberOrNull(battery.percent);
        if (percent !== null) {
            let line = `Batería: ${Math.round(percent)}%`;
            if (battery.charging === true) line += " (cargando)";
            const temperature = numberOrNull(battery.temperatureC);
            if (temperature !== null) line += ` ${temperature.toFixed(1)} °C`;
            lines.push(line);
        }
    }

    const signal = latest.signal;
    if (signal && typeof signal === "object") {
        const bits = [];
        const level = numberOrNull(signal.level);
        if (level !== null) bits.push(`${level}/5`);
        const dbm = numberOrNull(signal.dbm);
        if (dbm !== null) bits.push(`${dbm} dBm`);
        if (typeof signal.operator === "string" && signal.operator) bits.push(signal.operator);
        if (typeof signal.networkType === "string" && signal.networkType) {
            bits.push(signal.networkType);
        }
        if (bits.length > 0) lines.push(`Señal: ${bits.join(" · ")}`);
    }

    const network = latest.network;
    if (network && typeof network === "object") {
        const kind = String(network.kind || network.type || "");
        if (kind === "wifi") {
            let line = "Red: Wi-Fi";
            if (typeof network.ssid === "string" && network.ssid) line += ` "${network.ssid}"`;
            const rssi = numberOrNull(network.rssiDbm);
            if (rssi !== null) line += ` (${rssi} dBm)`;
            lines.push(line);
        } else if (kind === "mobile") {
            lines.push("Red: datos móviles");
        } else if (kind === "none") {
            lines.push("Red: sin conexión");
        } else if (kind) {
            lines.push(`Red: ${kind}`);
        }
    }

    const memory = latest.memory;
    if (memory && typeof memory === "object") {
        const total = numberOrNull(memory.totalBytes);
        if (total !== null && total > 0) {
            const used = numberOrNull(memory.usedBytes);
            const percent = used === null ? "" : ` (${Math.round((used / total) * 100)}%)`;
            lines.push(`Memoria: ${formatBytes(used)} de ${formatBytes(total)}${percent}`);
        }
    }

    const storage = latest.storage;
    if (storage && typeof storage === "object") {
        const total = numberOrNull(storage.totalBytes);
        if (total !== null && total > 0) {
            const used = numberOrNull(storage.usedBytes);
            const percent = used === null ? "" : ` (${Math.round((used / total) * 100)}%)`;
            lines.push(`Almacenamiento: ${formatBytes(used)} de ${formatBytes(total)}${percent}`);
        }
    }

    const foreground = latest.foregroundApp;
    if (foreground && typeof foreground === "object") {
        const label = typeof foreground.label === "string" ? foreground.label : "";
        const packageName = typeof foreground.packageName === "string"
            ? foreground.packageName
            : "";
        if (label || packageName) {
            const detail = label && packageName ? `${label} (${packageName})` : label || packageName;
            lines.push(`App en primer plano: ${detail}`);
        }
    }

    const topApps = Array.isArray(latest.topAppsToday) ? latest.topAppsToday : [];
    if (topApps.length > 0) {
        lines.push("Más usadas hoy:");
        for (const entry of topApps) {
            if (!entry || typeof entry !== "object") continue;
            const label = typeof entry.label === "string" && entry.label
                ? entry.label
                : String(entry.packageName || "");
            if (!label) continue;
            const minutes = numberOrNull(entry.minutes);
            lines.push(`  - ${label}: ${minutes === null ? "?" : formatDuration(minutes)}`);
        }
    }

    // phone-dashboard T3: the 8 largest apps with the cache a cleanup frees.
    const largestApps = Array.isArray(latest.largestApps) ? latest.largestApps : [];
    if (largestApps.length > 0) {
        lines.push("Apps que más ocupan:");
        for (const entry of largestApps) {
            if (!entry || typeof entry !== "object") continue;
            const label = typeof entry.label === "string" && entry.label
                ? entry.label
                : String(entry.packageName || "");
            if (!label) continue;
            const total = numberOrNull(entry.totalBytes);
            let line = `  - ${label}: ${formatBytes(total)}`;
            const cache = numberOrNull(entry.cacheBytes);
            if (cache !== null && cache > 0) line += ` (caché ${formatBytes(cache)})`;
            lines.push(line);
        }
    }

    return lines.join("\n");
}

/** Human-readable outcome of one failed command, including approval outcomes. */
export function failureMessage(command) {
    if (!command || typeof command !== "object") return NO_RESPONSE;
    const error = typeof command.error === "string" ? command.error : "";
    if (error === "APPROVAL_REJECTED") return "Rechazado en el teléfono.";
    if (error === "APPROVAL_EXPIRED") return "La aprobación venció; no se hizo nada.";
    return `El teléfono falló: ${error || "sin detalle"}`;
}

/** Human-readable outcome of one finished command. */
export function formatCommandResult(command) {
    if (!command || typeof command !== "object") return NO_RESPONSE;
    switch (command.state) {
        case "done": {
            const result = command.result && typeof command.result === "object"
                ? command.result
                : null;
            if (result && typeof result.message === "string" && result.message) {
                // phone-dashboard T7: the agent's playbook keys on this flag to
                // switch from Device Care to the storage screen on a phone
                // without Samsung's cleaner.
                const fallback = result.fallback === true ? " (fallback: true)" : "";
                return `Listo: ${result.message}${fallback}`;
            }
            if (result && typeof result.text === "string" && result.text) {
                return result.text;
            }
            return "Listo.";
        }
        case "failed":
            return failureMessage(command);
        case "expired":
            return EXPIRED;
        default:
            return `${NO_RESPONSE} (estado: ${command.state || "desconocido"})`;
    }
}

/**
 * Normalizes the `result.text` of a `devices list`/`scan` command.
 *
 * The current phone sends 10 tab columns
 * (`id, name, kind, ip, driver, paired, room, nickname, model, controls`).
 * Older phones send only the first 8; the missing model/controls become `-`
 * so the number of columns is stable for the agent either way. Blank lines are
 * dropped; a row with fewer than 8 fields is left exactly as the phone sent it.
 */
export function formatDeviceList(text) {
    if (typeof text !== "string" || text.length === 0) return "";
    const rows = [];
    for (const line of text.split(/\r?\n/)) {
        if (line.trim().length === 0) continue;
        const fields = line.split("\t");
        if (fields.length === 8) {
            rows.push(line + "\t-\t-");
        } else {
            rows.push(line);
        }
    }
    return rows.join("\n");
}

/**
 * `media list` result: one line per image with the id the pull needs, the
 * size and when it was taken. Names come from the filesystem (the phone has no
 * chat names there). Newest first, as the phone sends them.
 */
export function formatMediaList(payload) {
    const images = payload && Array.isArray(payload.images) ? payload.images : [];
    if (images.length === 0) return "No hay imágenes con ese filtro.";
    const lines = [`Imágenes (${images.length}):`];
    for (const image of images) {
        if (!image || typeof image !== "object") continue;
        const id = String(image.id ?? "?");
        const name = typeof image.name === "string" ? image.name : "?";
        const size = formatBytes(image.size);
        const taken = typeof image.takenAt === "string" ? image.takenAt : "?";
        lines.push(`  ${id.padEnd(14)}  ${size.padStart(9)}  ${taken}  ${name}`);
    }
    return lines.join("\n");
}

/**
 * `media pull` result: the local paths the PC agent can read, then the ids
 * that failed with their short reason. Never invents a path for a failed id.
 */
export function formatMediaPull(payload) {
    const uploaded = payload && Array.isArray(payload.uploaded) ? payload.uploaded : [];
    const failed = payload && Array.isArray(payload.failed) ? payload.failed : [];
    const total = uploaded.length + failed.length;
    const lines = [`Imágenes en la PC: ${uploaded.length} de ${total}.`];
    for (const entry of uploaded) {
        if (!entry || typeof entry !== "object") continue;
        if (typeof entry.path === "string" && entry.path.length > 0) {
            lines.push(entry.path);
        }
    }
    if (failed.length > 0) {
        lines.push("No se pudieron subir:");
        for (const entry of failed) {
            if (!entry || typeof entry !== "object") continue;
            const id = String(entry.id ?? "?");
            const error = typeof entry.error === "string" && entry.error
                ? entry.error
                : "error";
            lines.push(`  ${id} — ${error}`);
        }
    }
    return lines.join("\n");
}

/** Recent-command log from GET /api/v1/phone/commands. */
export function formatCommandList(commands) {
    if (!Array.isArray(commands) || commands.length === 0) return "No hay comandos.";
    const lines = [`Comandos recientes (${commands.length}):`];
    for (const command of commands) {
        if (!command || typeof command !== "object") continue;
        const state = String(command.state || "?").padEnd(9);
        const type = String(command.type || "?").padEnd(10);
        let line = `  ${command.id}  ${state}  ${type}  ${command.createdAt}`;
        if (command.state === "failed" && command.error) line += ` — ${command.error}`;
        lines.push(line);
    }
    return lines.join("\n");
}

// --- approvals formatting (phone-approvals, T1) ---------------------------

const APPROVAL_REASON_LABELS = {
    type_submit: "envío de texto",
    sensitive_app: "acción en una app sensible",
    risky_text: "texto riesgoso",
    phone_detected_risky_target: "texto riesgoso detectado en el teléfono",
    // phone-shell T4/T4b: shell commands get their own labels instead of the
    // generic "texto riesgoso" a tap-based delete used to produce.
    shell_optimization: "optimización del teléfono",
    shell_destructive: "acción destructiva de la shell",
    shell_plan: "plan de optimización",
    // lan-devices T4.
    device_control: "control de un dispositivo de la Wi-Fi",
};

const DEFAULT_APPROVAL_MINUTES = 10;

function approvalExpiresMs(entry) {
    const raw = entry && (entry.approvalExpiresAt ?? entry.expiresAt);
    const ms = typeof raw === "string" ? Date.parse(raw) : Number.NaN;
    return Number.isFinite(ms) ? ms : null;
}

function approvalMinutesLeft(entry, nowMs) {
    const expiresMs = approvalExpiresMs(entry);
    if (expiresMs === null) return DEFAULT_APPROVAL_MINUTES;
    return Math.max(1, Math.ceil((expiresMs - nowMs) / 60_000));
}

/** Legible reason of a pending approval, target included when there is one. */
export function formatApprovalReason(entry) {
    const reason = entry && (entry.approvalReason ?? entry.reason);
    const target = entry && (entry.approvalTarget ?? entry.target);
    if (
        (reason === "risky_text" || reason === "phone_detected_risky_target") &&
        typeof target === "string" && target.length > 0
    ) {
        return `toque en "${target}"`;
    }
    return APPROVAL_REASON_LABELS[reason] || "acción riesgosa";
}

/**
 * Line printed when a command is parked: the reason and the time left.
 *
 * @param {object} command the awaiting_approval command
 * @param {number} [nowMs]
 */
export function formatApprovalWait(command, nowMs = Date.now()) {
    return `Esperando tu aprobación en el teléfono (${formatApprovalReason(command)}, ` +
        `vence en ${approvalMinutesLeft(command, nowMs)} min)…`;
}

function approvalCommandLabel(command) {
    if (!command || typeof command !== "object") return "comando";
    const type = typeof command.type === "string" && command.type ? command.type : "comando";
    const label = type === "long_press" ? "long-press" : type;
    const args = command.args && typeof command.args === "object" ? command.args : {};
    let target = null;
    if (typeof args.text === "string" && args.text.trim()) target = args.text.trim();
    else if (typeof args.id === "string" && args.id.trim()) target = args.id.trim();
    else if (Number.isInteger(args.x) && Number.isInteger(args.y)) target = `${args.x},${args.y}`;
    if (!target) return label;
    const short = target.length > 60 ? `${target.slice(0, 57)}...` : target;
    return `${label} "${short}"`;
}

/** Pending approval list from GET /api/v1/phone/approvals. */
export function formatApprovals(payload, nowMs = Date.now()) {
    const approvals = payload && Array.isArray(payload.approvals) ? payload.approvals : [];
    if (approvals.length === 0) return "No hay aprobaciones pendientes.";
    const lines = [`Aprobaciones pendientes (${approvals.length}):`];
    for (const approval of approvals) {
        if (!approval || typeof approval !== "object") continue;
        const bits = [approval.id, approvalCommandLabel(approval.command)];
        const foreground = approval.foregroundApp;
        if (foreground && typeof foreground === "object") {
            const packageName = typeof foreground.packageName === "string"
                ? foreground.packageName
                : "";
            const label = typeof foreground.label === "string" ? foreground.label : "";
            if (label && packageName) bits.push(`${label} (${packageName})`);
            else if (label || packageName) bits.push(label || packageName);
        }
        lines.push(
            `  ${bits.join("  ")}  — ${formatApprovalReason(approval)}, ` +
            `vence en ${approvalMinutesLeft(approval, nowMs)} min`,
        );
    }
    return lines.join("\n");
}

// --- Xiaomi link formatting (T9) -------------------------------------------

const XIAOMI_STATE_LABELS = {
    // A password link asks the phone to sign in; there is no URL to open on
    // the PC side, so the CLI tells the owner to finish on the phone.
    needs_credentials: "Esperando que escribas tu cuenta Xiaomi en el teléfono",
    needs_code: "Esperando el código de verificación en el teléfono",
    needs_captcha: "Esperando que resuelvas el captcha en el teléfono",
    waiting: "Esperando que abras el enlace en el teléfono",
    scanning: "Buscando tus dispositivos en Xiaomi",
    ready: "Listo",
    failed: "Falló",
    expired: "El enlace venció",
    claimed: "Los dispositivos ya se reclamaron",
};

/** The two lines `xiaomi link` prints before it starts polling. */
export function xiaomiLinkInstructions() {
    return (
        "Vinculación de tu cuenta Xiaomi iniciada.\n" +
        "Complétala en el teléfono: abre Ajustes > Cuentas > Xiaomi (o el aviso de IDUPI) " +
        "y escribe tu usuario y clave ahí. Esta PC no recibe la clave.\n"
    );
}

/**
 * One-line status of a Xiaomi link. It reads only the state fields the status
 * endpoint returns; a token, beaconkey or login URL never reaches this text.
 */
export function formatXiaomiLink(link) {
    const value = link && typeof link === "object" ? link : {};
    const state = String(value.state ?? "");
    const label = XIAOMI_STATE_LABELS[state] || state || "Desconocido";
    const done = Number.isInteger(value.regionsDone) ? value.regionsDone : 0;
    const total = Number.isInteger(value.regionsTotal) ? value.regionsTotal : 0;
    const count = Number.isInteger(value.deviceCount) ? value.deviceCount : 0;
    const table = total > 0 ? `Regiones ${done}/${total}` : "";

    if (state === "ready" || state === "claimed") {
        const devices = count === 1 ? "1 dispositivo" : `${count} dispositivos`;
        return `${label}: ${devices}.`;
    }
    if (state === "failed") {
        const detail = typeof value.error === "string" && value.error ? value.error : "sin detalle";
        return `${label}: ${detail}`;
    }
    if (state === "expired") {
        return `${label}. Inicia la vinculación de nuevo.`;
    }
    return table ? `${label} (${table}).` : `${label}.`;
}

// --- calendar formatting (phone-calendar, T1) ------------------------------

const CALENDAR_DAY_MS = 86_400_000;
const WEEKDAY_LABELS = ["dom", "lun", "mar", "mié", "jue", "vie", "sáb"];
const MONTH_LABELS = [
    "ene", "feb", "mar", "abr", "may", "jun",
    "jul", "ago", "sep", "oct", "nov", "dic",
];
const PROPOSAL_STATUS_LABELS = {
    pending: "pendiente",
    approved: "aprobada",
    rejected: "rechazada",
    expired: "expirada",
};
const NO_CALENDAR = "Sin datos del calendario todavía. El teléfono no reportó sus calendarios.";

function offsetOf(payload) {
    const value = payload && typeof payload === "object" ? payload.tzOffsetMinutes : null;
    return Number.isInteger(value) ? value : 0;
}

/** Wall-clock Date in the phone's offset, read with the UTC getters. */
function shiftedDate(iso, offsetMinutes) {
    const ms = Date.parse(String(iso ?? ""));
    if (!Number.isFinite(ms)) return null;
    return new Date(ms + offsetMinutes * 60_000);
}

function pad2(value) {
    return String(value).padStart(2, "0");
}

function calendarDayKey(iso, offsetMinutes) {
    const date = shiftedDate(iso, offsetMinutes);
    if (!date) return "?";
    return `${date.getUTCFullYear()}-${pad2(date.getUTCMonth() + 1)}-${pad2(date.getUTCDate())}`;
}

function calendarDayLabel(iso, offsetMinutes) {
    const date = shiftedDate(iso, offsetMinutes);
    if (!date) return "?";
    return `${WEEKDAY_LABELS[date.getUTCDay()]} ${date.getUTCDate()} ${MONTH_LABELS[date.getUTCMonth()]}`;
}

function calendarTime(iso, offsetMinutes) {
    const date = shiftedDate(iso, offsetMinutes);
    if (!date) return "?";
    return `${pad2(date.getUTCHours())}:${pad2(date.getUTCMinutes())}`;
}

function calendarDateTime(iso, offsetMinutes) {
    return `${calendarDayLabel(iso, offsetMinutes)} ${calendarTime(iso, offsetMinutes)}`;
}

function calendarWhen(event, offsetMinutes) {
    if (event.allDay) return `todo el día (${calendarDayLabel(event.start, offsetMinutes)})`;
    return `${calendarTime(event.start, offsetMinutes)}-${calendarTime(event.end, offsetMinutes)}`;
}

function calendarNameFor(payload, calendarId) {
    const calendars = Array.isArray(payload?.calendars) ? payload.calendars : [];
    const found = calendars.find((entry) => entry && entry.id === calendarId);
    return found && typeof found.name === "string" ? found.name : "";
}

/**
 * User-facing agenda: events grouped by local day, conflicts flagged both per
 * event and in a short summary. Neutral Latin American Spanish.
 */
export function formatCalendarAgenda(payload) {
    if (!payload || !payload.capturedAt) return NO_CALENDAR;
    const offset = offsetOf(payload);
    const events = Array.isArray(payload.events) ? [...payload.events] : [];
    const conflicts = Array.isArray(payload.conflicts) ? payload.conflicts : [];
    const conflictIds = new Set();
    for (const pair of conflicts) {
        if (pair?.a?.id) conflictIds.add(pair.a.id);
        if (pair?.b?.id) conflictIds.add(pair.b.id);
    }

    events.sort((a, b) => Date.parse(a?.start) - Date.parse(b?.start));
    const lines = [
        `Agenda: ${events.length} ${events.length === 1 ? "evento" : "eventos"} ` +
        `(capturada ${calendarDateTime(payload.capturedAt, offset)})`,
    ];
    if (events.length === 0) {
        lines.push("No hay eventos en el rango.");
        return lines.join("\n");
    }

    const groups = new Map();
    for (const event of events) {
        const key = calendarDayKey(event.start, offset);
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(event);
    }
    for (const group of groups.values()) {
        lines.push(calendarDayLabel(group[0].start, offset));
        for (const event of group) {
            const when = event.allDay ? "todo el día" : calendarWhen(event, offset);
            let line = `  ${when.padEnd(16)}  ${event.title}`;
            const calendarName = calendarNameFor(payload, event.calendarId);
            if (calendarName) line += `  [${calendarName}]`;
            if (event.location) line += ` — ${event.location}`;
            if (conflictIds.has(event.id)) line += "  (conflicto)";
            lines.push(line);
        }
    }

    if (conflicts.length > 0) {
        lines.push(`Conflictos: ${conflicts.length}`);
        for (const pair of conflicts) {
            const a = pair?.a;
            const b = pair?.b;
            if (!a || !b) continue;
            lines.push(
                `  "${a.title}" ${calendarWhen(a, offset)} choca con ` +
                `"${b.title}" ${calendarWhen(b, offset)}`,
            );
        }
    }
    return lines.join("\n");
}

/** Free slots grouped by day, in the snapshot's offset. */
export function formatCalendarFree(payload) {
    if (!payload || payload.hasSnapshot !== true) return NO_CALENDAR;
    const offset = offsetOf(payload);
    const slots = Array.isArray(payload.slots) ? payload.slots : [];
    const min = Number.isFinite(payload.minMinutes) ? payload.minMinutes : 30;
    const lines = [`Espacios libres (mínimo ${min} min):`];
    if (slots.length === 0) {
        lines.push("No hay espacios libres en el rango.");
        return lines.join("\n");
    }
    const groups = new Map();
    for (const slot of slots) {
        const key = calendarDayKey(slot.start, offset);
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(slot);
    }
    for (const group of groups.values()) {
        lines.push(calendarDayLabel(group[0].start, offset));
        for (const slot of group) {
            lines.push(
                `  ${calendarTime(slot.start, offset)}-${calendarTime(slot.end, offset)} ` +
                `(${formatDuration(slot.minutes)})`,
            );
        }
    }
    return lines.join("\n");
}

/** Confirmation of a created proposal; writes still wait for the phone. */
export function formatProposalCreated(payload) {
    const proposal = payload && typeof payload === "object" ? payload.proposal : null;
    if (!proposal || typeof proposal !== "object") {
        return "IDUPI devolvió una respuesta inesperada.";
    }
    const offset = offsetOf(payload);
    const lines = [
        `Propuesta creada: ${proposal.id}`,
        `  ${proposal.title}  ${calendarWhen(proposal, offset)}`,
    ];
    if (proposal.location) lines.push(`  Lugar: ${proposal.location}`);
    lines.push("Estado: pendiente. Se escribe solo cuando la apruebas en el teléfono.");
    const conflicts = Array.isArray(proposal.conflicts) ? proposal.conflicts : [];
    if (conflicts.length === 0) {
        lines.push("Sin conflictos.");
    } else {
        lines.push(`Conflictos: ${conflicts.length}`);
        for (const entry of conflicts) {
            lines.push(`  "${entry.title}" ${calendarWhen(entry, offset)}`);
        }
    }
    return lines.join("\n");
}

/** Proposal queue, newest first. */
export function formatCalendarProposals(payload) {
    const proposals = payload && Array.isArray(payload.proposals) ? payload.proposals : [];
    if (proposals.length === 0) return "No hay propuestas.";
    const offset = offsetOf(payload);
    const lines = [`Propuestas (${proposals.length}):`];
    for (const proposal of proposals) {
        if (!proposal || typeof proposal !== "object") continue;
        const status = PROPOSAL_STATUS_LABELS[proposal.status] || proposal.status || "?";
        const conflicts = Array.isArray(proposal.conflicts) ? proposal.conflicts.length : 0;
        let line = `  ${proposal.id}  ${status.padEnd(9)}  "${proposal.title}"  ` +
            calendarWhen(proposal, offset);
        if (conflicts > 0) line += `  (${conflicts} conflicto${conflicts === 1 ? "" : "s"})`;
        lines.push(line);
    }
    return lines.join("\n");
}

// --- health formatting (phone-health, T1) ---------------------------------

const HEALTH_DAY_MS = 86_400_000;

function formatThousands(value) {
    const rounded = Math.round(Number(value));
    if (!Number.isFinite(rounded)) return "?";
    return String(rounded).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
}

function formatDecimal(value) {
    const number = Number(value);
    if (!Number.isFinite(number)) return "?";
    return Number.isInteger(number) ? String(number) : number.toFixed(1);
}

function formatMeters(meters) {
    const value = Number(meters);
    if (!Number.isFinite(value)) return "?";
    return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`;
}

function healthGoal(value, format) {
    return value === null || value === undefined ? "" : ` de ${format(value)}`;
}

/** Compact, neutral Spanish lines for one merged day. */
export function formatHealthMetrics(metrics) {
    const source = metrics && typeof metrics === "object" ? metrics : {};
    const lines = [];
    const add = (text) => {
        if (text) lines.push(`  ${text}`);
    };
    if (source.steps !== null && source.steps !== undefined) {
        add(`Pasos: ${formatThousands(source.steps)}${healthGoal(source.stepsGoal, formatThousands)}`);
    }
    if (source.sleepMinutes !== null && source.sleepMinutes !== undefined) {
        add(
            `Sueño: ${formatDuration(source.sleepMinutes)}` +
            healthGoal(source.sleepGoalMinutes, formatDuration),
        );
    }
    if (source.heartRateBpm !== null && source.heartRateBpm !== undefined) {
        add(`Frecuencia cardíaca: ${Math.round(source.heartRateBpm)} lpm`);
    }
    if (source.restingHeartRateBpm !== null && source.restingHeartRateBpm !== undefined) {
        add(`Frecuencia en reposo: ${Math.round(source.restingHeartRateBpm)} lpm`);
    }
    if (
        source.heartRateMin !== null && source.heartRateMin !== undefined &&
        source.heartRateMax !== null && source.heartRateMax !== undefined
    ) {
        add(`Rango cardíaco: ${Math.round(source.heartRateMin)}-${Math.round(source.heartRateMax)} lpm`);
    }
    if (source.exerciseMinutes !== null && source.exerciseMinutes !== undefined) {
        add(
            `Ejercicio: ${formatDuration(source.exerciseMinutes)}` +
            healthGoal(source.exerciseGoalMinutes, formatDuration),
        );
    }
    const calories = source.activeCaloriesKcal ?? source.caloriesKcal;
    if (calories !== null && calories !== undefined) {
        add(`Calorías: ${formatThousands(calories)} kcal`);
    }
    if (source.distanceM !== null && source.distanceM !== undefined) {
        add(`Distancia: ${formatMeters(source.distanceM)}`);
    }
    if (source.waterMl !== null && source.waterMl !== undefined) {
        add(`Agua: ${formatThousands(source.waterMl)}${healthGoal(source.waterGoalMl, formatThousands)} ml`);
    }
    if (source.weightKg !== null && source.weightKg !== undefined) {
        add(`Peso: ${formatDecimal(source.weightKg)} kg`);
    }
    if (source.spo2Pct !== null && source.spo2Pct !== undefined) {
        add(`SpO2: ${Math.round(source.spo2Pct)}%`);
    }
    if (source.stress !== null && source.stress !== undefined) {
        const label = typeof source.stressLabel === "string" && source.stressLabel
            ? ` (${source.stressLabel})`
            : "";
        add(`Estrés: ${Math.round(source.stress)}${label}`);
    }
    if (source.screenTimeMinutes !== null && source.screenTimeMinutes !== undefined) {
        let line = `Pantalla: ${formatDuration(source.screenTimeMinutes)}`;
        if (source.unlocks !== null && source.unlocks !== undefined) {
            line += ` · ${formatThousands(source.unlocks)} desbloqueos`;
        }
        add(line);
    }
    if (source.nightScreenMinutes !== null && source.nightScreenMinutes !== undefined) {
        add(`Uso nocturno: ${formatDuration(source.nightScreenMinutes)}`);
    }
    const topApps = Array.isArray(source.topApps) ? source.topApps : [];
    if (topApps.length > 0) {
        add(
            "Apps: " +
            topApps.slice(0, 4)
                .map((entry) => `${entry.label} ${formatDuration(entry.minutes)}`)
                .join(", "),
        );
    }
    const workouts = Array.isArray(source.workouts) ? source.workouts : [];
    if (workouts.length > 0) {
        add(
            "Ejercicios: " +
            workouts.slice(0, 3)
                .map((entry) => `${entry.type || "sesión"} ${formatDuration(entry.minutes || 0)}`)
                .join(", "),
        );
    }
    return lines;
}

/** Day summary: newest day first, only days that carry data. */
export function formatHealthSummary(payload, nowMs = Date.now()) {
    const days = payload && Array.isArray(payload.days) ? payload.days : [];
    const offset = Number.isInteger(payload?.tzOffsetMinutes) ? payload.tzOffsetMinutes : 0;
    const withData = days.filter(
        (entry) => entry && entry.metrics && Object.keys(entry.metrics).length > 0,
    );
    if (withData.length === 0) {
        return "Sin datos de salud todavía. Ejecuta: idupi-phone health refresh";
    }
    const shifted = new Date(nowMs + offset * 60_000);
    const today = shifted.toISOString().slice(0, 10);
    const yesterday = new Date(shifted.getTime() - HEALTH_DAY_MS).toISOString().slice(0, 10);
    const rangeDays = Number.isInteger(payload?.rangeDays) ? payload.rangeDays : days.length;
    const lines = [`Salud (${rangeDays} ${rangeDays === 1 ? "día" : "días"}):`];
    for (const entry of [...withData].reverse()) {
        const label = entry.date === today ? "Hoy" : entry.date === yesterday ? "Ayer" : entry.date;
        lines.push(`${label} (${entry.date})`);
        lines.push(...formatHealthMetrics(entry.metrics));
    }
    return lines.join("\n");
}

export function formatHealthSources(payload) {
    const sources = payload && Array.isArray(payload.sources) ? payload.sources : [];
    const apps = payload && Array.isArray(payload.installedApps) ? payload.installedApps : [];
    const future = payload && Array.isArray(payload.futureSources) ? payload.futureSources : [];
    const lines = ["Fuentes de salud:"];
    if (sources.length === 0) {
        lines.push("  Sin fuentes registradas.");
    }
    for (const source of sources) {
        const id = source.id || source.source || "?";
        const label = source.label && source.label !== id ? ` (${source.label})` : "";
        const last = source.lastCaptureAt
            ? `última captura ${source.lastCaptureAt}`
            : "sin datos";
        lines.push(`  ${id}${label}: ${last}`);
    }
    if (future.length > 0) {
        lines.push("Fuentes futuras:");
        for (const source of future) {
            const state = source.enabled === true
                ? source.configured === true ? "habilitada" : "habilitada sin configurar"
                : "deshabilitada";
            lines.push(`  ${source.id} (${source.label || source.id}): ${state}`);
        }
    }
    if (apps.length > 0) {
        lines.push("Apps de salud en el teléfono:");
        for (const app of apps) {
            const label = app.label ? ` — ${app.label}` : "";
            const route = app.route ? ` (${app.route})` : "";
            lines.push(`  ${app.packageName}${label}${route}`);
        }
    }
    return lines.join("\n");
}

export function formatHealthRefresh(job) {
    if (!job || typeof job !== "object") return "IDUPI devolvió una respuesta inesperada.";
    const statusLabels = {
        queued: "en cola",
        running: "en curso",
        done: "listo",
        failed: "falló",
    };
    const lines = [`Actualización de salud: ${statusLabels[job.status] || job.status || "?"}`];
    if (job.id) lines.push(`  Job: ${job.id}`);
    for (const result of Array.isArray(job.results) ? job.results : []) {
        const source = result.source || "?";
        if (result.ok) {
            const detail = result.sourceApp ? ` (${result.sourceApp})` : "";
            lines.push(`  ${source}: ${result.metrics || 0} métricas${detail}`);
        } else {
            lines.push(`  ${source}: no se pudo leer (${result.reason || "error"})`);
        }
    }
    if (job.status === "queued" || job.status === "running") {
        lines.push("  Sigue en curso; usa --wait para esperar el resultado.");
    }
    if (job.error) lines.push(`  Detalle: ${job.error}`);
    return lines.join("\n");
}

const DIGEST_STATUS_LABELS = {
    ready: "listo",
    analyzing: "analizando",
    failed: "falló",
};

/**
 * Daily digest as the owner reads it: the summary, highlights, recommendations
 * and agenda notes, with the "not medical advice" footer the card also shows.
 */
export function formatHealthDigest(digest) {
    if (!digest || typeof digest !== "object") return "IDUPI devolvió una respuesta inesperada.";
    const date = digest.date || "hoy";
    const status = DIGEST_STATUS_LABELS[digest.status] || digest.status || "?";
    const lines = [`Resumen de salud (${date}): ${status}`];
    if (digest.status === "analyzing") {
        lines.push("El agente todavía está escribiendo el resumen.");
    }
    if (digest.error) lines.push(`  Error: ${digest.error}`);
    if (digest.summary) {
        lines.push("");
        lines.push(digest.summary);
    }
    const highlights = Array.isArray(digest.highlights) ? digest.highlights : [];
    if (highlights.length > 0) {
        lines.push("");
        lines.push("Destacados:");
        for (const entry of highlights) lines.push(`  - ${entry}`);
    }
    const recommendations = Array.isArray(digest.recommendations) ? digest.recommendations : [];
    if (recommendations.length > 0) {
        lines.push("");
        lines.push("Recomendaciones:");
        for (const entry of recommendations) lines.push(`  - ${entry}`);
    }
    const agendaNotes = Array.isArray(digest.agendaNotes) ? digest.agendaNotes : [];
    if (agendaNotes.length > 0) {
        lines.push("");
        lines.push("Agenda:");
        for (const entry of agendaNotes) lines.push(`  - ${entry}`);
    }
    if (digest.available === false) {
        lines.push("");
        lines.push("Sin datos de salud todavía: ejecuta idupi-phone health refresh.");
    }
    lines.push("");
    lines.push("No es consejo médico.");
    return lines.join("\n");
}

export function formatHealthAdb(payload) {
    if (!payload || typeof payload !== "object") return "IDUPI devolvió una respuesta inesperada.";
    const adb = payload.adb || {};
    const scrcpy = payload.scrcpy || {};
    const lines = [];
    lines.push(`ADB: ${adb.found === true ? "encontrado" : "no encontrado"}${adb.path ? ` (${adb.path})` : ""}`);
    if (scrcpy.found === true) {
        const version = scrcpy.version ? ` ${scrcpy.version}` : "";
        lines.push(`scrcpy:${version} (${scrcpy.path})`);
    } else {
        lines.push("scrcpy: no encontrado (instálalo con winget Genymobile.scrcpy)");
    }
    if (payload.connected === true) {
        lines.push(`Conexión: ${payload.serial}${payload.via ? ` (${payload.via})` : ""}`);
    } else {
        lines.push("Conexión: sin teléfono conectado");
    }
    const targets = Array.isArray(payload.targets) ? payload.targets : [];
    if (targets.length > 0) {
        lines.push("Objetivos guardados:");
        for (const target of targets) {
            const model = target.model ? ` · ${target.model}` : "";
            const last = target.lastConnectedAt ? ` · ${target.lastConnectedAt}` : "";
            lines.push(`  ${target.serial} · ${target.network}${model}${last}`);
        }
    }
    return lines.join("\n");
}

// --- process output --------------------------------------------------------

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

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

// --- HTTP client -----------------------------------------------------------

/**
 * Header that carries the running bubble turn's secret, when the server
 * launched this CLI for one. The secret comes only from the child env the
 * runner set; screen text can never mint or extend it. It is never printed.
 */
export function turnGrantHeader(env = process.env) {
    const grant = env && typeof env === "object" ? env[TURN_GRANT_ENV] : undefined;
    if (typeof grant !== "string" || grant.length === 0) return {};
    return { [TURN_GRANT_HEADER]: grant };
}

function apiRequest(method, path, body, timeoutMs = 10_000, extraHeaders = null) {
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
        // Long polls take up to 30 s; every other call should answer fast.
        req.setTimeout(timeoutMs, () => req.destroy(new Error("timeout")));
        req.on("error", reject);
        if (payload) req.write(payload);
        req.end();
    });
}

async function fetchStatus(json) {
    let res;
    try {
        res = await apiRequest("GET", "/api/v1/phone/status");
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status !== 200) fail(`IDUPI respondió HTTP ${res.status}.`);
    if (json) {
        writeOut(JSON.stringify(res.json, null, 2) + "\n");
        return;
    }
    writeOut(formatPhoneStatus(res.json) + "\n");
}

async function fetchApprovals(json) {
    let res;
    try {
        res = await apiRequest("GET", "/api/v1/phone/approvals?state=pending");
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status !== 200) fail(`IDUPI respondió HTTP ${res.status}.`);
    if (json) {
        writeOut(JSON.stringify(res.json, null, 2) + "\n");
        return;
    }
    writeOut(formatApprovals(res.json) + "\n");
}

async function enqueue(type, args) {
    let res;
    try {
        res = await apiRequest(
            "POST",
            "/api/v1/phone/commands",
            { type, args },
            10_000,
            turnGrantHeader(process.env),
        );
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status === 400) {
        fail(`No se pudo enviar el comando: ${res.json?.error || "inválido"}`);
    }
    if (res.status !== 201 || !res.json?.command?.id) {
        fail(`IDUPI respondió HTTP ${res.status}.`);
    }
    return res.json.command;
}

async function waitForCommand(id, budgetMs = DEADLINE_MS) {
    let deadline = Date.now() + budgetMs;
    for (;;) {
        const remaining = deadline - Date.now();
        if (remaining <= 0) return null;
        const wait = Math.min(
            WAIT_BUDGET_SECONDS,
            Math.max(1, Math.ceil(remaining / 1000)),
        );
        const path =
            `/api/v1/phone/commands/${encodeURIComponent(id)}?wait=${wait}`;
        let res;
        try {
            res = await apiRequest("GET", path, undefined, HTTP_TIMEOUT_MS);
        } catch {
            fail(serverUnreachable());
        }
        if (res.status === 401) fail(TOKEN_REJECTED);
        if (res.status === 404) fail("El comando ya no existe en el servidor.");
        if (res.status !== 200) fail(`IDUPI respondió HTTP ${res.status}.`);
        const command = res.json?.command;
        if (!command) fail("IDUPI devolvió una respuesta inesperada.");
        if (command.state === "done" || command.state === "failed" || command.state === "expired") {
            return command;
        }
        if (command.state === "awaiting_approval") {
            // The approval owns a 10 min TTL, longer than the command budget:
            // keep polling until the owner decides or the approval expires.
            const approvalMs = typeof command.approvalExpiresAt === "string"
                ? Date.parse(command.approvalExpiresAt)
                : Number.NaN;
            if (Number.isFinite(approvalMs)) {
                const approvalDeadline = approvalMs + DEADLINE_MS;
                if (approvalDeadline > deadline) deadline = approvalDeadline;
            }
        }
        await sleep(200);
    }
}

/**
 * Refuses the forwarder when this CLI is running inside a desk turn: the desk
 * agent must never bounce its own request back into the desk.
 */
export function deskForwardRefusal(env = process.env) {
    const turnId = env && typeof env === "object" ? env[DESK_TURN_ID_ENV] : undefined;
    if (typeof turnId === "string" && turnId.trim().length > 0) {
        return "No puedo reenviar al escritorio desde un pedido del escritorio.";
    }
    return null;
}

/**
 * Polls a forwarded desk turn with a bounded budget. Long polls (wait=N) keep
 * the loop cheap; the moment the budget runs out the caller says the honest
 * "sent, follow it in the panel" line instead of pretending it finished.
 *
 * @param {{
 *   id: string,
 *   getTurn: (id: string, waitSeconds: number) => Promise<{ status: number, json?: object }>,
 *   budgetMs?: number,
 *   now?: () => number,
 *   sleep?: (ms: number) => Promise<void>,
 * }} options
 */
export async function waitForDeskTurn({
    id,
    getTurn,
    budgetMs = DESK_ASK_BUDGET_MS,
    now = Date.now,
    sleep: sleepFn = sleep,
} = {}) {
    const deadline = now() + Math.max(1, Number(budgetMs) || DESK_ASK_BUDGET_MS);
    for (;;) {
        const remaining = deadline - now();
        if (remaining <= 0) return { state: "timeout" };
        const wait = Math.max(1, Math.min(DESK_ASK_POLL_WAIT_SECONDS, Math.ceil(remaining / 1000)));
        let res;
        try {
            res = await getTurn(id, wait);
        } catch {
            return { state: "lost" };
        }
        if (res?.status === 401) return { state: "unauthorized" };
        if (!res || res.status !== 200 || !res.json?.turn) {
            return { state: "lost" };
        }
        const turn = res.json.turn;
        if (turn.status === "done") return { state: "done", turn };
        if (turn.status === "failed") return { state: "failed", turn };
        if (turn.status === "cancelled") return { state: "cancelled", turn };
        await sleepFn(200);
    }
}

/** Owner-facing text for one forwarded-turn outcome. */
export function formatDeskForwardResult(result) {
    switch (result?.state) {
        case "done": {
            const answer = typeof result.turn?.answer === "string" ? result.turn.answer.trim() : "";
            return answer.length > 0 ? answer : "El escritorio terminó el pedido sin respuesta.";
        }
        case "failed": {
            const error = typeof result.turn?.error === "string" ? result.turn.error.trim() : "";
            return error.length > 0
                ? `El pedido falló en el escritorio: ${error}`
                : "El pedido falló en el escritorio.";
        }
        case "cancelled":
            return "El pedido se canceló en el escritorio.";
        case "unauthorized":
            return TOKEN_REJECTED;
        case "lost":
            return "El pedido se envió al escritorio, pero ya no está disponible.";
        case "timeout":
            return DESK_ASK_TIMEOUT_MESSAGE;
        default:
            return "El pedido se envió al escritorio, pero no pude leer la respuesta.";
    }
}

async function runDeskAsk(parsed) {
    const refusal = deskForwardRefusal(process.env);
    if (refusal) {
        fail(refusal);
        return;
    }
    let res;
    try {
        res = await apiRequest(
            "POST",
            "/api/v1/desk/turns",
            { text: parsed.text, relayedFrom: "phone" },
        );
    } catch {
        fail(serverUnreachable());
        return;
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status === 503) {
        fail("IDUPI Desk no está disponible en este equipo; activa el agente del escritorio en la PC.");
    }
    if (res.status !== 202 || typeof res.json?.turn?.id !== "string") {
        const detail = res.json && typeof res.json.error === "string" ? `: ${res.json.error}` : "";
        fail(`No pude enviar el pedido al escritorio (HTTP ${res.status})${detail}.`);
    }
    const id = res.json.turn.id;
    const result = await waitForDeskTurn({
        id,
        getTurn: (turnId, wait) => apiRequest(
            "GET",
            `/api/v1/desk/turns/${encodeURIComponent(turnId)}?wait=${wait}`,
            undefined,
            HTTP_TIMEOUT_MS,
        ),
    });
    writeOut(formatDeskForwardResult(result) + "\n");
}

function requireFinished(command) {
    if (!command) fail(NO_RESPONSE);
    if (command.state === "expired") fail(EXPIRED);
    if (command.state === "failed") fail(failureMessage(command));
    return command;
}

/** Local midnight today plus `days` days: the default agenda range. */
function calendarRange(days) {
    const nowDate = new Date();
    const from = new Date(nowDate.getFullYear(), nowDate.getMonth(), nowDate.getDate());
    const to = new Date(from.getTime() + days * CALENDAR_DAY_MS);
    return { from: from.toISOString(), to: to.toISOString() };
}

/** Calendar API call with the same error mapping as the rest of the CLI. */
async function calendarRequest(method, path, body) {
    let res;
    try {
        res = await apiRequest(method, path, body);
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status >= 400) {
        const detail = res.json && typeof res.json.error === "string" ? `: ${res.json.error}` : "";
        fail(`IDUPI respondió HTTP ${res.status}${detail}.`);
    }
    return res;
}

async function runCalendar(parsed) {
    if (parsed.action === "agenda") {
        const { from, to } = calendarRange(parsed.days);
        const path = "/api/v1/phone/calendar" +
            `?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`;
        const res = await calendarRequest("GET", path);
        if (parsed.json) {
            writeOut(JSON.stringify(res.json, null, 2) + "\n");
            return;
        }
        writeOut(formatCalendarAgenda(res.json) + "\n");
        return;
    }

    if (parsed.action === "free") {
        const { from, to } = calendarRange(parsed.days);
        const path = "/api/v1/phone/calendar/free" +
            `?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&min=${parsed.min}`;
        const res = await calendarRequest("GET", path);
        writeOut(formatCalendarFree(res.json) + "\n");
        return;
    }

    if (parsed.action === "propose") {
        const body = {
            title: parsed.title,
            start: parsed.start,
            allDay: parsed.allDay,
            source: "idupi-phone",
        };
        if (parsed.end) body.end = parsed.end;
        if (parsed.location) body.location = parsed.location;
        if (parsed.notes) body.notes = parsed.notes;
        const res = await calendarRequest("POST", "/api/v1/phone/calendar/proposals", body);
        writeOut(formatProposalCreated(res.json) + "\n");
        return;
    }

    if (parsed.action === "proposals") {
        const res = await calendarRequest("GET", "/api/v1/phone/calendar/proposals?status=pending");
        writeOut(formatCalendarProposals(res.json) + "\n");
        return;
    }

    fail("Comando de calendario no reconocido.");
}

// --- health API calls (phone-health, T1) ----------------------------------

async function healthRequest(method, path, body) {
    let res;
    try {
        res = await apiRequest(method, path, body, 90_000);
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    if (res.status >= 400) {
        const detail = res.json && typeof res.json.error === "string" ? `: ${res.json.error}` : "";
        fail(`IDUPI respondió HTTP ${res.status}${detail}.`);
    }
    return res;
}

async function waitHealthJob(id) {
    const deadline = Date.now() + 120_000;
    for (;;) {
        const res = await healthRequest("GET", `/api/v1/health/refresh/${encodeURIComponent(id)}`);
        const job = res.json?.job;
        if (!job) fail("IDUPI devolvió una respuesta inesperada.");
        if (job.status === "done" || job.status === "failed") return job;
        if (Date.now() >= deadline) return job;
        await sleep(1500);
    }
}

/** Polls the digest until the agent finishes or the 120 s budget runs out. */
async function waitHealthDigest() {
    const deadline = Date.now() + 120_000;
    for (;;) {
        const res = await healthRequest("GET", "/api/v1/health/digest");
        const digest = res.json;
        if (!digest || typeof digest !== "object") {
            fail("IDUPI devolvió una respuesta inesperada.");
        }
        if (digest.status !== "analyzing") return digest;
        if (Date.now() >= deadline) return digest;
        await sleep(1500);
    }
}

async function runHealth(parsed) {
    if (parsed.action === "summary") {
        const res = await healthRequest("GET", `/api/v1/health/summary?days=${parsed.days}`);
        if (parsed.json) {
            writeOut(JSON.stringify(res.json, null, 2) + "\n");
            return;
        }
        writeOut(formatHealthSummary(res.json) + "\n");
        return;
    }

    if (parsed.action === "sources") {
        const res = await healthRequest("GET", "/api/v1/health/sources");
        if (parsed.json) {
            writeOut(JSON.stringify(res.json, null, 2) + "\n");
            return;
        }
        writeOut(formatHealthSources(res.json) + "\n");
        return;
    }

    if (parsed.action === "refresh") {
        const res = await healthRequest("POST", "/api/v1/health/refresh", {});
        let job = res.json?.job;
        if (!job) fail("IDUPI devolvió una respuesta inesperada.");
        if (parsed.wait) job = await waitHealthJob(job.id);
        if (parsed.json) {
            writeOut(JSON.stringify(job, null, 2) + "\n");
            return;
        }
        writeOut(formatHealthRefresh(job) + "\n");
        return;
    }

    if (parsed.action === "digest") {
        let digest;
        if (parsed.refresh) {
            const res = await healthRequest("POST", "/api/v1/health/digest", { refresh: true });
            digest = res.json;
            if (!digest || typeof digest !== "object") {
                fail("IDUPI devolvió una respuesta inesperada.");
            }
            if (digest.status === "analyzing") digest = await waitHealthDigest();
        } else {
            const res = await healthRequest("GET", "/api/v1/health/digest");
            digest = res.json;
            if (!digest || typeof digest !== "object") {
                fail("IDUPI devolvió una respuesta inesperada.");
            }
        }
        if (parsed.json) {
            writeOut(JSON.stringify(digest, null, 2) + "\n");
            return;
        }
        writeOut(formatHealthDigest(digest) + "\n");
        return;
    }

    if (parsed.action === "adb") {
        let res;
        if (parsed.adbAction === "pair") {
            await healthRequest("POST", "/api/v1/health/adb/pair", {
                hostPort: parsed.hostPort,
                code: parsed.code,
            });
            writeOut(`Emparejado con ${parsed.hostPort}. Ahora conecta: ` +
                `idupi-phone health adb connect <host:puerto>\n`);
            return;
        }
        if (parsed.adbAction === "connect") {
            const connected = await healthRequest("POST", "/api/v1/health/adb/connect", {
                hostPort: parsed.hostPort,
            });
            const serial = connected.json?.serial || parsed.hostPort;
            writeOut(`Conectado: ${serial}\n`);
            return;
        }
        res = await healthRequest("GET", "/api/v1/health/adb");
        if (parsed.json) {
            writeOut(JSON.stringify(res.json, null, 2) + "\n");
            return;
        }
        writeOut(formatHealthAdb(res.json) + "\n");
        return;
    }

    fail("Comando de salud no reconocido.");
}

// --- Xiaomi link API calls (T9) -------------------------------------------

const XIAOMI_POLL_INTERVAL_MS = 1_500;
// The link TTL is 10 min; the CLI budget is a little longer so the last poll
// always observes the terminal state instead of cutting off early.
const XIAOMI_LINK_BUDGET_MS = 11 * 60 * 1000;

/**
 * Calls one Xiaomi link route. Never prints or logs a body that could carry a
 * token: `link` and `status` only ever JSON-stringify the parsed status, whose
 * shape has no secrets.
 */
async function xiaomiRequest(method, path, body) {
    let res;
    try {
        res = await apiRequest(method, path, body, HTTP_TIMEOUT_MS);
    } catch {
        fail(serverUnreachable());
    }
    if (res.status === 401) fail(TOKEN_REJECTED);
    return res;
}

async function fetchXiaomiStatus(id) {
    const res = await xiaomiRequest("GET", `/api/v1/xiaomi/link/${encodeURIComponent(id)}`);
    if (res.status === 404) fail("El enlace Xiaomi ya no existe en el servidor.");
    if (res.status !== 200) fail(`IDUPI respondió HTTP ${res.status}.`);
    if (!res.json || typeof res.json !== "object") {
        fail("IDUPI devolvió una respuesta inesperada.");
    }
    return res.json;
}

async function runXiaomi(parsed) {
    if (parsed.action === "status") {
        const active = await xiaomiRequest("GET", "/api/v1/xiaomi/link/active");
        if (active.status === 404) {
            if (parsed.json) {
                writeOut(JSON.stringify({ state: "none" }, null, 2) + "\n");
            } else {
                writeOut("No hay un enlace Xiaomi en curso.\n");
            }
            return;
        }
        if (active.status !== 200 || !active.json || typeof active.json !== "object") {
            fail(`IDUPI respondió HTTP ${active.status}.`);
        }
        if (parsed.json) {
            writeOut(JSON.stringify(active.json, null, 2) + "\n");
            return;
        }
        writeOut(formatXiaomiLink(active.json) + "\n");
        return;
    }

    if (parsed.action === "link") {
        // `xiaomi link` starts a PASSWORD link: the phone signs in Xiaomi Home
        // on the phone and posts the credentials to /credentials. There is no
        // QR URL to print, so the CLI never reads `loginUrl` here (it POSTs no
        // body, and the routes default to the password method).
        const created = await xiaomiRequest("POST", "/api/v1/xiaomi/link");
        if (created.status !== 201 || !created.json?.linkId) {
            const detail = created.json && typeof created.json.error === "string"
                ? `: ${created.json.error}`
                : "";
            fail(`No se pudo iniciar la vinculación (HTTP ${created.status})${detail}.`);
        }
        writeOut(xiaomiLinkInstructions());
        writeOut("Esperando el inicio de sesión y la búsqueda de dispositivos...\n");

        const deadline = Date.now() + XIAOMI_LINK_BUDGET_MS;
        for (;;) {
            const status = await fetchXiaomiStatus(created.json.linkId);
            if (status.state === "ready") {
                writeOut(formatXiaomiLink(status) + "\n");
                writeOut("En el teléfono, entra en Ajustes > Cuentas > Xiaomi y toca Importar.\n");
                return;
            }
            if (status.state === "failed") {
                fail(formatXiaomiLink(status));
            }
            if (status.state === "expired" || status.state === "claimed") {
                fail(formatXiaomiLink(status));
            }
            if (Date.now() >= deadline) {
                fail("El enlace Xiaomi no terminó a tiempo. Inténtalo de nuevo.");
            }
            await sleep(XIAOMI_POLL_INTERVAL_MS);
        }
    }

    fail("Comando de Xiaomi no reconocido.");
}

/**
 * Maps a parsed CLI command to the queue type and args. Pure so the CLI tests
 * cover the wire shape the agent's `settings` calls produce (T7).
 */
export function actionFor(parsed) {
    switch (parsed.command) {
        case "tap":
        case "long_press":
            return { type: parsed.command, args: parsed.target };
        case "type": {
            const args = { text: parsed.text };
            if (parsed.submit) args.submit = true;
            return { type: "type", args };
        }
        case "scroll":
            return { type: "scroll", args: { direction: parsed.direction } };
        case "global":
            return { type: "global", args: { action: parsed.action } };
        case "open":
            return { type: "open", args: { app: parsed.app } };
        case "settings": {
            const args = { screen: parsed.screen };
            if (parsed.package) args.package = parsed.package;
            return { type: "settings", args };
        }
        case "shell": {
            const args = { action: parsed.action };
            if (parsed.topic) args.topic = parsed.topic;
            if (parsed.package) args.package = parsed.package;
            if (parsed.mode) args.mode = parsed.mode;
            if (parsed.bucket) args.bucket = parsed.bucket;
            if (Array.isArray(parsed.packages)) args.packages = parsed.packages;
            if (Array.isArray(parsed.steps)) args.steps = parsed.steps;
            return { type: "shell", args };
        }
        case "system": {
            const args = { action: parsed.action };
            if (parsed.value !== undefined) args.value = parsed.value;
            if (parsed.stream) args.stream = parsed.stream;
            if (parsed.label) args.label = parsed.label;
            return { type: "system", args };
        }
        case "guardian": {
            const args = { action: parsed.action };
            if (parsed.package) args.package = parsed.package;
            if (parsed.level) args.level = parsed.level;
            return { type: "guardian", args };
        }
        case "devices": {
            const args = { action: parsed.action };
            if (parsed.id) args.id = parsed.id;
            if (parsed.sensor) args.sensor = parsed.sensor;
            if (parsed.pin) args.pin = parsed.pin;
            if (parsed.room) args.room = parsed.room;
            if (parsed.nickname) args.nickname = parsed.nickname;
            if (parsed.do) args.do = parsed.do;
            if (parsed.op) args.op = parsed.op;
            if (parsed.key) args.key = parsed.key;
            if (parsed.host) args.host = parsed.host;
            if (parsed.port !== undefined) args.port = parsed.port;
            if (parsed.code) args.code = parsed.code;
            if (parsed.cmd) args.cmd = parsed.cmd;
            return { type: "devices", args };
        }
        case "reply": {
            const args = { conversationKey: parsed.conversationKey, text: parsed.text };
            if (parsed.alertId) args.alertId = parsed.alertId;
            return { type: "reply", args };
        }
        case "open-alert": {
            const args = {};
            if (parsed.conversationKey) args.conversationKey = parsed.conversationKey;
            if (parsed.alertId) args.alertId = parsed.alertId;
            return { type: "open-alert", args };
        }
        case "message":
            return {
                type: "message",
                args: { app: parsed.app, to: parsed.to, text: parsed.text },
            };
        case "contacts":
            return { type: "contacts", args: { query: parsed.query } };
        case "media": {
            const args = { action: parsed.action };
            if (parsed.app) args.app = parsed.app;
            if (parsed.since !== undefined) args.since = parsed.since;
            if (parsed.limit !== undefined) args.limit = parsed.limit;
            if (Array.isArray(parsed.ids)) args.ids = parsed.ids;
            return { type: "media", args };
        }
        case "wait":
            return { type: "wait", args: { ms: parsed.ms } };
        case "screen":
            return { type: "screen", args: {} };
        default:
            return null;
    }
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

    if (parsed.command === "status") {
        await fetchStatus(parsed.json);
        return;
    }

    if (parsed.command === "approvals") {
        await fetchApprovals(parsed.json);
        return;
    }

    if (parsed.command === "log") {
        let res;
        try {
            res = await apiRequest("GET", "/api/v1/phone/commands?limit=20");
        } catch {
            fail(serverUnreachable());
        }
        if (res.status === 401) fail(TOKEN_REJECTED);
        if (res.status !== 200) fail(`IDUPI respondió HTTP ${res.status}.`);
        writeOut(formatCommandList(res.json?.commands) + "\n");
        return;
    }

    if (parsed.command === "calendar") {
        await runCalendar(parsed);
        return;
    }

    if (parsed.command === "health") {
        await runHealth(parsed);
        return;
    }

    if (parsed.command === "xiaomi") {
        await runXiaomi(parsed);
        return;
    }

    if (parsed.command === "desk") {
        await runDeskAsk(parsed);
        return;
    }

    const action = actionFor(parsed);
    if (!action) fail("Comando no reconocido.");

    const created = await enqueue(action.type, action.args);
    if (created.state === "awaiting_approval") {
        writeOut(formatApprovalWait(created) + "\n");
    }
    const waitBudget = parsed.command === "media" && parsed.action === "pull"
        ? MEDIA_PULL_BUDGET_MS
        : DEADLINE_MS;
    const finished = requireFinished(await waitForCommand(created.id, waitBudget));

    if (parsed.command === "screen") {
        if (parsed.json) {
            writeOut(JSON.stringify(finished.result, null, 2) + "\n");
            return;
        }
        const text = finished.result && typeof finished.result === "object"
            ? finished.result.text
            : null;
        if (typeof text !== "string" || text.length === 0) {
            fail("El teléfono no devolvió el texto de la pantalla.");
        }
        writeOut(text.endsWith("\n") ? text : text + "\n");
        return;
    }

    if (parsed.command === "devices" && (parsed.action === "list" || parsed.action === "scan")) {
        // Normalize the device table so an older 8-column phone still reads as
        // the 10 columns the agent expects (T5).
        const text = finished.result && typeof finished.result === "object"
            ? finished.result.text
            : null;
        if (typeof text === "string" && text.length > 0) {
            writeOut(formatDeviceList(text) + "\n");
            return;
        }
    }

    if (parsed.command === "media") {
        const result = finished.result && typeof finished.result === "object"
            ? finished.result
            : null;
        if (!result) fail("El teléfono no devolvió la lista de imágenes.");
        writeOut(
            (parsed.action === "pull" ? formatMediaPull(result) : formatMediaList(result)) + "\n",
        );
        return;
    }

    writeOut(formatCommandResult(finished) + "\n");
}

const invokedDirectly = process.argv[1]
    ? import.meta.url === pathToFileURL(resolvePath(process.argv[1])).href
    : false;

if (invokedDirectly) {
    main().catch((err) => {
        fail(`Error inesperado: ${err?.message || String(err)}`);
    });
}
