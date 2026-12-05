// Phone agent store (phone-agent, T1 + phone-approvals, T1).
//
// Two different things live here:
//
//   - The status snapshot the phone reports: the latest one plus a sampled
//     24 h history, persisted in idupi-server/data/phone-status.json
//     (gitignored). Writes are atomic (temp file + rename), same as
//     inbox-store.mjs.
//   - The PC-to-phone command queue: in memory only, because a command is
//     worthless after 60 s and a server restart must never replay a stale tap.
//
// Risk gate (phone-approvals): every command is classified before it enters the
// queue. A gated command parks as `awaiting_approval` and is never delivered
// until the owner approves it on the phone. Approval persistence lives in
// phone-approval-store.mjs; this store owns the command side of the
// transition, so a rejection or an expiry always fails the command instead of
// letting it run.
//
// The store is synchronous on purpose: payloads are small and the route
// handlers call it between awaits, so an async API would only add interleaving
// bugs. Subscribers are notified on every queue change so the phone long-poll
// and the PC result wait can answer immediately without polling.

import { randomBytes } from "node:crypto";
import { mkdirSync, readFileSync, renameSync, unlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { RISK_KINDS, RISK_REASONS, classifyCommand, isDataWipeText } from "./phone-risk.mjs";
import { renameWithRetry } from "./atomic-rename.mjs";

// Status body: one snapshot is a few hundred bytes; 64 KiB covers every field
// without letting a client buffer an arbitrary payload.
export const DEFAULT_MAX_STATUS_BYTES = 64 * 1024;
export const DEFAULT_MAX_RESULT_BYTES = 256 * 1024;

// History: at most one sample every 5 minutes, the last 24 h, 300 entries.
export const DEFAULT_HISTORY_INTERVAL_MS = 5 * 60 * 1000;
export const DEFAULT_HISTORY_TTL_MS = 24 * 60 * 60 * 1000;
export const DEFAULT_HISTORY_LIMIT = 300;

// A pending command that nobody picked up in 60 s must never run later.
export const DEFAULT_COMMAND_TTL_MS = 60 * 1000;
export const DEFAULT_MAX_FINISHED_COMMANDS = 100;

// "online" means the phone talked to the server (status or poll) recently.
export const DEFAULT_ONLINE_WINDOW_MS = 2 * 60 * 1000;

export const DEFAULT_COMMAND_LIST_LIMIT = 20;
export const MAX_COMMAND_LIST_LIMIT = 100;

export const COMMAND_ID_PATTERN = /^phc-[0-9a-f]{12}$/;
export const COMMAND_TYPES = [
    "screen",
    "tap",
    "long_press",
    "type",
    "scroll",
    "global",
    "open",
    "settings",
    "shell",
    "system",
    "reply",
    "open-alert",
    "message",
    "contacts",
    "guardian",
    "devices",
    "media",
    "wait",
    "status",
];
export const COMMAND_STATES = [
    "pending",
    "awaiting_approval",
    "delivered",
    "done",
    "failed",
    "expired",
];
export const SCROLL_DIRECTIONS = ["up", "down", "left", "right"];
export const GLOBAL_ACTIONS = ["back", "home", "recents", "notifications", "quick_settings"];

// Phone-dashboard T7: the settings command is a fixed allowlist, never a
// free-form intent from the PC. `app` is the one screen that takes a package.
export const SETTINGS_SCREENS = ["device-care", "storage", "battery", "apps"];
export const SETTINGS_APP_SCREEN = "app";

// Phone-shell T4: the typed `shell` command replaces a free-form shell with a
// closed action list. Both sides validate the same contract: the server here
// (queue boundary) and the helper on the phone (execution boundary), so a
// command that slips past one is still refused by the other.
export const SHELL_ACTIONS = [
    "info",
    "scan",
    "trim-caches",
    "free-ram",
    "standby",
    "force-stop",
    "background",
    "disable",
    "enable",
    "uninstall",
    "batch",
];
// T4b: a batch is one plan with 1..30 steps. `info`, `scan` and `batch` are
// refused inside a batch: they are reads or another plan, never one step.
export const SHELL_BATCH_STEP_ACTIONS = [
    "trim-caches",
    "force-stop",
    "background",
    "disable",
    "enable",
    "uninstall",
];
export const SHELL_BATCH_MAX_STEPS = 30;
// `info` takes exactly a topic; every other action takes exactly its own keys.
// `processes` is the per-process RAM view the RAM playbook reads before freeing.
export const SHELL_INFO_TOPICS = ["storage", "memory", "battery", "packages", "processes"];
// `background <pkg> allow|ignore` maps to appops RUN_IN_BACKGROUND (ignore) and
// RUN_ANY_IN_BACKGROUND (allow).
export const SHELL_BACKGROUND_MODES = ["allow", "ignore"];
// `standby <pkg> <bucket>` maps to `am set-standby-bucket`.
export const SHELL_STANDBY_BUCKETS = [
    "active",
    "working_set",
    "frequent",
    "rare",
    "restricted",
];
// `free-ram` optionally force-stops a list of heavy background packages after
// `am kill-all`; the list is bounded so one command stays small.
export const SHELL_MAX_FREE_RAM_PACKAGES = 20;

// Direct phone system controls: native Android APIs + typed shell toggles so
// the agent never has to tap through Quick Settings or Settings UI.
export const SYSTEM_ACTIONS = [
    "state",
    "torch",
    "volume",
    "ringer",
    "media",
    "open-url",
    "alarm",
    "timer",
    "wifi",
    "bluetooth",
    "brightness",
    "dnd",
    "power-saver",
    "rotation",
    "dark-mode",
];
export const SYSTEM_VOLUME_STREAMS = ["media", "ring", "alarm", "notification", "call"];
export const SYSTEM_VOLUME_KEYWORDS = ["up", "down", "mute", "unmute"];
export const SYSTEM_TORCH_VALUES = ["on", "off", "toggle"];
export const SYSTEM_RINGER_VALUES = ["normal", "vibrate", "silent"];
export const SYSTEM_MEDIA_VALUES = ["play", "pause", "play_pause", "next", "previous", "stop"];
export const SYSTEM_TOGGLE_VALUES = ["on", "off"];
export const SYSTEM_DARK_MODE_VALUES = ["on", "off", "auto"];
export const SYSTEM_DND_VALUES = ["on", "off", "priority", "alarms"];
export const SYSTEM_URL_PATTERN = /^(?:https?:\/\/|geo:|mailto:)\S+$/i;
export const SYSTEM_ALARM_PATTERN = /^([01]?[0-9]|2[0-3]):([0-5][0-9])$/;
export const MAX_SYSTEM_URL_CHARS = 2048;
export const MAX_SYSTEM_LABEL_CHARS = 80;
export const MIN_SYSTEM_TIMER_SECONDS = 1;
export const MAX_SYSTEM_TIMER_SECONDS = 86_400;

// Guardian watch list: levels are additive, never disable/uninstall.
export const GUARDIAN_ACTIONS = ["list", "add", "remove", "run"];
export const GUARDIAN_LEVELS = ["none", "background", "strict", "stop"];

// LAN devices (lan-devices T4): one closed remote-control surface for TVs,
// players and speakers announced on the phone's Wi-Fi. `id` is the stable id
// from `devices list`; the phone may also resolve a name like contacts.
export const DEVICE_ACTIONS = [
    "list",
    "scan",
    "get",
    "pair",
    "pin",
    "do",
    "set",
    "care",
    "explain",
    "apply",
    "revert",
    "adb-pair",
    "adb-connect",
    "adb-shell",
];
export const DEVICE_DO_ACTIONS = [
    "power_off",
    "power_on",
    "volume_up",
    "volume_down",
    "volume_set",
    "volume_get",
    "mute",
    "key",
    "launch",
    "open_url",
    "input",
    "info",
    // Xiaomi rows (T5): the same `do` envelope carries the MiOT vocabulary.
    "power",
    "mode",
    "fan_level",
    "brightness",
    "target_temperature",
    "action",
];
// `do` actions that require a value; the rest must not carry one unless they
// are in the optional list below.
export const DEVICE_DO_VALUE_ACTIONS = [
    "volume_set",
    "mute",
    "key",
    "launch",
    "open_url",
    "input",
    "power",
    "mode",
    "fan_level",
    "brightness",
    "target_temperature",
    "action",
];
// Volume steps are optional: `volume_down 4` steps four times, `volume_down`
// keeps the single-step form. `volume_get` reads only and takes no value.
export const DEVICE_DO_OPTIONAL_VALUE_ACTIONS = ["volume_up", "volume_down"];
export const DEVICE_KEYS = [
    "home",
    "back",
    "up",
    "down",
    "left",
    "right",
    "ok",
    "play",
    "pause",
    "menu",
];
// Android TV / Google TV pairing PIN: 4 to 8 hex digits, as shown on the TV.
export const DEVICE_PIN_PATTERN = /^[0-9a-fA-F]{4,8}$/;
// Only a web URL: no file:, no javascript:, no bare host.
export const DEVICE_URL_PATTERN = /^https?:\/\/\S+$/i;
export const MAX_DEVICE_ID_CHARS = 120;
export const MAX_DEVICE_VALUE_CHARS = 300;
// `set` labels a device: room and/or nickname, 1..40 chars each.
export const MAX_DEVICE_LABEL_CHARS = 40;

// home-control T9 (TV care): `care` reads/ranks the device care options;
// `explain`/`apply`/`revert` act on one option key; the `adb-*` actions drive a
// network-adb session the phone owns. The key grammar keeps option ids simple.
export const DEVICE_CARE_OPS = ["options", "info", "updates", "optimize"];
export const DEVICE_KEY_PATTERN = /^[a-z0-9.\-]{3,60}$/;
// Xiaomi rows (T5): `get` reads one device, optionally one sensor key; `do`
// takes the MiOT vocabulary with a value drawn from the device's own spec.
export const DEVICE_SENSOR_PATTERN = /^[A-Za-z0-9._-]{2,40}$/;
export const DEVICE_ACTION_SLUG_PATTERN = /^[a-z0-9._-]{2,60}$/;
export const DEVICE_BRIGHTNESS_MIN = 1;
export const DEVICE_BRIGHTNESS_MAX = 100;
export const DEVICE_TARGET_TEMPERATURE_MIN = 16;
export const DEVICE_TARGET_TEMPERATURE_MAX = 32;
// A host or IP with no whitespace/NUL; the phone resolves what it needs.
export const DEVICE_HOST_PATTERN = /^[^\s\0]{1,255}$/;
// Android TV / Google TV Wireless debugging pairing code.
export const DEVICE_ADB_CODE_PATTERN = /^\d{6}$/;
export const DEVICE_PORT_MIN = 1;
export const DEVICE_PORT_MAX = 65535;
export const MAX_DEVICE_HOST_CHARS = 255;
export const MAX_DEVICE_CMD_CHARS = 2000;

// Presentations F1: `media` lists images from the WhatsApp media folders or the
// camera roll, and `pull` uploads the chosen ids to the PC. Ids are MediaStore
// ids (decimal strings); the app resolves them inside the same filter.
export const MEDIA_ACTIONS = ["list", "pull"];
export const MEDIA_FILTERS = ["whatsapp", "camera", "all"];
export const MEDIA_ID_PATTERN = /^\d{1,20}$/;
export const MAX_MEDIA_PULL_IDS = 30;
export const DEFAULT_MEDIA_LIST_LIMIT = 30;
export const MAX_MEDIA_LIST_LIMIT = 60;
// `--since` is minutes: one month is plenty for "las que me llegaron hoy".
export const MAX_MEDIA_SINCE_MINUTES = 60 * 24 * 30;
// Refused on both sides even though they are valid package ids: stopping,
// background-limiting or disabling them breaks the phone, IDUPI itself or the
// channel the command travels through.
export const SHELL_PROTECTED_PACKAGES = [
    "com.idupi.app",
    "com.idupi.shell",
    "android",
    "com.android.systemui",
    "com.android.settings",
    "com.android.phone",
    "com.android.providers.settings",
    "com.google.android.gms",
    "com.sec.android.app.launcher",
    "com.samsung.android.honeyboard",
];

/** Actions that name a package, and therefore honour the protected list. */
export const SHELL_PACKAGE_ACTIONS = [
    "force-stop",
    "background",
    "standby",
    "disable",
    "uninstall",
];

/** True when a shell action would refuse this package as protected. */
export function isProtectedShellPackage(action, packageName) {
    if (!SHELL_PACKAGE_ACTIONS.includes(action)) return false;
    return SHELL_PROTECTED_PACKAGES.includes(packageName);
}

// A package id: at least two dot-separated segments, each starting with a
// letter (the first) or a letter/underscore (the rest). Same rule on the phone.
export const PACKAGE_NAME_PATTERN = /^[a-zA-Z][\w]*(\.[a-zA-Z_][\w]*)+$/;

export function isValidPackageName(value) {
    return typeof value === "string" && PACKAGE_NAME_PATTERN.test(value);
}

// Error codes the approval gate writes on a command. APPROVAL_REQUIRED travels
// the other way: the phone sends it as the error of a refused execution.
export const APPROVAL_REJECTED_CODE = "APPROVAL_REJECTED";
export const APPROVAL_EXPIRED_CODE = "APPROVAL_EXPIRED";
export const APPROVAL_REQUIRED_CODE = "APPROVAL_REQUIRED";

const STATUS_FILE = "phone-status.json";
const MAX_TEXT_CHARS = 4000;
const MAX_TARGET_TEXT_CHARS = 500;
const MAX_TARGET_ID_CHARS = 200;
const MAX_APP_CHARS = 200;
// alert-actions T1: the Android conversation key is `app|conversation` (app
// <=120, conversation <=200), and an alert id may be the inbox id or the
// captured notification key.
const MAX_REPLY_KEY_CHARS = 400;
const MAX_REPLY_ALERT_ID_CHARS = 400;
// agent-direct-actions T4: `message` names the app and the recipient as the
// owner said it (1..120 chars); `contacts` searches by text (1..120 chars).
export const MESSAGE_APPS = ["whatsapp", "telegram", "messenger", "instagram", "sms"];
export const MAX_MESSAGE_TO_CHARS = 120;
export const MAX_CONTACTS_QUERY_CHARS = 120;
export const DEFAULT_CONTACTS_LIMIT = 5;
export const MIN_CONTACTS_LIMIT = 1;
export const MAX_CONTACTS_LIMIT = 10;
const MAX_COMMAND_ERROR_CHARS = 300;
const MAX_COORDINATE = 100_000;
const MAX_WAIT_MS = 10_000;

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function isPlainObject(value) {
    return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function clone(value) {
    return value && typeof value === "object" ? { ...value } : value;
}

function toIso(value, fallback) {
    if (value instanceof Date && !Number.isNaN(value.getTime())) return value.toISOString();
    if (typeof value === "number") {
        const fromNumber = new Date(value);
        if (!Number.isNaN(fromNumber.getTime())) return fromNumber.toISOString();
    }
    if (typeof value === "string") {
        const fromString = new Date(value);
        if (!Number.isNaN(fromString.getTime())) return fromString.toISOString();
    }
    return fallback;
}

function clip(value, maxChars) {
    const text = typeof value === "string" ? value : String(value ?? "");
    return text.length > maxChars ? text.slice(0, maxChars) : text;
}

function serializedBytes(value) {
    try {
        return Buffer.byteLength(JSON.stringify(value), "utf8");
    } catch {
        return Number.POSITIVE_INFINITY;
    }
}

function requireString(value, field, maxChars) {
    if (typeof value !== "string") {
        throw typedError("INVALID_COMMAND", `${field} must be a string`);
    }
    const trimmed = value.trim();
    if (trimmed.length === 0) {
        throw typedError("INVALID_COMMAND", `${field} is required`);
    }
    if (value.length > maxChars) {
        throw typedError("INVALID_COMMAND", `${field} exceeds ${maxChars} characters`);
    }
    return value;
}

function requireCoordinate(value, field) {
    if (!Number.isInteger(value) || value < 0 || value > MAX_COORDINATE) {
        throw typedError("INVALID_COMMAND", `${field} must be an integer between 0 and ${MAX_COORDINATE}`);
    }
    return value;
}

function rejectUnknownArgs(args, allowed) {
    for (const key of Object.keys(args)) {
        if (!allowed.includes(key)) {
            throw typedError("INVALID_COMMAND", `unknown arg for this command: ${key}`);
        }
    }
}

/**
 * Validates the target of tap / long_press: exactly one of text, id or x+y.
 */
function normalizeTarget(args) {
    rejectUnknownArgs(args, ["text", "id", "x", "y"]);
    const hasText = args.text !== undefined;
    const hasId = args.id !== undefined;
    const hasX = args.x !== undefined;
    const hasY = args.y !== undefined;
    const forms = [hasText, hasId, hasX || hasY].filter(Boolean).length;
    if (forms !== 1) {
        throw typedError(
            "INVALID_COMMAND",
            "target must be exactly one of: text, id, or x + y",
        );
    }
    if (hasText) {
        return { text: requireString(args.text, "text", MAX_TARGET_TEXT_CHARS) };
    }
    if (hasId) {
        return { id: requireString(args.id, "id", MAX_TARGET_ID_CHARS) };
    }
    if (!hasX || !hasY) {
        throw typedError("INVALID_COMMAND", "x and y must be sent together");
    }
    return {
        x: requireCoordinate(args.x, "x"),
        y: requireCoordinate(args.y, "y"),
    };
}

/** Validates one shell package argument: a valid id, capped and not protected. */
function normalizeShellPackage(action, value, { allowProtected = false } = {}) {
    // The protected check runs first: `android` is a real package id that the
    // stricter name regex below would reject anyway, and naming the real reason
    // tells the phone (and the agent) that the refusal is deliberate.
    if (!allowProtected && isProtectedShellPackage(action, value)) {
        throw typedError("INVALID_COMMAND", `package is protected: ${value}`);
    }
    if (!isValidPackageName(value)) {
        throw typedError("INVALID_COMMAND", "package must be a valid package name");
    }
    if (value.length > MAX_APP_CHARS) {
        throw typedError("INVALID_COMMAND", `package exceeds ${MAX_APP_CHARS} characters`);
    }
    return value;
}

/**
 * Validates one batch step exactly like the single action of the same name
 * (T4b). `info`, `scan` and `batch` are not reachable inside a batch.
 */
function normalizeShellStep(rawStep) {
    if (!isPlainObject(rawStep)) {
        throw typedError("INVALID_COMMAND", "batch steps must be objects");
    }
    if (!SHELL_BATCH_STEP_ACTIONS.includes(rawStep.action)) {
        throw typedError(
            "INVALID_COMMAND",
            "batch step action must be one of: " + SHELL_BATCH_STEP_ACTIONS.join(", "),
        );
    }
    return normalizeShellAction(rawStep);
}

/**
 * Validates the typed `shell` command (phone-shell T4 + T4b). Each action
 * accepts exactly the keys of the contract: no action is free-form, and an
 * extra key is refused even when it looks harmless.
 */
function normalizeShellAction(args) {
    switch (args.action) {
        case "info":
            rejectUnknownArgs(args, ["action", "topic"]);
            if (!SHELL_INFO_TOPICS.includes(args.topic)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "topic must be one of: " + SHELL_INFO_TOPICS.join(", "),
                );
            }
            return { action: "info", topic: args.topic };
        case "scan":
            // Runs in the app, no helper: this is the read half of T4b.
            rejectUnknownArgs(args, ["action"]);
            return { action: "scan" };
        case "trim-caches":
            rejectUnknownArgs(args, ["action"]);
            return { action: "trim-caches" };
        case "free-ram": {
            // RAM pressure: `am kill-all` plus an optional list of heavy
            // background packages to force-stop. Each package is validated like
            // a force-stop, so the protected list applies to this kill list.
            rejectUnknownArgs(args, ["action", "packages"]);
            if (args.packages === undefined) return { action: "free-ram" };
            if (!Array.isArray(args.packages)) {
                throw typedError("INVALID_COMMAND", "packages must be an array");
            }
            if (args.packages.length > SHELL_MAX_FREE_RAM_PACKAGES) {
                throw typedError(
                    "INVALID_COMMAND",
                    `packages must contain 0 to ${SHELL_MAX_FREE_RAM_PACKAGES} items`,
                );
            }
            return {
                action: "free-ram",
                packages: args.packages.map((pkg) => normalizeShellPackage("force-stop", pkg)),
            };
        }
        case "standby":
            // `am set-standby-bucket <pkg> <bucket>`: a restrict-only level.
            rejectUnknownArgs(args, ["action", "package", "bucket"]);
            if (!SHELL_STANDBY_BUCKETS.includes(args.bucket)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "bucket must be one of: " + SHELL_STANDBY_BUCKETS.join(", "),
                );
            }
            return {
                action: "standby",
                package: normalizeShellPackage("standby", args.package),
                bucket: args.bucket,
            };
        case "force-stop":
            rejectUnknownArgs(args, ["action", "package"]);
            return {
                action: "force-stop",
                package: normalizeShellPackage("force-stop", args.package),
            };
        case "background":
            rejectUnknownArgs(args, ["action", "package", "mode"]);
            if (!SHELL_BACKGROUND_MODES.includes(args.mode)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "mode must be one of: " + SHELL_BACKGROUND_MODES.join(", "),
                );
            }
            return {
                action: "background",
                package: normalizeShellPackage("background", args.package),
                mode: args.mode,
            };
        case "disable":
            rejectUnknownArgs(args, ["action", "package"]);
            return {
                action: "disable",
                package: normalizeShellPackage("disable", args.package),
            };
        case "enable":
            // Undo: enabling is always safe, so the protected list does not
            // apply (it is also how the owner recovers a package by hand).
            rejectUnknownArgs(args, ["action", "package"]);
            return {
                action: "enable",
                package: normalizeShellPackage("enable", args.package, { allowProtected: true }),
            };
        case "uninstall":
            // T4b: `pm uninstall --user 0 <pkg>`. The protected list applies
            // for the same reason it does to disable: uninstalling IDUPI, the
            // shell helper or a system package must never be reachable.
            rejectUnknownArgs(args, ["action", "package"]);
            return {
                action: "uninstall",
                package: normalizeShellPackage("uninstall", args.package),
            };
        case "batch": {
            // One plan, 1..30 steps, no duplicates. The server is the queue
            // boundary; the phone re-validates every step before running it.
            rejectUnknownArgs(args, ["action", "steps"]);
            if (!Array.isArray(args.steps)) {
                throw typedError("INVALID_COMMAND", "steps must be an array");
            }
            if (args.steps.length < 1 || args.steps.length > SHELL_BATCH_MAX_STEPS) {
                throw typedError(
                    "INVALID_COMMAND",
                    `steps must contain 1 to ${SHELL_BATCH_MAX_STEPS} items`,
                );
            }
            const steps = args.steps.map(normalizeShellStep);
            const seen = new Set();
            for (const step of steps) {
                const key = JSON.stringify(step);
                if (seen.has(key)) {
                    throw typedError("INVALID_COMMAND", "duplicate batch step");
                }
                seen.add(key);
            }
            return { action: "batch", steps };
        }
        default:
            throw typedError("INVALID_COMMAND", "unknown shell action");
    }
}

