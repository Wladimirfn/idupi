// Engine A of the PC-assisted Xiaomi account link (odd/tasks/xiaomi-home.md, T9).
//
// The owner's verified run was the official extractor's password route: `p`,
// username, password, empty server (all regions). This module runs that exact
// program in a PRIVATE pseudo-terminal, answers its prompts from the server and
// parses the NAME/ID/MAC/IP/TOKEN/MODEL/BLE KEY blocks into the claim payload.
//
//   Xiaomi-cloud-tokens-extractor v1.5.1
//   https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor
//
// MIT License, Copyright (c) 2020 Piotr Machowski -- the full notice lives in
// idupi-server/docs/xiaomi-cloud.md.
//
// The PTY is the same helper the Terminales list uses (`idupi-screen pty`,
// lib/pty-manager.mjs) but on a PRIVATE manager: it is never handed to
// lib/pty-routes.mjs, so it never appears in the terminal list, and it keeps no
// scrollback (`ringBytes: 0`). A pipe adapter stands in on platforms without
// ConPTY.
//
// Nothing here persists a secret. The username and password travel from the
// caller's memory to the process stdin and nowhere else; the raw terminal text
// is parsed in memory and then dropped. Log lines carry states, region counts
// and device counts only -- never a credential, a token, a beaconkey or a MAC.