function normalizeShellArgs(args) {
    rejectUnknownArgs(args, ["action", "topic", "package", "mode", "bucket", "packages", "steps"]);
    if (!SHELL_ACTIONS.includes(args.action)) {
        throw typedError("INVALID_COMMAND", "action must be one of: " + SHELL_ACTIONS.join(", "));
    }
    return normalizeShellAction(args);
}

/**
 * Validates the `value` of one devices `do` action against its own rule
 * (lan-devices T4). The action decides the shape: volume 0..100, mute on/off,
 * a fixed key, an http(s) URL, or a free-form label for launch/input.
 */
function normalizeDeviceValue(action, value) {
    if (value === undefined) {
        throw typedError("INVALID_COMMAND", `value is required for ${action}`);
    }
    const text = requireString(value, "value", MAX_DEVICE_VALUE_CHARS);
    switch (action) {
        case "volume_set": {
            if (!/^\d{1,3}$/.test(text)) {
                throw typedError("INVALID_COMMAND", "value must be an integer between 0 and 100");
            }
            const volume = Number(text);
            if (!Number.isInteger(volume) || volume < 0 || volume > 100) {
                throw typedError("INVALID_COMMAND", "value must be an integer between 0 and 100");
            }
            return text;
        }
        case "volume_up":
        case "volume_down": {
            // Optional step count: `volume_down 4` presses it four times.
            if (!/^\d{1,2}$/.test(text)) {
                throw typedError("INVALID_COMMAND", "value must be an integer between 1 and 50");
            }
            const steps = Number(text);
            if (!Number.isInteger(steps) || steps < 1 || steps > 50) {
                throw typedError("INVALID_COMMAND", "value must be an integer between 1 and 50");
            }
            return text;
        }
        case "mute":
            if (text !== "on" && text !== "off") {
                throw typedError("INVALID_COMMAND", "value must be one of: on, off");
            }
            return text;
        case "key":
            if (!DEVICE_KEYS.includes(text)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "value must be one of: " + DEVICE_KEYS.join(", "),
                );
            }
            return text;
        case "open_url":
            if (!DEVICE_URL_PATTERN.test(text)) {
                throw typedError("INVALID_COMMAND", "value must be an http or https URL");
            }
            return text;
        case "power":
            // Xiaomi (T5): on/off in the same nested `do` envelope. The
            // `power_on`/`power_off` aliases stay valid with no value.
            if (text !== "on" && text !== "off") {
                throw typedError("INVALID_COMMAND", "value must be one of: on, off");
            }
            return text;
        case "mode":
            // The number the device's value-list carries; a label is only for
            // speaking. The phone resolves it against the spec.
            if (!/^\d{1,3}$/.test(text)) {
                throw typedError("INVALID_COMMAND", "value must be a mode number from the device value-list");
            }
            return text;
        case "fan_level":
            if (!/^\d{1,3}$/.test(text)) {
                throw typedError("INVALID_COMMAND", "value must be an integer");
            }
            return text;
        case "brightness": {
            const brightness = /^\d{1,3}$/.test(text) ? Number(text) : Number.NaN;
            if (
                !Number.isInteger(brightness) ||
                brightness < DEVICE_BRIGHTNESS_MIN ||
                brightness > DEVICE_BRIGHTNESS_MAX
            ) {
                throw typedError(
                    "INVALID_COMMAND",
                    `value must be an integer between ${DEVICE_BRIGHTNESS_MIN} and ${DEVICE_BRIGHTNESS_MAX}`,
                );
            }
            return text;
        }
        case "target_temperature": {
            const temperature = /^\d{1,2}$/.test(text) ? Number(text) : Number.NaN;
            if (
                !Number.isInteger(temperature) ||
                temperature < DEVICE_TARGET_TEMPERATURE_MIN ||
                temperature > DEVICE_TARGET_TEMPERATURE_MAX
            ) {
                throw typedError(
                    "INVALID_COMMAND",
                    `value must be an integer between ${DEVICE_TARGET_TEMPERATURE_MIN} and ${DEVICE_TARGET_TEMPERATURE_MAX}`,
                );
            }
            return text;
        }
        case "action":
            // A spec slug from `controls` (`actions=toggle,reset-filter-life`).
            if (!DEVICE_ACTION_SLUG_PATTERN.test(text)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "value must be 2 to 40 chars of a-z, 0-9, dash or underscore",
                );
            }
            return text;
        default:
            // launch / input: a bounded label the driver resolves (app name,
            // app id or an input name).
            return text;
    }
}

/** Validates the nested `do` object of a devices command. */
function normalizeDeviceDo(raw) {
    if (!isPlainObject(raw)) {
        throw typedError("INVALID_COMMAND", "do must be an object");
    }
    rejectUnknownArgs(raw, ["action", "value"]);
    if (!DEVICE_DO_ACTIONS.includes(raw.action)) {
        throw typedError(
            "INVALID_COMMAND",
            "do.action must be one of: " + DEVICE_DO_ACTIONS.join(", "),
        );
    }
    const normalized = { action: raw.action };
    if (DEVICE_DO_VALUE_ACTIONS.includes(raw.action)) {
        normalized.value = normalizeDeviceValue(raw.action, raw.value);
    } else if (DEVICE_DO_OPTIONAL_VALUE_ACTIONS.includes(raw.action)) {
        if (raw.value !== undefined) {
            normalized.value = normalizeDeviceValue(raw.action, raw.value);
        }
    } else if (raw.value !== undefined) {
        throw typedError("INVALID_COMMAND", `value is not allowed with ${raw.action}`);
    }
    return normalized;
}

/** Validates a TV care option key (`[a-z0-9.-]{3,60}`). */
function requireDeviceKey(value) {
    if (typeof value !== "string" || !DEVICE_KEY_PATTERN.test(value)) {
        throw typedError(
            "INVALID_COMMAND",
            "key must be 3 to 60 chars of a-z, 0-9, dot or dash",
        );
    }
    return value;
}