import { spawn, spawnSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import {
    existsSync,
    mkdirSync,
    readFileSync,
    renameSync,
    unlinkSync,
    writeFileSync,
} from "node:fs";
import { join } from "node:path";

import { guardChildStreams } from "./child-guards.mjs";
import { PtyManager } from "./pty-manager.mjs";
import { XIAOMI_REGIONS } from "./xiaomi-cloud.mjs";
import { createAnswerSlot } from "./xiaomi-link-engine.mjs";

export const EXTRACTOR_VERSION = "1.5.1";
export const EXTRACTOR_EXE_URL =
    "https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor/releases/download/v1.5.1/token_extractor.exe";
export const EXTRACTOR_EXE_SHA256 =
    "43079f88f7a7ad4937ae52b8bd234c93bfb256e4a777208f92df6c9048e7547b";
export const EXTRACTOR_SCRIPT_URL =
    "https://raw.githubusercontent.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor/v1.5.1/token_extractor.py";
// sha256 of the v1.5.1 token_extractor.py fetched once from EXTRACTOR_SCRIPT_URL.
// A script from anywhere else is refused exactly like a wrong exe.
export const EXTRACTOR_SCRIPT_SHA256 =
    "e4eb8220df0f68c945c21cde5dbc5a0a276e7a035857b568d9423788ef192a30";
export const EXTRACTOR_DIR = "xiaomi";
export const EXTRACTOR_EXE_NAME = "token_extractor.exe";
export const EXTRACTOR_SCRIPT_NAME = "token_extractor.py";

// What a ConPTY console sends on Enter, and what Python's `input()`/`getpass`
// accept on both a console and a pipe (universal newlines).
const ENTER = "\r";

const FIELD_NAMES = new Set(["NAME", "ID", "MAC", "IP", "TOKEN", "MODEL", "BLE KEY"]);
const HOME_HEADER = /Devices found for server "([^"]+)" @ home "([^"]+)":/;
const FINISH_PROMPT = /Press ENTER to finish/;
const TWO_FACTOR_PROMPT = /2FA Code:/;
const CAPTCHA_PROMPT = /Enter captcha as shown in the image|Captcha verification required/;
const LOGGED_IN = /Logged in\./;
const SELECT_SERVER = /Select server/;
const SERVER_RETRY = /(?:^|\n)\s*Server:\s*$/;
const INVALID_SERVER = /Invalid server provided/;
const LOGIN_FAILED =
    /(?:Invalid username\.|Invalid login or password\.|Unable to get service token\.|Unable to log in\.|Invalid captcha\.)/;
const REGION_LINE = /server\s+"?([A-Za-z0-9]{2})"?/;

/**
 * Removes ANSI/VT colour and cursor sequences and normalizes line endings.
 * The extractor colours every label through colorama, so matching a prompt
 * without this would fail on the escape bytes alone.
 */
export function stripAnsi(text) {
    return String(text ?? "")
        .replace(/\u001b\][^\u0007\u001b]*(?:\u0007|\u001b\\)/g, "")
        .replace(/\u001b\[[0-9;?]*[ -/]*[@-~]/g, "")
        .replace(/\u001b[@-Z\\-_]/g, "")
        .replace(/\u0008/g, "")
        .replace(/\r\n?/g, "\n");
}

/**
 * Parses the extractor's console output into claim devices. Same block format
 * the app's `XiaomiExtractorParser` reads: a `Devices found for server "x" @
 * home "y":` header, then `---------` delimited blocks. Unknown lines ignored.
 */
export function parseExtractorOutput(text) {
    const devices = [];
    let region = null;
    let home = null;
    let fields = new Map();

    const flush = () => {
        const did = (fields.get("ID") || "").trim();
        if (did) {
            devices.push({
                did,
                name: (fields.get("NAME") || "").trim(),
                model: (fields.get("MODEL") || "").trim(),
                mac: (fields.get("MAC") || "").trim(),
                ip: (fields.get("IP") || "").trim(),
                token: (fields.get("TOKEN") || "").trim(),
                beaconkey: (fields.get("BLE KEY") || "").trim() || null,
                home: home || "",
                region: region || "",
            });
        }
        fields = new Map();
    };

    for (const raw of stripAnsi(text).split("\n")) {
        const line = raw.trim();
        if (!line) continue;

        const header = HOME_HEADER.exec(line);
        if (header) {
            flush();
            region = header[1];
            home = header[2];
            continue;
        }

        if (line.length >= 3 && /^-+$/.test(line)) {
            flush();
            continue;
        }

        const colon = line.indexOf(":");
        if (colon <= 0 || colon > 20) continue;
        const name = line.slice(0, colon).trim().toUpperCase();
        if (!FIELD_NAMES.has(name)) continue;
        fields.set(name, line.slice(colon + 1).trim());
    }
    flush();

    const seen = new Set();
    return devices.filter((device) => {
        if (seen.has(device.did)) return false;
        seen.add(device.did);
        return true;
    });
}

/** A refused extraction: infrastructure, not a credential problem. */
export class ExtractorUnavailable extends Error {
    constructor(reason, message) {
        super(message);
        this.name = "ExtractorUnavailable";
        // The routes treat every reason the same: switch to engine B.
        this.code = "UNAVAILABLE";
        this.reason = reason;
    }
}

function sha256Hex(bytes) {
    return createHash("sha256").update(bytes).digest("hex");
}

/**
 * Writes `bytes` to a brand-new file inside `dir` and answers its path. The
 * name is random and the open is exclusive (`wx`), so nothing pre-created in
 * the data dir can be the target: the bytes written are exactly the bytes the
 * hash approved, and no other process shares the handle. Mode 0600 makes the
 * copy owner-only on POSIX; on Windows the flag alone is the exclusivity.
 */
function writeFreshCopy(dir, prefix, bytes, suffix = "") {
    mkdirSync(dir, { recursive: true });
    const copyPath = join(dir, `${prefix}-${randomBytes(8).toString("hex")}${suffix}`);
    // wx: fail if it already exists; the random name makes a collision mean an
    // attacker racing us, and the run simply refuses rather than reuse a file.
    writeFileSync(copyPath, bytes, { flag: "wx", mode: 0o600 });
    return copyPath;
}

/**
 * Copies the verified exe bytes to a fresh owner-only file inside the data dir
 * and answers `{path, remove}`. The copy closes the verify->spawn window: what
 * the child runs is the exact byte string the hash approved, and a rewrite of
 * the cache afterwards cannot change it.
 *
 * The copy keeps the `.exe` suffix: Windows `CreateProcess` appends `.exe` to
 * a name without an extension, so an extensionless copy would not launch.
 */
export function stageVerifiedExe({ dataDir, exePath, hash = sha256Hex } = {}) {
    const bytes = readFileSync(exePath);
    if (hash(bytes) !== EXTRACTOR_EXE_SHA256) {
        throw new ExtractorUnavailable("hash", "El extractor no coincide con la huella esperada; se descartó.");
    }
    const dir = join(dataDir, EXTRACTOR_DIR);
    const path = writeFreshCopy(dir, "run", bytes, ".exe");
    return {
        path,
        remove() {
            try {
                unlinkSync(path);
            } catch {
                /* already gone: the run is over either way */
            }
        },
    };
}

/**
 * Downloads the pinned Windows binary once into `<dataDir>/xiaomi/` and
 * verifies its sha256 before EVERY run; a mismatch deletes it and refuses.
 * Injectable `fetch`/`sha256` keep the tests off the network.
 */
export async function ensureExtractorExe({
    dataDir,
    fetch = globalThis.fetch,
    hash = sha256Hex,
    log = console,
} = {}) {
    const dir = join(dataDir, EXTRACTOR_DIR);
    const exePath = join(dir, EXTRACTOR_EXE_NAME);
    mkdirSync(dir, { recursive: true });

    if (!existsSync(exePath)) {
        if (typeof fetch !== "function") {
            throw new ExtractorUnavailable("download", "No se puede descargar el extractor.");
        }
        let bytes;
        try {
            const response = await fetch(EXTRACTOR_EXE_URL, { redirect: "follow" });
            if (!response || !response.ok) throw new Error("status");
            bytes = Buffer.from(await response.arrayBuffer());
        } catch {
            throw new ExtractorUnavailable("download", "No se pudo descargar el extractor.");
        }
        if (hash(bytes) !== EXTRACTOR_EXE_SHA256) {
            throw new ExtractorUnavailable("hash", "El extractor descargado no coincide con la huella esperada.");
        }
        const temp = exePath + ".part";
        writeFileSync(temp, bytes);
        renameSync(temp, exePath);
        log?.info?.("[xiaomi] extractor downloaded");
    }

    const digest = hash(readFileSync(exePath));
    if (digest !== EXTRACTOR_EXE_SHA256) {
        // Refuse and drop the poisoned artifact so the next attempt downloads
        // cleanly; it still has to pass this same check before any run.
        try {
            unlinkSync(exePath);
        } catch {
            /* locked: the refusal already stands */
        }
        throw new ExtractorUnavailable("hash", "El extractor no coincide con la huella esperada; se descartó.");
    }
    // The returned plan is what actually runs: never the mutable cache path.
    const staged = stageVerifiedExe({ dataDir, exePath, hash });
    return { kind: "exe", command: staged.path, args: [], cwd: dir, cleanup: staged.remove };
}

/**
 * Downloads and caches the v1.5.1 script; Python must already have its deps.
 * The pinned sha256 is verified before every run and a mismatch deletes the
 * file and refuses, exactly like the exe path: a script is executable code too.
 */
export async function ensureExtractorScript({
    dataDir,
    fetch = globalThis.fetch,
    hash = sha256Hex,
} = {}) {
    const dir = join(dataDir, EXTRACTOR_DIR);
    const scriptPath = join(dir, EXTRACTOR_SCRIPT_NAME);
    mkdirSync(dir, { recursive: true });

    const refuse = () => {
        try {
            unlinkSync(scriptPath);
        } catch {
            /* locked: the refusal already stands */
        }
        return new ExtractorUnavailable(
            "hash",
            "El extractor no coincide con la huella esperada; se descartó.",
        );
    };

    if (!existsSync(scriptPath)) {
        if (typeof fetch !== "function") {
            throw new ExtractorUnavailable("python", "No se puede descargar el extractor.");
        }
        let text;
        try {
            const response = await fetch(EXTRACTOR_SCRIPT_URL, { redirect: "follow" });
            if (!response || !response.ok) throw new Error("status");
            text = await response.text();
        } catch {
            throw new ExtractorUnavailable("python", "No se pudo descargar el extractor.");
        }
        if (hash(Buffer.from(text, "utf8")) !== EXTRACTOR_SCRIPT_SHA256) {
            throw new ExtractorUnavailable("hash", "El extractor descargado no coincide con la huella esperada.");
        }
        const temp = scriptPath + ".part";
        writeFileSync(temp, text, "utf8");
        renameSync(temp, scriptPath);
    }

    // Verify what will be handed to Python, every time, before it runs.
    if (hash(readFileSync(scriptPath)) !== EXTRACTOR_SCRIPT_SHA256) {
        throw refuse();
    }
    return { kind: "python", command: "python3", args: [scriptPath], cwd: dir };
}

/** True when `python3` can import the extractor's four dependencies. */
export function probePythonExtractor({ run = spawnSync } = {}) {
    try {
        const result = run(
            "python3",
            ["-c", "import requests, colorama, PIL, Crypto"],
            { stdio: "ignore", timeout: 15_000, windowsHide: true },
        );
        return Boolean(result && result.status === 0);
    } catch {
        return false;
    }
}

/**
 * Which extractor an OS can run, decided from the platform alone (plus the
 * Python probe off Windows). `null` means "use engine B".
 */
export function chooseExtractor({ platform = process.platform, probePython } = {}) {
    if (platform === "win32") return { kind: "exe" };
    const python = typeof probePython === "function" ? probePython : () => false;
    try {
        return python() ? { kind: "python" } : null;
    } catch {
        return null;
    }
}

/**
 * Feeds a stream of terminal text and resolves the first moment a predicate
 * matches. Matched text is consumed so a later wait never sees it again.
 */
class PromptDriver {
    constructor({ write }) {
        this.write = write;
        this.buffer = "";
        this.cursor = 0;
        this.pending = null;
        this.lineBuffer = "";
        this.lineHandlers = new Set();
        // Every credential handed to the child. A console echoes stdin, so the
        // text arrives again on stdout; it is stripped on the way in, never
        // stored, so the buffer the parser reads holds no password.
        this.secrets = new Set();
    }

    push(rawChunk) {
        const text = this.#scrub(stripAnsi(rawChunk));
        if (!text) return;
        this.buffer += text;
        this.lineBuffer += text;
        let newline;
        while ((newline = this.lineBuffer.indexOf("\n")) >= 0) {
            const line = this.lineBuffer.slice(0, newline);
            this.lineBuffer = this.lineBuffer.slice(newline + 1);
            for (const handler of this.lineHandlers) {
                try {
                    handler(line);
                } catch {
                    /* a line observer never breaks the drive */
                }
            }
        }
        this.#check();
    }

    /**
     * Masks a credential in incoming text. A console echoes what it was given
     * on stdin, so the echo arrives again on stdout. `#scrub` runs on every
     * chunk BEFORE it reaches the buffer the parser reads.
     *
     * Only the exact secret text is replaced, with `***`, on every line: the
     * text itself is never split or dropped, so a prompt that merely shares
     * letters with a credential (a one-letter password and "Captcha") survives
     * intact.
     */
    #scrub(text) {
        if (this.secrets.size === 0) return text;
        let scrubbed = text;
        for (const secret of this.secrets) {
            scrubbed = scrubbed.split(secret).join("***");
        }
        return scrubbed;
    }

    onLine(handler) {
        this.lineHandlers.add(handler);
        return () => this.lineHandlers.delete(handler);
    }

    get tail() {
        return this.buffer.slice(this.cursor);
    }

    /**
     * Waits until `predicate(tail)` returns `{kind, end?}`. `end` is the index
     * in the tail to consume; it defaults to the whole tail.
     */
    waitFor(predicate, { timeoutMs = 30_000, label = "prompt" } = {}) {
        return new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
                if (!this.pending) return;
                this.pending = null;
                reject(timeoutError(label));
            }, Math.max(1, timeoutMs));
            timer.unref?.();
            // Raw promise callbacks: #check and reset take the waiter away
            // first and then call these, so they must not look at `pending`.
            this.pending = { predicate, timer, settle: resolve, fail: reject };
            // The prompt may already be sitting in the buffer.
            queueMicrotask(() => this.#check());
        });
    }

    /** Drops everything buffered; a cancelled or finished run keeps nothing. */
    reset() {
        this.buffer = "";
        this.cursor = 0;
        this.lineBuffer = "";
        this.secrets.clear();
        this.lineHandlers.clear();
        // A waiter left hanging would never let start() return, so a cancel
        // settles it as a cancellation instead of dropping it.
        const waiter = this.pending;
        this.pending = null;
        if (waiter) {
            clearTimeout(waiter.timer);
            waiter.fail(cancelledError());
        }
    }

    /**
     * Remembers a credential so it is masked in every later chunk. Values
     * shorter than three characters are not registered: the extractor prints
     * the password through getpass, so it is never echoed, and matching a
     * one-letter value would chew ordinary text apart ("p" inside "Captcha").
     */
    scrub(secret) {
        const value = String(secret ?? "");
        if (value.length < 3) return;
        this.secrets.add(value);
        const replace = (text) => text.split(value).join("***");
        this.buffer = replace(this.buffer);
        this.lineBuffer = replace(this.lineBuffer);
        this.cursor = Math.min(this.cursor, this.buffer.length);
    }

    #check() {
        if (!this.pending) return;
        let hit = null;
        try {
            hit = this.pending.predicate(this.tail);
        } catch {
            hit = null;
        }
        if (!hit) return;
        const tail = this.tail;
        const end = Number.isInteger(hit.end) && hit.end >= 0 ? Math.min(hit.end, tail.length) : tail.length;
        this.cursor += end;
        const pending = this.pending;
        this.pending = null;
        clearTimeout(pending.timer);
        pending.settle(hit);
    }
}