/** Validates a TCP port for the network-adb actions. */
function requireDevicePort(value) {
    if (!Number.isInteger(value) || value < DEVICE_PORT_MIN || value > DEVICE_PORT_MAX) {
        throw typedError(
            "INVALID_COMMAND",
            `port must be an integer between ${DEVICE_PORT_MIN} and ${DEVICE_PORT_MAX}`,
        );
    }
    return value;
}

/** Validates the optional adb host: a bounded host or IP, never blank. */
function requireDeviceHost(value) {
    if (typeof value !== "string" || !DEVICE_HOST_PATTERN.test(value)) {
        throw typedError("INVALID_COMMAND", "host must be a host or IP address");
    }
    return value;
}

/** Validates an adb-shell command: 1..2000 chars and no NUL. */
function requireDeviceCommand(value) {
    const text = requireString(value, "cmd", MAX_DEVICE_CMD_CHARS);
    if (text.includes("\0")) {
        throw typedError("INVALID_COMMAND", "cmd must not contain NUL");
    }
    return text;
}

/** Validates the 6-digit Wireless debugging pairing code. */
function requireAdbPairingCode(value) {
    if (typeof value !== "string" || !DEVICE_ADB_CODE_PATTERN.test(value)) {
        throw typedError("INVALID_COMMAND", "code must be exactly 6 digits");
    }
    return value;
}

function normalizeSystemArgs(args) {
    rejectUnknownArgs(args, ["action", "value", "stream", "label"]);
    const action = typeof args.action === "string" ? args.action : "";
    if (!SYSTEM_ACTIONS.includes(action)) {
        throw typedError("INVALID_COMMAND", "system.action must be one of: " + SYSTEM_ACTIONS.join(", "));
    }
    const rawValue = args.value === undefined || args.value === null ? null : String(args.value);
    const rawStream = args.stream === undefined || args.stream === null ? null : String(args.stream);
    const rawLabel = args.label === undefined || args.label === null ? null : String(args.label).trim();

    if (rawLabel !== null && action !== "alarm" && action !== "timer") {
        throw typedError("INVALID_COMMAND", "label is only allowed for system alarm or timer");
    }
    if (rawLabel !== null && (rawLabel.length === 0 || rawLabel.length > MAX_SYSTEM_LABEL_CHARS)) {
        throw typedError("INVALID_COMMAND", `label must be 1..${MAX_SYSTEM_LABEL_CHARS} chars`);
    }
    if (rawStream !== null && action !== "volume") {
        throw typedError("INVALID_COMMAND", "stream is only allowed for system volume");
    }

    switch (action) {
        case "state":
            if (rawValue !== null) throw typedError("INVALID_COMMAND", "system state takes no value");
            return { action };
        case "torch":
            if (!SYSTEM_TORCH_VALUES.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", "torch value must be on, off or toggle");
            }
            return { action, value: rawValue };
        case "volume": {
            if (!SYSTEM_VOLUME_STREAMS.includes(rawStream)) {
                throw typedError("INVALID_COMMAND", "volume stream must be one of: " + SYSTEM_VOLUME_STREAMS.join(", "));
            }
            const isPercent = typeof rawValue === "string" && /^\d{1,3}$/.test(rawValue) &&
                Number(rawValue) >= 0 && Number(rawValue) <= 100;
            if (!isPercent && !SYSTEM_VOLUME_KEYWORDS.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", "volume value must be 0..100, up, down, mute or unmute");
            }
            return { action, stream: rawStream, value: isPercent ? String(Number(rawValue)) : rawValue };
        }
        case "ringer":
            if (!SYSTEM_RINGER_VALUES.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", "ringer value must be normal, vibrate or silent");
            }
            return { action, value: rawValue };
        case "media":
            if (!SYSTEM_MEDIA_VALUES.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", "media value must be one of: " + SYSTEM_MEDIA_VALUES.join(", "));
            }
            return { action, value: rawValue };
        case "open-url":
            if (
                typeof rawValue !== "string" ||
                rawValue.length === 0 ||
                rawValue.length > MAX_SYSTEM_URL_CHARS ||
                /[\s\x00-\x1f\x7f]/.test(rawValue) ||
                !SYSTEM_URL_PATTERN.test(rawValue)
            ) {
                throw typedError("INVALID_COMMAND", "open-url requires a safe https, http, geo or mailto URL");
            }
            return { action, value: rawValue };
        case "alarm": {
            if (typeof rawValue !== "string" || !SYSTEM_ALARM_PATTERN.test(rawValue)) {
                throw typedError("INVALID_COMMAND", "alarm value must be HH:MM (00:00..23:59)");
            }
            const out = { action, value: rawValue };
            if (rawLabel) out.label = rawLabel;
            return out;
        }
        case "timer": {
            if (typeof rawValue !== "string" || !/^\d{1,6}$/.test(rawValue)) {
                throw typedError("INVALID_COMMAND", "timer value must be integer seconds (1..86400)");
            }
            const sec = Number(rawValue);
            if (!Number.isInteger(sec) || sec < MIN_SYSTEM_TIMER_SECONDS || sec > MAX_SYSTEM_TIMER_SECONDS) {
                throw typedError("INVALID_COMMAND", "timer value must be 1..86400 seconds");
            }
            const out = { action, value: String(sec) };
            if (rawLabel) out.label = rawLabel;
            return out;
        }
        case "wifi":
        case "bluetooth":
        case "power-saver":
        case "rotation":
            if (!SYSTEM_TOGGLE_VALUES.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", `${action} value must be on or off`);
            }
            return { action, value: rawValue };
        case "dark-mode":
            if (!SYSTEM_DARK_MODE_VALUES.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", "dark-mode value must be on, off or auto");
            }
            return { action, value: rawValue };
        case "dnd":
            if (!SYSTEM_DND_VALUES.includes(rawValue)) {
                throw typedError("INVALID_COMMAND", "dnd value must be on, off, priority or alarms");
            }
            return { action, value: rawValue };
        case "brightness": {
            const isPercent = typeof rawValue === "string" && /^\d{1,3}$/.test(rawValue) &&
                Number(rawValue) >= 0 && Number(rawValue) <= 100;
            if (rawValue !== "auto" && !isPercent) {
                throw typedError("INVALID_COMMAND", "brightness value must be 0..100 or auto");
            }
            return { action, value: isPercent ? String(Number(rawValue)) : "auto" };
        }
        default:
            throw typedError("INVALID_COMMAND", "unsupported system action");
    }
}

/** Validates one command type and returns the normalized args. */
export function normalizeCommandArgs(type, rawArgs) {
    if (!COMMAND_TYPES.includes(type)) {
        throw typedError("INVALID_COMMAND", "type must be one of: " + COMMAND_TYPES.join(", "));
    }
    const args = rawArgs === undefined || rawArgs === null ? {} : rawArgs;
    if (!isPlainObject(args)) {
        throw typedError("INVALID_COMMAND", "args must be a JSON object");
    }

    switch (type) {
        case "screen":
        case "status":
            rejectUnknownArgs(args, []);
            return {};
        case "tap":
        case "long_press":
            return normalizeTarget(args);
        case "type": {
            rejectUnknownArgs(args, ["text", "submit"]);
            const text = requireString(args.text, "text", MAX_TEXT_CHARS);
            if (args.submit !== undefined && typeof args.submit !== "boolean") {
                throw typedError("INVALID_COMMAND", "submit must be a boolean");
            }
            const normalized = { text };
            if (args.submit === true) normalized.submit = true;
            return normalized;
        }
        case "scroll":
            rejectUnknownArgs(args, ["direction"]);
            if (!SCROLL_DIRECTIONS.includes(args.direction)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "direction must be one of: " + SCROLL_DIRECTIONS.join(", "),
                );
            }
            return { direction: args.direction };
        case "global":
            rejectUnknownArgs(args, ["action"]);
            if (!GLOBAL_ACTIONS.includes(args.action)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "action must be one of: " + GLOBAL_ACTIONS.join(", "),
                );
            }
            return { action: args.action };
        case "open":
            rejectUnknownArgs(args, ["app"]);
            return { app: requireString(args.app, "app", MAX_APP_CHARS) };
        case "settings": {
            // A fixed allowlist: the PC names a screen key, never an action,
            // extras or a free-form intent (phone-dashboard T7).
            rejectUnknownArgs(args, ["screen", "package"]);
            if (args.screen === SETTINGS_APP_SCREEN) {
                if (!isValidPackageName(args.package)) {
                    throw typedError("INVALID_COMMAND", "package must be a valid package name");
                }
                if (args.package.length > MAX_APP_CHARS) {
                    throw typedError(
                        "INVALID_COMMAND",
                        `package exceeds ${MAX_APP_CHARS} characters`,
                    );
                }
                return { screen: SETTINGS_APP_SCREEN, package: args.package };
            }
            if (!SETTINGS_SCREENS.includes(args.screen)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "screen must be one of: " + SETTINGS_SCREENS.join(", ") + ", " + SETTINGS_APP_SCREEN,
                );
            }
            if (args.package !== undefined) {
                throw typedError("INVALID_COMMAND", "package is only allowed with screen app");
            }
            return { screen: args.screen };
        }
        case "shell":
            // A typed command surface, not a free-form shell (phone-shell T4).
            return normalizeShellArgs(args);
        case "system":
            return normalizeSystemArgs(args);
        case "reply": {
            // alert-actions T1: answer a captured conversation through its
            // quick-reply action. The conversation key is the Android
            // `inboxConversationKey` (`app|conversation`); `alertId` is an
            // optional hint for the original notification.
            rejectUnknownArgs(args, ["conversationKey", "text", "alertId"]);
            const conversationKey = requireString(
                args.conversationKey,
                "conversationKey",
                MAX_REPLY_KEY_CHARS,
            );
            const text = requireString(args.text, "text", MAX_TEXT_CHARS);
            const normalized = { conversationKey, text };
            if (args.alertId !== undefined) {
                normalized.alertId = requireString(
                    args.alertId,
                    "alertId",
                    MAX_REPLY_ALERT_ID_CHARS,
                );
            }
            return normalized;
        }
        case "open-alert": {
            // alert-actions T1: open the original message (cached content
            // intent) or its app. At least one identifier is required.
            rejectUnknownArgs(args, ["conversationKey", "alertId"]);
            const conversationKey = args.conversationKey === undefined
                ? null
                : requireString(args.conversationKey, "conversationKey", MAX_REPLY_KEY_CHARS);
            const alertId = args.alertId === undefined
                ? null
                : requireString(args.alertId, "alertId", MAX_REPLY_ALERT_ID_CHARS);
            if (conversationKey === null && alertId === null) {
                throw typedError(
                    "INVALID_COMMAND",
                    "conversationKey or alertId is required",
                );
            }
            const normalized = {};
            if (conversationKey !== null) normalized.conversationKey = conversationKey;
            if (alertId !== null) normalized.alertId = alertId;
            return normalized;
        }
        case "message": {
            // agent-direct-actions T4: send text to a recipient the phone
            // resolves with its contact matcher. `to` is the name as the owner
            // said it, not a conversation key.
            rejectUnknownArgs(args, ["app", "to", "text"]);
            if (!MESSAGE_APPS.includes(args.app)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "app must be one of: " + MESSAGE_APPS.join(", "),
                );
            }
            return {
                app: args.app,
                to: requireString(args.to, "to", MAX_MESSAGE_TO_CHARS),
                text: requireString(args.text, "text", MAX_TEXT_CHARS),
            };
        }
        case "contacts": {
            // agent-direct-actions T4: read-only lookup used only to
            // disambiguate a recipient.
            rejectUnknownArgs(args, ["query", "limit"]);
            const query = requireString(args.query, "query", MAX_CONTACTS_QUERY_CHARS);
            if (args.limit === undefined) {
                return { query, limit: DEFAULT_CONTACTS_LIMIT };
            }
            if (
                !Number.isInteger(args.limit) ||
                args.limit < MIN_CONTACTS_LIMIT ||
                args.limit > MAX_CONTACTS_LIMIT
            ) {
                throw typedError(
                    "INVALID_COMMAND",
                    `limit must be an integer between ${MIN_CONTACTS_LIMIT} and ${MAX_CONTACTS_LIMIT}`,
                );
            }
            return { query, limit: args.limit };
        }
        case "guardian": {
            // Guardian: the phone keeps a persisted watch list and re-applies
            // levels. `list` and `run` are plain; `add` needs a package and a
            // level, `remove` needs only the package.
            rejectUnknownArgs(args, ["action", "package", "level"]);
            if (!GUARDIAN_ACTIONS.includes(args.action)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "action must be one of: " + GUARDIAN_ACTIONS.join(", "),
                );
            }
            if (args.action === "list" || args.action === "run") {
                if (args.package !== undefined || args.level !== undefined) {
                    throw typedError(
                        "INVALID_COMMAND",
                        `package and level are not allowed with ${args.action}`,
                    );
                }
                return { action: args.action };
            }
            if (!isValidPackageName(args.package)) {
                throw typedError("INVALID_COMMAND", "package must be a valid package name");
            }
            if (args.package.length > MAX_APP_CHARS) {
                throw typedError("INVALID_COMMAND", `package exceeds ${MAX_APP_CHARS} characters`);
            }
            if (args.action === "remove") {
                if (args.level !== undefined) {
                    throw typedError("INVALID_COMMAND", "level is not allowed with remove");
                }
                return { action: "remove", package: args.package };
            }
            if (!GUARDIAN_LEVELS.includes(args.level)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "level must be one of: " + GUARDIAN_LEVELS.join(", "),
                );
            }
            return { action: "add", package: args.package, level: args.level };
        }
        case "devices": {
            // lan-devices T4 + home-control T3/T9: `list`/`scan` read the
            // Wi-Fi; `pair`, `pin`, `do`, `care`, `explain`, `apply`, `revert`
            // and the `adb-*` actions act on one device named by id; `set`
            // only labels it. The surface is closed: each action accepts
            // exactly its own keys.
            rejectUnknownArgs(args, [
                "action", "id", "pin", "do", "room", "nickname",
                "op", "key", "host", "port", "code", "cmd", "sensor",
            ]);
            if (!DEVICE_ACTIONS.includes(args.action)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "action must be one of: " + DEVICE_ACTIONS.join(", "),
                );
            }
            if (args.action === "list" || args.action === "scan") {
                rejectUnknownArgs(args, ["action"]);
                return { action: args.action };
            }
            const id = requireString(args.id, "id", MAX_DEVICE_ID_CHARS);
            switch (args.action) {
                case "get": {
                    // Xiaomi sensors (T5): read one device, optionally one
                    // sensor key. Read-only, so no value and no other keys.
                    rejectUnknownArgs(args, ["action", "id", "sensor"]);
                    const normalized = { action: "get", id };
                    if (args.sensor !== undefined) {
                        if (
                            typeof args.sensor !== "string" ||
                            !DEVICE_SENSOR_PATTERN.test(args.sensor)
                        ) {
                            throw typedError(
                                "INVALID_COMMAND",
                                "sensor must be 2 to 40 chars of letters, digits, dot, dash or underscore",
                            );
                        }
                        normalized.sensor = args.sensor;
                    }
                    return normalized;
                }
                case "pair":
                    rejectUnknownArgs(args, ["action", "id"]);
                    return { action: "pair", id };
                case "pin":
                    rejectUnknownArgs(args, ["action", "id", "pin"]);
                    if (typeof args.pin !== "string" || !DEVICE_PIN_PATTERN.test(args.pin)) {
                        throw typedError("INVALID_COMMAND", "pin must be 4 to 8 hex digits");
                    }
                    return { action: "pin", id, pin: args.pin };
                case "do":
                    rejectUnknownArgs(args, ["action", "id", "do"]);
                    return { action: "do", id, do: normalizeDeviceDo(args.do) };
                case "set": {
                    rejectUnknownArgs(args, ["action", "id", "room", "nickname"]);
                    if (args.room === undefined && args.nickname === undefined) {
                        throw typedError("INVALID_COMMAND", "room or nickname is required");
                    }
                    const normalized = { action: "set", id };
                    if (args.room !== undefined) {
                        normalized.room = requireString(args.room, "room", MAX_DEVICE_LABEL_CHARS);
                    }
                    if (args.nickname !== undefined) {
                        normalized.nickname = requireString(
                            args.nickname,
                            "nickname",
                            MAX_DEVICE_LABEL_CHARS,
                        );
                    }
                    return normalized;
                }
                case "care":
                    rejectUnknownArgs(args, ["action", "id", "op"]);
                    if (!DEVICE_CARE_OPS.includes(args.op)) {
                        throw typedError(
                            "INVALID_COMMAND",
                            "op must be one of: " + DEVICE_CARE_OPS.join(", "),
                        );
                    }
                    return { action: "care", id, op: args.op };
                case "explain":
                case "apply":
                case "revert":
                    rejectUnknownArgs(args, ["action", "id", "key"]);
                    return { action: args.action, id, key: requireDeviceKey(args.key) };
                case "adb-pair": {
                    rejectUnknownArgs(args, ["action", "id", "host", "port", "code"]);
                    const normalized = { action: "adb-pair", id };
                    if (args.host !== undefined) normalized.host = requireDeviceHost(args.host);
                    normalized.port = requireDevicePort(args.port);
                    normalized.code = requireAdbPairingCode(args.code);
                    return normalized;
                }
                case "adb-connect": {
                    rejectUnknownArgs(args, ["action", "id", "port"]);
                    const normalized = { action: "adb-connect", id };
                    if (args.port !== undefined) normalized.port = requireDevicePort(args.port);
                    return normalized;
                }
                case "adb-shell":
                    rejectUnknownArgs(args, ["action", "id", "cmd"]);
                    return { action: "adb-shell", id, cmd: requireDeviceCommand(args.cmd) };
                default:
                    throw typedError("INVALID_COMMAND", "unknown devices action");
            }
        }
        case "media": {
            // Presentations F1: listing reads the phone's images and pulling
            // uploads the chosen ones. Neither changes the phone, so the risk
            // classifier keeps them free; the ids are MediaStore ids.
            if (!MEDIA_ACTIONS.includes(args.action)) {
                throw typedError(
                    "INVALID_COMMAND",
                    "action must be one of: " + MEDIA_ACTIONS.join(", "),
                );
            }
            if (args.action === "list") {
                rejectUnknownArgs(args, ["action", "app", "since", "limit"]);
                const app = args.app === undefined ? "all" : args.app;
                if (!MEDIA_FILTERS.includes(app)) {
                    throw typedError(
                        "INVALID_COMMAND",
                        "app must be one of: " + MEDIA_FILTERS.join(", "),
                    );
                }
                const normalized = { action: "list", app };
                if (args.since !== undefined) {
                    if (
                        !Number.isInteger(args.since) || args.since < 1 ||
                        args.since > MAX_MEDIA_SINCE_MINUTES
                    ) {
                        throw typedError(
                            "INVALID_COMMAND",
                            `since must be an integer between 1 and ${MAX_MEDIA_SINCE_MINUTES} minutes`,
                        );
                    }
                    normalized.since = args.since;
                }
                const limit = args.limit === undefined
                    ? DEFAULT_MEDIA_LIST_LIMIT
                    : args.limit;
                if (
                    !Number.isInteger(limit) || limit < 1 ||
                    limit > MAX_MEDIA_LIST_LIMIT
                ) {
                    throw typedError(
                        "INVALID_COMMAND",
                        `limit must be an integer between 1 and ${MAX_MEDIA_LIST_LIMIT}`,
                    );
                }
                normalized.limit = limit;
                return normalized;
            }
            rejectUnknownArgs(args, ["action", "ids"]);
            if (
                !Array.isArray(args.ids) || args.ids.length < 1 ||
                args.ids.length > MAX_MEDIA_PULL_IDS
            ) {
                throw typedError(
                    "INVALID_COMMAND",
                    `ids must be an array of 1 to ${MAX_MEDIA_PULL_IDS} image ids`,
                );
            }
            const ids = [];
            for (const id of args.ids) {
                if (typeof id !== "string" || !MEDIA_ID_PATTERN.test(id)) {
                    throw typedError("INVALID_COMMAND", "each id must be a MediaStore id");
                }
                if (!ids.includes(id)) ids.push(id);
            }
            return { action: "pull", ids };
        }
        case "wait":
            rejectUnknownArgs(args, ["ms"]);
            if (!Number.isInteger(args.ms) || args.ms < 0 || args.ms > MAX_WAIT_MS) {
                throw typedError("INVALID_COMMAND", `ms must be an integer between 0 and ${MAX_WAIT_MS}`);
            }
            return { ms: args.ms };
        default:
            throw typedError("INVALID_COMMAND", "unknown command type");
    }
}