function timeoutError(label) {
    const err = new Error(`La extracción se quedó esperando (${label}).`);
    err.code = "TIMEOUT";
    return err;
}

/** `idupi-screen pty` on Windows: a private manager, no ring, never listed. */
export function createConPtyFactory({ log = console } = {}) {
    const manager = new PtyManager({ ringBytes: 0, log });
    return async function spawnConPty({ command, args = [], cwd }) {
        const info = await manager.create({ shell: [command, ...args], cwd, cols: 120, rows: 40 });
        if (!info || !info.alive) {
            throw new ExtractorUnavailable("pty", info?.error || "El extractor no pudo arrancar.");
        }
        return {
            write: (data) => manager.write(info.id, data),
            kill: () => manager.kill(info.id),
            subscribe(onData, onExit) {
                return manager.subscribe(info.id, (buf) => onData(buf.toString("utf8")), onExit);
            },
        };
    };
}

/** Pipe adapter for platforms without the ConPTY helper. */
export function createPipeFactory({ spawn: spawnChild = spawn, log = console } = {}) {
    return async function spawnPipe({ command, args = [], cwd }) {
        const child = spawnChild(command, args, {
            cwd,
            stdio: ["pipe", "pipe", "pipe"],
            windowsHide: true,
        });
        guardChildStreams(child, "xiaomi-extractor", log);
        const exit = new Promise((resolve) => child.on("close", (code) => resolve(code)));
        return {
            write(data) {
                try {
                    child.stdin.write(data);
                    return true;
                } catch {
                    return false;
                }
            },
            async kill() {
                try {
                    child.kill();
                } catch {
                    /* already gone */
                }
                await exit;
            },
            subscribe(onData, onExit) {
                child.stdout.on("data", (buf) => onData(buf.toString("utf8")));
                child.stderr.on("data", (buf) => onData(buf.toString("utf8")));
                exit.then((code) => onExit(code));
                return () => {};
            },
        };
    };
}