/**
 * Whether a running owner turn already consents to this gated command
 * (alert-actions T1).
 *
 * The owner wrote the turn, so every gated category is covered inside it
 * EXCEPT money: payments, transfers and banking conversions keep their
 * notification and stay for an explicit decision. A verdict may also opt out
 * explicitly (`neverAutoApprove`, e.g. `devices adb-shell`): an owner turn is
 * not enough consent for it. Outside an owner turn nothing changes; every
 * category keeps its normal gate.
 *
 * @param {{ gated: boolean, category?: string, neverAutoApprove?: boolean }} verdict
 * @returns {boolean}
 */
function ownerTurnApproves(verdict) {
    if (!verdict || verdict.gated !== true) return false;
    if (verdict.neverAutoApprove === true) return false;
    return verdict.category !== "money";
}

/**
 * @param {{
 *   dataDir: string,
 *   now?: (() => Date | number | string) | Date | number | string,
 *   maxStatusBytes?: number,
 *   maxResultBytes?: number,
 *   historyIntervalMs?: number,
 *   historyTtlMs?: number,
 *   historyLimit?: number,
 *   commandTtlMs?: number,
 *   maxFinished?: number,
 *   onlineWindowMs?: number,
 *   approvalStore?: ReturnType<import("./phone-approval-store.mjs").createPhoneApprovalStore> | null,
 *   bypassApprovals?: boolean,
 *   log?: { warn?: Function, info?: Function },
 * }} options
 */
export function createPhoneStore({
    dataDir,
    now = () => new Date(),
    maxStatusBytes = DEFAULT_MAX_STATUS_BYTES,
    maxResultBytes = DEFAULT_MAX_RESULT_BYTES,
    historyIntervalMs = DEFAULT_HISTORY_INTERVAL_MS,
    historyTtlMs = DEFAULT_HISTORY_TTL_MS,
    historyLimit = DEFAULT_HISTORY_LIMIT,
    commandTtlMs = DEFAULT_COMMAND_TTL_MS,
    maxFinished = DEFAULT_MAX_FINISHED_COMMANDS,
    onlineWindowMs = DEFAULT_ONLINE_WINDOW_MS,
    approvalStore = null,
    bypassApprovals = false,
    log = console,
} = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new Error("dataDir is required");
    }

    // Tests may bypass the gate explicitly. There is no runtime auto-approve:
    // index.mjs always wires an approval store and never sets this option.
    const approvalsEnabled = Boolean(approvalStore) && bypassApprovals !== true;

    const statusFile = join(dataDir, STATUS_FILE);

    /** @type {object | null} the phone snapshot plus server-side receivedAt */
    let latest = null;
    /** @type {object[]} oldest first, sampled */
    let history = [];
    /** ISO timestamp of the last status or command poll, or null */
    let lastSeenAt = null;

    /** @type {object[]} insertion order: oldest first */
    const commands = [];

    /**
     * Owner bubble turn that created each command, for the approvals the phone
     * detects later. Memory-only like the queue itself: a stale command is
     * worthless after 60 s and the approvals it may create are created while
     * the command is still alive.
     * @type {Map<string, string>}
     */
    const ownerTurns = new Map();

    let tempCounter = 0;

    const listeners = new Set();

    function nowIso() {
        return toIso(typeof now === "function" ? now() : now, new Date().toISOString());
    }

    function nowMs() {
        return Date.parse(nowIso());
    }

    function atomicWrite(filePath, payload) {
        mkdirSync(dataDir, { recursive: true });
        tempCounter += 1;
        const tempPath = `${filePath}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, payload, "utf8");
        try {
            renameWithRetry(tempPath, filePath);
        } catch (err) {
            try {
                unlinkSync(tempPath);
            } catch {
                // The rename already failed; a missing temp file is fine.
            }
            throw err;
        }
    }

    function persistStatus() {
        atomicWrite(
            statusFile,
            JSON.stringify({ version: 1, latest, history }, null, 2) + "\n",
        );
    }

    function readJsonFile(filePath) {
        let raw;
        try {
            raw = readFileSync(filePath, "utf8");
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.(`[phone] no se pudo leer ${filePath}: ${err.message}`);
            }
            return null;
        }
        try {
            return JSON.parse(raw);
        } catch {
            log?.warn?.(`[phone] archivo corrupto, se ignora: ${filePath}`);
            return null;
        }
    }

    function isValidSample(candidate) {
        if (!isPlainObject(candidate)) return false;
        if (!Number.isFinite(Date.parse(String(candidate.receivedAt ?? "")))) return false;
        return serializedBytes(candidate) <= maxStatusBytes;
    }

    function pruneHistory(referenceMs) {
        const cutoff = referenceMs - historyTtlMs;
        while (history.length > 0 && Date.parse(history[0].receivedAt) < cutoff) {
            history.shift();
        }
        while (history.length > historyLimit) {
            history.shift();
        }
    }

    function load() {
        const parsed = readJsonFile(statusFile);
        if (!parsed) return;

        if (isValidSample(parsed.latest)) {
            latest = parsed.latest;
        }
        if (Array.isArray(parsed.history)) {
            history = parsed.history.filter(isValidSample);
        }
        pruneHistory(nowMs());
        // A snapshot received a minute ago still means the phone is online;
        // without this a restart would report "offline" until the next report.
        if (latest) lastSeenAt = latest.receivedAt;
    }

    function notify() {
        for (const listener of [...listeners]) {
            try {
                listener();
            } catch {
                // One broken waiter must never break the queue for the others.
            }
        }
    }

    /**
     * Registers a callback fired after every queue change. Returns an
     * unsubscribe function; safe to call more than once.
     */
    function subscribe(listener) {
        if (typeof listener !== "function") return () => {};
        listeners.add(listener);
        return () => {
            listeners.delete(listener);
        };
    }

    /**
     * Stores the phone status snapshot as-is plus a server-side receivedAt.
     * The latest entry is always replaced; history is sampled.
     */
    function recordStatus(snapshot) {
        if (!isPlainObject(snapshot)) {
            throw typedError("INVALID_STATUS", "status must be a JSON object");
        }
        if (serializedBytes(snapshot) > maxStatusBytes) {
            throw typedError("TOO_LARGE", `status exceeds ${maxStatusBytes} bytes`);
        }

        const receivedAt = nowIso();
        const sample = { ...snapshot, receivedAt };
        if (serializedBytes(sample) > maxStatusBytes) {
            throw typedError("TOO_LARGE", `status exceeds ${maxStatusBytes} bytes`);
        }
        latest = sample;
        lastSeenAt = receivedAt;

        const last = history[history.length - 1];
        const lastMs = last ? Date.parse(last.receivedAt) : Number.NaN;
        if (!Number.isFinite(lastMs) || Date.parse(receivedAt) - lastMs >= historyIntervalMs) {
            history.push(sample);
        }
        pruneHistory(Date.parse(receivedAt));

        persistStatus();
        return clone(sample);
    }

    /** Marks the phone as seen by a command poll, without touching history. */
    function markSeen() {
        lastSeenAt = nowIso();
    }

    function getStatusInfo() {
        const reference = nowMs();
        const seenMs = lastSeenAt ? Date.parse(lastSeenAt) : Number.NaN;
        const online = Number.isFinite(seenMs) && reference - seenMs <= onlineWindowMs;
        return {
            latest: latest ? clone(latest) : null,
            history: history.map(clone),
            online,
            lastSeenAt,
        };
    }

    /** Foreground app from the latest phone snapshot, or null. */
    function latestForegroundApp() {
        const candidate = latest && typeof latest === "object" ? latest.foregroundApp : null;
        if (!candidate || typeof candidate !== "object") return null;
        const packageName = typeof candidate.packageName === "string" ? candidate.packageName : "";
        const label = typeof candidate.label === "string" ? candidate.label : "";
        if (!packageName && !label) return null;
        return { packageName, label };
    }

    /** Argument snapshot the approval needs to describe the gated action. */
    function approvalArgs(command) {
        return {
            type: command.type,
            args: { ...command.args },
        };
    }

    /**
     * Parks one command as `awaiting_approval` and creates its persisted
     * approval. Does not notify; the caller owns that after the transition.
     */
    function beginApproval(
        command,
        { reason, target = null, riskKind = null, requestedBy = "cli", ownerTurnId = null } = {},
    ) {
        const turnId = typeof ownerTurnId === "string" && ownerTurnId.trim().length > 0
            ? ownerTurnId.trim()
            : (ownerTurns.get(command.id) ?? null);
        const approval = approvalStore.createApproval({
            command: approvalArgs(command),
            reason,
            target,
            riskKind,
            foregroundApp: latestForegroundApp(),
            requestedBy,
            commandId: command.id,
            // The phone gets the turn provenance of a destructive approval of
            // an owner turn and checks that exact turn is still active before
            // voicing it (phone-dashboard, T4 + T6). Manual or PC-created
            // approvals carry null.
            ownerTurnId: turnId,
        });
        command.state = "awaiting_approval";
        command.deliveredAt = null;
        command.expiresAt = null;
        command.finishedAt = null;
        command.error = null;
        command.approvalId = approval.id;
        command.approvalExpiresAt = approval.expiresAt;
        command.approvalReason = approval.reason;
        command.approvalTarget = approval.target;
        return approval;
    }

    /** Adds the fields the phone verifies against an approved action. */
    function applyApproval(command, approval) {
        command.args = {
            ...command.args,
            approvalId: approval.id,
            approvedTarget: approval.target ?? null,
        };
        command.approvalId = approval.id;
        command.approvalExpiresAt = approval.expiresAt;
        command.approvalReason = approval.reason;
        command.approvalTarget = approval.target;
    }

    /** Rebuilds a queued command when the server restarted while waiting. */
    function rebuildCommandFromApproval(approval) {
        const createdAt = nowIso();
        const command = {
            id: `phc-${randomBytes(6).toString("hex")}`,
            type: approval.command.type,
            args: { ...approval.command.args },
            state: "pending",
            createdAt,
            expiresAt: new Date(Date.parse(createdAt) + commandTtlMs).toISOString(),
            deliveredAt: null,
            finishedAt: null,
            result: null,
            error: null,
        };
        applyApproval(command, approval);
        commands.push(command);
        pruneFinished();
        return command;
    }

    /** Requeues the in-memory command after an approval with a fresh TTL. */
    function requeueCommand(command, approval) {
        command.state = "pending";
        command.deliveredAt = null;
        command.finishedAt = null;
        command.result = null;
        command.error = null;
        command.expiresAt = new Date(nowMs() + commandTtlMs).toISOString();
        applyApproval(command, approval);
    }

    /** Expires approvals and fails their commands. Expiry never approves. */
    function syncExpiredApprovals() {
        if (!approvalStore) return false;
        const expired = approvalStore.expireStale();
        if (!Array.isArray(expired) || expired.length === 0) return false;
        let changed = false;
        for (const approval of expired) {
            const command = commands.find((candidate) => (
                candidate.id === approval.commandId || candidate.approvalId === approval.id
            ));
            if (!command || command.state !== "awaiting_approval") continue;
            command.state = "failed";
            command.error = APPROVAL_EXPIRED_CODE;
            command.result = null;
            command.finishedAt = nowIso();
            changed = true;
        }
        if (changed) notify();
        return changed;
    }

    /** Pending commands past their deadline become expired; nothing else does. */
    function expireStale(referenceMs = nowMs()) {
        syncExpiredApprovals();
        let changed = false;
        for (const command of commands) {
            if (command.state !== "pending") continue;
            if (Date.parse(command.expiresAt) > referenceMs) continue;
            command.state = "expired";
            changed = true;
        }
        if (changed) notify();
        return changed;
    }

    function pruneFinished() {
        let finished = commands.filter((command) => (
            command.state === "done" ||
            command.state === "failed" ||
            command.state === "expired"
        ));
        if (finished.length <= maxFinished) return;
        const excess = finished.length - maxFinished;
        const drop = new Set(finished.slice(0, excess));
        for (let index = commands.length - 1; index >= 0; index -= 1) {
            if (drop.has(commands[index])) {
                ownerTurns.delete(commands[index].id);
                commands.splice(index, 1);
            }
        }
    }

    function createCommand({ type, args, requestedBy = "cli", ownerTurnId = null } = {}) {
        if (typeof type !== "string" || type.length === 0) {
            throw typedError("INVALID_COMMAND", "type is required");
        }
        if (typeof requestedBy !== "string") {
            throw typedError("INVALID_COMMAND", "requestedBy must be a string");
        }
        // Server-side provenance only: the route resolves the per-turn secret
        // and passes the turn id here. `requestedBy` is display text and never
        // authorizes anything.
        const turnId = typeof ownerTurnId === "string" && ownerTurnId.trim().length > 0
            ? ownerTurnId.trim()
            : null;
        const normalizedArgs = normalizeCommandArgs(type, args);
        // A data wipe is destructive like any other delete: it is classified
        // and parked for the owner, never refused (owner correction, T6). The
        // phrase still decides which approval is created so the phone can word
        // it with what is lost.
        const requester = requestedBy.trim().length > 0 ? requestedBy.trim() : "cli";
        const foreground = latestForegroundApp();
        const verdict = approvalsEnabled
            ? classifyCommand(
                { type, args: normalizedArgs },
                { foregroundPackage: foreground ? foreground.packageName : null },
            )
            : { gated: false, reason: "free" };

        const createdAt = nowIso();
        const command = {
            id: `phc-${randomBytes(6).toString("hex")}`,
            type,
            args: normalizedArgs,
            state: "pending",
            createdAt,
            expiresAt: new Date(Date.parse(createdAt) + commandTtlMs).toISOString(),
            deliveredAt: null,
            finishedAt: null,
            result: null,
            error: null,
        };
        commands.push(command);
        if (turnId !== null) ownerTurns.set(command.id, turnId);
        if (verdict.gated) {
            const approval = beginApproval(command, {
                reason: verdict.reason,
                target: verdict.target ?? null,
                riskKind: verdict.riskKind ?? null,
                requestedBy: requester,
                ownerTurnId: turnId,
            });
            // The owner's own turn is the consent (alert-actions T1): every
            // gated category is auto-approved inside it EXCEPT money. Payments,
            // transfers and bank/wallet confirmations keep the notification and
            // wait for an explicit decision. A client field never grants any of
            // this: only the server-resolved running turn id does. Outside an
            // owner turn every category keeps its normal gate.
            //
            // The approval is marked approved before anyone can poll it, so no
            // card or notification is shown and the command is delivered on the
            // next poll carrying the same approvalId/approvedTarget a manual
            // approval produces.
            if (turnId !== null && ownerTurnApproves(verdict)) {
                const decided = approvalStore.decideApproval(approval.id, "approve", {
                    decidedBy: `owner-request:${turnId}`,
                });
                if (decided.ok) {
                    requeueCommand(command, decided.approval);
                    approvalStore.attachResultCommand(decided.approval.id, command.id);
                    // T18: the phone only honours an automatic grant when it
                    // matches a bubble turn this device started and is still
                    // running, so the delivered command carries the turn id and
                    // the category that justified it.
                    command.args.ownerTurnId = turnId;
                    command.args.approvalCategory = verdict.category;
                }
            }
        }
        pruneFinished();
        notify();
        return clone(command);
    }

    function getCommand(id) {
        expireStale();
        const command = commands.find((candidate) => candidate.id === id);
        return command ? clone(command) : null;
    }

    /** Newest first. */
    function listCommands({ limit = DEFAULT_COMMAND_LIST_LIMIT } = {}) {
        expireStale();
        const safeLimit = Number.isInteger(limit) && limit > 0
            ? Math.min(limit, MAX_COMMAND_LIST_LIMIT)
            : DEFAULT_COMMAND_LIST_LIMIT;
        return commands
            .map((command, index) => ({ command, index }))
            .sort((a, b) => {
                const delta = Date.parse(b.command.createdAt) - Date.parse(a.command.createdAt);
                return delta !== 0 ? delta : b.index - a.index;
            })
            .slice(0, safeLimit)
            .map(({ command }) => clone(command));
    }

    /**
     * Delivers the oldest pending command: returns it marked as delivered, or
     * null when nothing is waiting. Expired commands are never delivered.
     */
    function takeNext() {
        expireStale();
        const command = commands.find((candidate) => candidate.state === "pending");
        if (!command) {
            markSeen();
            return null;
        }
        command.state = "delivered";
        command.deliveredAt = nowIso();
        markSeen();
        notify();
        return clone(command);
    }

    /**
     * Records the phone's result for one command.
     *
     * @returns {{ ok: true, command: object } | { ok: false, reason: "not_found" | "finished" | "expired" }}
     */
    function finishCommand(id, { ok, result = null, error = null } = {}) {
        expireStale();
        const command = commands.find((candidate) => candidate.id === id);
        if (!command) return { ok: false, reason: "not_found" };
        if (command.state === "done" || command.state === "failed") {
            return { ok: false, reason: "finished" };
        }
        if (command.state === "expired") return { ok: false, reason: "expired" };
        if (typeof ok !== "boolean") {
            throw typedError("INVALID_RESULT", "ok must be a boolean");
        }

        let storedResult = null;
        if (result !== undefined && result !== null) {
            if (serializedBytes(result) > maxResultBytes) {
                throw typedError("TOO_LARGE", `result exceeds ${maxResultBytes} bytes`);
            }
            storedResult = result;
        }

        // The phone refused to tap a node it judged risky. Convert the refusal
        // into an approval for the same command instead of failing it: the
        // owner still decides, and the node text becomes the approved target.
        if (
            ok === false && approvalsEnabled && typeof error === "string" &&
            error.trim().toUpperCase() === APPROVAL_REQUIRED_CODE
        ) {
            if (command.state === "awaiting_approval") {
                return { ok: true, command: clone(command) };
            }
            const nodeText = storedResult && typeof storedResult === "object" &&
                typeof storedResult.nodeText === "string"
                ? clip(storedResult.nodeText.trim(), MAX_TARGET_TEXT_CHARS)
                : "";
            const fallbackTarget = command.args && typeof command.args === "object"
                ? (
                    typeof command.args.text === "string" ? command.args.text
                        : typeof command.args.id === "string" ? command.args.id
                            : Number.isInteger(command.args.x) && Number.isInteger(command.args.y)
                                ? `${command.args.x},${command.args.y}`
                                : null
                )
                : null;
            command.result = storedResult;
            const approvedTarget = nodeText.length > 0 ? nodeText : fallbackTarget;
            // The phone caught a data-wipe node the server could not see
            // (a tap by id or coordinates): keep the kind so the bubble words
            // it with what is lost (T6).
            beginApproval(command, {
                reason: RISK_REASONS.phoneDetected,
                target: approvedTarget,
                riskKind: isDataWipeText(approvedTarget) ? RISK_KINDS.dataWipe : null,
                requestedBy: "phone",
            });
            notify();
            return { ok: true, command: clone(command) };
        }

        let storedError = null;
        if (ok === false) {
            storedError = clip(
                typeof error === "string" && error.trim() ? error.trim() : "command failed",
                MAX_COMMAND_ERROR_CHARS,
            );
        } else if (error !== undefined && error !== null) {
            if (typeof error !== "string") {
                throw typedError("INVALID_RESULT", "error must be a string");
            }
        }

        command.state = ok ? "done" : "failed";
        command.result = storedResult;
        command.error = storedError;
        command.finishedAt = nowIso();
        pruneFinished();
        notify();
        return { ok: true, command: clone(command) };
    }

    /**
     * Applies the owner's decision to both the approval and the command.
     * Approve requeues the command (or rebuilds it after a restart); reject
     * fails it with APPROVAL_REJECTED. Expiry always wins.
     */
    function decideApproval(id, decision) {
        if (!approvalStore) return { ok: false, reason: "not_found" };
        syncExpiredApprovals();
        const outcome = approvalStore.decideApproval(id, decision);
        if (!outcome.ok) return outcome;

        const approval = outcome.approval;
        let command = commands.find((candidate) => (
            candidate.id === approval.commandId || candidate.approvalId === approval.id
        )) ?? null;

        if (approval.state === "approved") {
            if (!command) {
                command = rebuildCommandFromApproval(approval);
            } else {
                requeueCommand(command, approval);
            }
            approvalStore.attachResultCommand(approval.id, command.id);
        } else if (command && command.state === "awaiting_approval") {
            command.state = "failed";
            command.error = APPROVAL_REJECTED_CODE;
            command.result = null;
            command.finishedAt = nowIso();
        }

        notify();
        return {
            ok: true,
            approval: approvalStore.getApproval(approval.id) ?? approval,
            command: command ? clone(command) : null,
        };
    }

    function listApprovals(options = {}) {
        if (!approvalStore) return [];
        expireStale();
        return approvalStore.listApprovals(options);
    }

    function getApproval(id) {
        if (!approvalStore) return null;
        expireStale();
        return approvalStore.getApproval(id);
    }

    load();

    return {
        recordStatus,
        getStatusInfo,
        markSeen,
        createCommand,
        getCommand,
        listCommands,
        takeNext,
        finishCommand,
        subscribe,
        decideApproval,
        listApprovals,
        getApproval,
    };
}