/**
 * Engine A: drives the official extractor's password route and answers the
 * claim payload. Implements the same interface as the cloud engine:
 * `start({onEvent, signal})`, `submitCredentials`, `submitCode`,
 * `submitCaptcha`, `cancel`.
 *
 * @param {{
 *   dataDir: string,
 *   platform?: string,
 *   fetch?: typeof fetch,
 *   createPty?: (args: {command: string, args: string[], cwd: string}) => Promise<object>,
 *   probePython?: () => boolean,
 *   prepare?: (executor: object) => Promise<object>,
 *   fetchCaptchaImage?: (url: string) => Promise<Buffer|null>,
 *   log?: { info?: Function, warn?: Function },
 *   promptTimeoutMs?: number,
 *   credentialsTimeoutMs?: number,
 *   codeTimeoutMs?: number,
 *   captchaTimeoutMs?: number,
 *   scanTimeoutMs?: number,
 *   captchaUrl?: string,
 * }} [options]
 */
export function createExtractorEngine({
    dataDir,
    platform = process.platform,
    fetch = globalThis.fetch,
    createPty = platform === "win32" ? createConPtyFactory() : createPipeFactory(),
    probePython = () => probePythonExtractor(),
    prepare,
    fetchCaptchaImage,
    log = console,
    promptTimeoutMs = 20_000,
    credentialsTimeoutMs = 5 * 60_000,
    codeTimeoutMs = 5 * 60_000,
    captchaTimeoutMs = 5 * 60_000,
    scanTimeoutMs = 3 * 60_000,
    captchaUrl = "http://127.0.0.1:31415",
} = {}) {
    if (typeof dataDir !== "string" || !dataDir) {
        throw new Error("dataDir is required for the extractor engine");
    }

    const credentials = createAnswerSlot();
    const codes = createAnswerSlot();
    const captchas = createAnswerSlot();
    let session = null;
    let driver = null;
    let cancelled = false;
    let emitRegionProgress = () => {};
    // The staged run copy of the verified exe (C3): deleted when the run ends.
    let runCleanup = null;

    const getCaptchaBytes = fetchCaptchaImage || (async (url) => {
        try {
            const response = await fetch(url, { redirect: "manual" });
            if (!response || !response.ok) return null;
            const bytes = Buffer.from(await response.arrayBuffer());
            return bytes.length > 0 ? bytes.toString("base64") : null;
        } catch {
            return null;
        }
    });

    async function resolveExecutor() {
        const chosen = prepare
            ? { kind: "prepared" }
            : chooseExtractor({ platform, probePython });
        if (!chosen) {
            throw new ExtractorUnavailable("python", "Este equipo no puede ejecutar el extractor oficial.");
        }
        if (typeof prepare === "function") return prepare(chosen);
        return chosen.kind === "exe"
            ? ensureExtractorExe({ dataDir, fetch, log })
            : ensureExtractorScript({ dataDir, fetch });
    }

    function cleanup() {
        const current = session;
        session = null;
        credentials.clear();
        codes.clear();
        captchas.clear();
        try {
            driver?.reset();
        } catch {
            /* nothing buffered */
        }
        driver = null;
        const dropCopy = runCleanup;
        runCleanup = null;
        if (typeof dropCopy === "function") {
            try {
                dropCopy();
            } catch {
                /* the run is over: a locked copy is discarded next time */
            }
        }
        return current ? current.kill().catch(() => {}) : Promise.resolve();
    }

    async function cancel() {
        cancelled = true;
        await cleanup();
    }

    async function start({ onEvent = () => {}, signal } = {}) {
        cancelled = false;
        const abort = () => {
            cancel();
        };
        if (signal) {
            if (signal.aborted) {
                await cancel();
                const err = new Error("vinculación cancelada");
                err.code = "CANCELLED";
                throw err;
            }
            signal.addEventListener("abort", abort, { once: true });
        }

        try {
            const executor = await resolveExecutor();
            if (cancelled) throw cancelledError();
            // `ensureExtractorExe` already answers a staged run copy; a prepared
            // plan is used as handed over, and its `cleanup` runs with the run.
            if (typeof executor.cleanup === "function") runCleanup = executor.cleanup;
            const pty = await createPty({ command: executor.command, args: executor.args, cwd: executor.cwd });
            session = pty;
            if (cancelled) {
                await cleanup();
                throw cancelledError();
            }

            const stateDriver = new PromptDriver({ write: (data) => pty.write(data) });
            driver = stateDriver;
            pty.subscribe(
                (text) => stateDriver.push(text),
                (code) => {
                    if (!cancelled && code !== 0) log?.warn?.("[xiaomi] extractor exited early");
                },
            );

            const seenRegions = new Set();
            let scanning = false;
            stateDriver.onLine((line) => {
                if (!scanning) return;
                const match = REGION_LINE.exec(line);
                if (!match || !XIAOMI_REGIONS.includes(match[1])) return;
                seenRegions.add(match[1]);
                onEvent({
                    type: "progress",
                    regionsDone: seenRegions.size,
                    regionsTotal: XIAOMI_REGIONS.length,
                });
            });
            emitRegionProgress = (value) => {
                scanning = value;
            };

            await run(stateDriver, onEvent);
            await cleanup();
        } catch (error) {
            await cleanup();
            throw error;
        } finally {
            signal?.removeEventListener("abort", abort);
        }
    }

    async function run(stateDriver, onEvent) {
        // 1. "p/q: " -> password route.
        await stateDriver.waitFor((tail) => matchPrompt(tail, /p\/q:\s*$/), {
            timeoutMs: promptTimeoutMs,
            label: "p/q",
        });
        stateDriver.write(`p${ENTER}`);

        // 2. Username -> the phone's credentials.
        await stateDriver.waitFor((tail) => matchPrompt(tail, /Username/), {
            timeoutMs: promptTimeoutMs,
            label: "username prompt",
        });
        onEvent({ type: "state", state: "needs_credentials" });
        const pair = await credentials.take(credentialsTimeoutMs);
        if (cancelled) throw cancelledError();
        if (!pair) throw timeoutError("credentials");
        stateDriver.write(`${pair.username}${ENTER}`);
        stateDriver.scrub(pair.username);

        // 3. Password (getpass prints the label first, then reads).
        await stateDriver.waitFor((tail) => matchPrompt(tail, /Password/), {
            timeoutMs: promptTimeoutMs,
            label: "password prompt",
        });
        stateDriver.write(`${pair.password}${ENTER}`);
        stateDriver.scrub(pair.password);

        // 4. Login: 2FA, captcha, success or refusal.
        let stage = "login";
        for (;;) {
            if (cancelled) throw cancelledError();
            const budget = stage === "scan" ? scanTimeoutMs : codeTimeoutMs;
            const hit = await stateDriver.waitFor(
                (tail) => nextEvent(tail, stage),
                { timeoutMs: stage === "login" ? 120_000 : budget, label: stage },
            );

            if (hit.kind === "finish") {
                const devices = parseExtractorOutput(stateDriver.buffer);
                onEvent({
                    type: "progress",
                    regionsDone: XIAOMI_REGIONS.length,
                    regionsTotal: XIAOMI_REGIONS.length,
                });
                onEvent({ type: "devices", devices });
                stateDriver.write(ENTER);
                return;
            }
            if (hit.kind === "code") {
                onEvent({ type: "state", state: "needs_code" });
                const code = await codes.take(codeTimeoutMs);
                if (cancelled) throw cancelledError();
                if (!code) throw timeoutError("2FA");
                stateDriver.write(`${code}${ENTER}`);
                stateDriver.scrub(code);
                continue;
            }
            if (hit.kind === "captcha") {
                // The extractor serves the image on a loopback port while it
                // waits. Without bytes the owner cannot solve it, so engine A
                // declares itself unable and the routes switch to engine B.
                const bytes = await getCaptchaBytes(captchaUrl);
                if (!bytes) {
                    throw new ExtractorUnavailable("captcha", "El captcha del extractor no se pudo mostrar.");
                }
                onEvent({ type: "state", state: "needs_captcha", captchaImage: bytes });
                const answer = await captchas.take(captchaTimeoutMs);
                if (cancelled) throw cancelledError();
                if (!answer) throw timeoutError("captcha");
                stateDriver.write(`${answer}${ENTER}`);
                stateDriver.scrub(answer);
                continue;
            }
            if (hit.kind === "logged") {
                stage = "scan";
                emitRegionProgress(true);
                onEvent({ type: "state", state: "scanning" });
                onEvent({
                    type: "progress",
                    regionsDone: 0,
                    regionsTotal: XIAOMI_REGIONS.length,
                });
                continue;
            }
            if (hit.kind === "select") {
                // Empty line: every region, exactly the owner's run.
                stateDriver.write(ENTER);
                stage = "scan";
                continue;
            }
            if (hit.kind === "invalid-server") {
                // The retry prints "Server:"; answer it empty again.
                stateDriver.write(ENTER);
                continue;
            }
            if (hit.kind === "refused") {
                throw new Error("Xiaomi rechazó la cuenta o la clave.");
            }
            throw new Error("La extracción no pudo completarse.");
        }
    }

    return {
        method: "password",
        engine: "extractor",
        start,
        cancel,
        submitCredentials(value) {
            credentials.put(value);
        },
        submitCode(value) {
            codes.put(value);
        },
        submitCaptcha(value) {
            captchas.put(value);
        },
    };
}

function cancelledError() {
    const err = new Error("vinculación cancelada");
    err.code = "CANCELLED";
    return err;
}

function matchPrompt(tail, pattern) {
    const found = pattern.exec(tail);
    if (!found) return null;
    return { kind: "prompt", end: found.index + found[0].length };
}

/**
 * The last match of `pattern` in `tail`. The captcha banner ("Captcha
 * verification required.") and the actual prompt ("Enter captcha as shown in
 * the image:") both match the same pattern, and answering the banner would
 * leave the prompt to fire a second time.
 */
function lastMatch(tail, pattern) {
    const global = new RegExp(pattern.source, pattern.flags.includes("g") ? pattern.flags : pattern.flags + "g");
    let found = null;
    let hit;
    while ((hit = global.exec(tail)) !== null) found = hit;
    return found;
}

/**
 * The single predicate for the login/scan loop. Order matters: the finish
 * prompt also follows the server prompt, so it is tested first.
 */
function nextEvent(tail, stage) {
    if (stage === "scan") {
        // "Select server" must be answered BEFORE the finish prompt: the whole
        // scan output can land in one chunk, and the empty server line is what
        // starts it.
        const select = SELECT_SERVER.exec(tail);
        if (select) return { kind: "select", end: select.index + select[0].length };
        const retry = SERVER_RETRY.exec(tail);
        if (retry) return { kind: "invalid-server", end: retry.index + retry[0].length };
        const finish = FINISH_PROMPT.exec(tail);
        if (finish) return { kind: "finish", end: finish.index };
    }
    const twoFactor = TWO_FACTOR_PROMPT.exec(tail);
    if (twoFactor) return { kind: "code", end: twoFactor.index + twoFactor[0].length };
    const captcha = lastMatch(tail, CAPTCHA_PROMPT);
    if (captcha) return { kind: "captcha", end: captcha.index + captcha[0].length };
    const logged = LOGGED_IN.exec(tail);
    if (logged) return { kind: "logged", end: logged.index + logged[0].length };
    const invalidServer = INVALID_SERVER.exec(tail);
    if (invalidServer) return { kind: "invalid-server", end: invalidServer.index + invalidServer[0].length };
    if (LOGIN_FAILED.test(tail)) return { kind: "refused", end: tail.length };
    return null;
}
