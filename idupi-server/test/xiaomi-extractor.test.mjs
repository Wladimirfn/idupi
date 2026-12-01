// Tests for Engine A, the official-extractor driver (odd/tasks/xiaomi-home.md,
// T9, REVISION 2026-11-28 22:00).
//
// The owner's verified run was the password route: `p`, username, password,
// empty server. These tests drive that exact conversation against a FAKE PTY:
// no network, no real binary, no account. The sample output uses SYNTHETIC
// tokens and MACs.
//
// The fallback (engine A -> engine B) and the native password flow are pinned
// here too, because a captcha handoff and a hash refusal are the two seams
// where a credential could leak.
//
// Run (from repo root):
//   node --test idupi-server/test/xiaomi-extractor.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync, existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    EXTRACTOR_EXE_SHA256,
    EXTRACTOR_SCRIPT_SHA256,
    ExtractorUnavailable,
    chooseExtractor,
    createExtractorEngine,
    ensureExtractorExe,
    ensureExtractorScript,
    parseExtractorOutput,
    stripAnsi,
} from "../lib/xiaomi-extractor.mjs";
import {
    createAnswerSlot,
    createNativePasswordEngine,
    createPasswordEngineChain,
} from "../lib/xiaomi-link-engine.mjs";

// --- fixtures --------------------------------------------------------------

/**
 * The extractor's real block layout, with the labels coloured the way
 * colorama colours them (ESC[33m label ESC[0m value) and synthetic secrets.
 */
const SYNTHETIC_OUTPUT = [
    "",
    "  Xiaomi Cloud",
    "=================",
    "",
    "Logged in.",
    "",
    "\u001b[32mDevices found for server \"cn\" @ home \"123456\":\u001b[0m",
    "   \u001b[34m---------\u001b[0m",
    "   \u001b[33mNAME:     \u001b[0mPurificador del living",
    "   \u001b[33mID:       \u001b[0m111111111",
    "   \u001b[33mMAC:      \u001b[0mAA:BB:CC:00:00:01",
    "   \u001b[33mIP:       \u001b[0m192.168.1.31",
    "   \u001b[33mTOKEN:    \u001b[0m00001111222233334444555566667777",
    "   \u001b[33mMODEL:    \u001b[0mzhimi.airp.mb5",
    "   \u001b[34m---------\u001b[0m",
    "   \u001b[33mNAME:     \u001b[0mPesa del baño",
    "   \u001b[33mID:       \u001b[0mblt.3.1abcde",
    "   \u001b[33mBLE KEY:  \u001b[0m00112233445566778899aabbccddeeff",
    "   \u001b[33mMAC:      \u001b[0mAA:BB:CC:00:00:02",
    "   \u001b[33mMODEL:    \u001b[0mxmwl.scales.ms113",
    "   \u001b[34m---------\u001b[0m",
    "",
    "\u001b[32mDevices found for server \"de\" @ home \"777\":\u001b[0m",
    "   \u001b[34m---------\u001b[0m",
    "   \u001b[33mNAME:     \u001b[0mLámpara",
    "   \u001b[33mID:       \u001b[0m222222222",
    "   \u001b[33mMAC:      \u001b[0mAA:BB:CC:00:00:03",
    "   \u001b[33mIP:       \u001b[0m10.0.0.9",
    "   \u001b[33mTOKEN:    \u001b[0maaaabbbbccccddddeeeeffff00001111",
    "   \u001b[33mMODEL:    \u001b[0m yeelink.light.lamp4",
    "   \u001b[34m---------\u001b[0m",
    "",
    "Press ENTER to finish",
].join("\r\n");

const DEVICES = parseExtractorOutput(SYNTHETIC_OUTPUT);

/**
 * A fake PTY: records every write, and lets a test push output as if the child
 * printed it. `initial` is what the program prints on startup, delivered on
 * subscribe (before the driver writes anything), exactly like a real child.
 */
function makeFakePty({ onWrite, initial = "" } = {}) {
    const writes = [];
    let onData = () => {};
    const pty = {
        writes,
        written: () => writes.join(""),
        killedCalls: 0,
        emit(text) {
            onData(text);
        },
        async write(data) {
            writes.push(String(data));
            if (typeof onWrite === "function") onWrite(String(data), pty);
            return true;
        },
        async kill() {
            pty.killedCalls += 1;
        },
        subscribe(data, exit) {
            onData = data;
            pty.onExit = exit;
            if (initial) queueMicrotask(() => pty.emit(initial));
            return () => {};
        },
    };
    return pty;
}

const LOGIN_MENU =
    "\u001b[33m p\u001b[0m - using password\r\n" +
    "\u001b[33m q\u001b[0m - using QR code\r\n" +
    "p/q: ";

/**
 * The exact conversation of the owner's run, plus optional 2FA/captcha. The
 * program prints the menu, then answers each write with the next prompt:
 *   "plain"    p/q -> Username -> Password -> Logged in -> Select server ->
 *              devices -> Press ENTER to finish
 *   "2fa"      password answer -> 2FA Code -> code -> Logged in -> ...
 *   "captcha"  password answer -> captcha image -> code -> Logged in -> ...
 */
function conversationPty({ mode = "plain" } = {}) {
    let step = 0;
    const pty = makeFakePty({
        initial: LOGIN_MENU,
        onWrite(data, self) {
            const answer = data.trim();
            if (step >= 50) return; // finished: later writes print nothing new
            if (step === 0) {
                assert.equal(answer, "p", "the driver picks the password route");
                self.emit("Username \u001b[34m(email, phone number or user ID)\u001b[0m:\r\n");
                step = 1;
                return;
            }
            if (step === 1) {
                // A console echoes what it was given, including the username.
                self.emit(`${answer}\r\n`);
                self.emit("Password \u001b[34m(not displayed for privacy reasons)\u001b[0m:\r\n");
                step = 2;
                return;
            }
            if (step === 2) {
                // Real order: the 2FA / captcha challenge happens while logging
                // in, BEFORE "Logged in." and the server prompt.
                if (mode === "2fa") {
                    self.emit("Two factor authentication required, please provide the code from the email.\r\n\r\n2FA Code:\r\n");
                    step = 31;
                    return;
                }
                if (mode === "captcha") {
                    self.emit("\u001b[33mCaptcha verification required.\r\nImage URL: \u001b[34mhttp://127.0.0.1:31415\r\n\u001b[0mEnter captcha as shown in the image \u001b[34m(case-sensitive)\u001b[0m:\r\n");
                    step = 41;
                    return;
                }
                step = 50;
                emitLoggedInAndScan(self);
                return;
            }
            if (step === 31) {
                assert.equal(answer, "654321", "the 2FA code goes to stdin");
                step = 50;
                emitLoggedInAndScan(self);
                return;
            }
            if (step === 41) {
                assert.equal(answer, "aB3d", "the captcha answer goes to stdin");
                step = 50;
                emitLoggedInAndScan(self);
            }
        },
    });
    pty.conversationMode = mode;
    return pty;
}

function emitLoggedInAndScan(self) {
    // The ENTER that answers "Select server" (empty = every region) comes back
    // through onWrite, which is already past `step`, so it prints nothing more.
    self.emit("\r\n\u001b[32mLogging in...\r\n\r\n\u001b[32mLogged in.\r\n\r\n");
    self.emit("Select server \u001b[34m(one of: cn, de, us, ru, tw, sg, in, i2; Leave empty to check all available)\u001b[0m:\r\n");
    self.emit(SYNTHETIC_OUTPUT);
}

function makeEngine(pty, options = {}) {
    return createExtractorEngine({
        dataDir: options.dataDir || mkdtempSync(join(tmpdir(), "idupi-extractor-")),
        platform: "win32",
        createPty: async () => pty,
        prepare: async () => ({ kind: "exe", command: "C:\\fake\\token_extractor.exe", args: [], cwd: "C:\\fake" }),
        fetchCaptchaImage: options.fetchCaptchaImage || (async () => "iVBORw0KGgo="),
        log: options.log || { info() {}, warn() {} },
        promptTimeoutMs: 2000,
        credentialsTimeoutMs: 2000,
        codeTimeoutMs: 2000,
        captchaTimeoutMs: 2000,
        scanTimeoutMs: 4000,
    });
}

function collect() {
    const events = [];
    return {
        events,
        onEvent: (event) => events.push(event),
        states: () => events.filter((e) => e.type === "state").map((e) => e.state),
        devices: () => events.filter((e) => e.type === "devices").at(-1)?.devices ?? null,
        progress: () => events.filter((e) => e.type === "progress"),
    };
}

/** Drives `action` once the engine asks for the state it belongs to. */
function whenState(sink, name, action) {
    let fired = false;
    const timer = setInterval(() => {
        if (fired) return;
        if (sink.events.some((e) => e.type === "state" && e.state === name)) {
            fired = true;
            clearInterval(timer);
            action();
        }
    }, 1);
    return () => clearInterval(timer);
}

/**
 * Runs `engine.start` while answering the states named in `answers` as soon as
 * they appear (`{ credentials: fn, code: fn, captcha: fn }`).
 */
async function drive(engine, sink, answers = {}) {
    const stops = [];
    if (answers.credentials) stops.push(whenState(sink, "needs_credentials", answers.credentials));
    if (answers.code) stops.push(whenState(sink, "needs_code", answers.code));
    if (answers.captcha) stops.push(whenState(sink, "needs_captcha", answers.captcha));
    try {
        await engine.start({ onEvent: sink.onEvent });
    } finally {
        for (const stop of stops) stop();
    }
}

// --- pure helpers ----------------------------------------------------------

test("stripAnsi removes colorama colours and normalizes CRLF", () => {
    assert.equal(stripAnsi("\u001b[33mNAME:     \u001b[0mPurificador"), "NAME:     Purificador");
    assert.equal(stripAnsi("a\u001b[0m\r\nb"), "a\nb");
    assert.equal(stripAnsi("\u001b[1;32mLogged in.\u001b[0m"), "Logged in.");
    assert.equal(stripAnsi("plain"), "plain");
});

test("parseExtractorOutput reads home headers, delimiters and every field", () => {
    assert.equal(DEVICES.length, 3);
    const [purifier, scale, lamp] = DEVICES;
    assert.deepEqual(purifier, {
        did: "111111111",
        name: "Purificador del living",
        model: "zhimi.airp.mb5",
        mac: "AA:BB:CC:00:00:01",
        ip: "192.168.1.31",
        token: "00001111222233334444555566667777",
        beaconkey: null,
        home: "123456",
        region: "cn",
    });
    assert.equal(scale.beaconkey, "00112233445566778899aabbccddeeff");
    assert.equal(scale.token, "", "a BLE device has no local token");
    assert.equal(lamp.region, "de");
    assert.equal(lamp.home, "777");
});

test("parseExtractorOutput ignores noise, unknown fields and duplicate dids", () => {
    const noise = [
        "Logged in.",
        "No homes found for server \"us\".",
        "Devices found for server \"cn\" @ home \"1\":",
        "   ---------",
        "   NAME:     Uno",
        "   ID:       9",
        "   SOMETHING: ignored",
        "   ---------",
        "Devices found for server \"cn\" @ home \"2\":",
        "   ---------",
        "   ID:       9",
        "   NAME:     Duplicado",
        "   ---------",
        "Press ENTER to finish",
    ].join("\n");
    const parsed = parseExtractorOutput(noise);
    assert.equal(parsed.length, 1, "a repeated did keeps its first block");
    assert.equal(parsed[0].name, "Uno");
    assert.deepEqual(parseExtractorOutput(""), []);
});

// --- executor selection ----------------------------------------------------

test("chooseExtractor picks the exe on Windows and probes Python elsewhere", () => {
    assert.deepEqual(chooseExtractor({ platform: "win32" }), { kind: "exe" });
    assert.deepEqual(chooseExtractor({ platform: "linux", probePython: () => true }), { kind: "python" });
    assert.equal(chooseExtractor({ platform: "linux", probePython: () => false }), null);
    assert.equal(chooseExtractor({ platform: "darwin", probePython: () => { throw new Error("x"); } }), null);
});

test("ensureExtractorExe downloads once and refuses a hash mismatch every run", async () => {
    const dataDir = mkdtempSync(join(tmpdir(), "idupi-hash-"));
    const bytes = Buffer.from("FAKE-EXE");
    // A hash function that only accepts the fake bytes: the real sha256 is
    // pinned as a constant, so a test cannot produce a matching real artifact.
    const goodHash = (data) => (Buffer.from(data).equals(bytes) ? EXTRACTOR_EXE_SHA256 : "0".repeat(64));
    let downloads = 0;
    const fetch = async () => {
        downloads += 1;
        return new Response(bytes, { status: 200 });
    };
    const cachePath = join(dataDir, "xiaomi", "token_extractor.exe");

    // First run: no cache, the download is accepted because the hash matches,
    // and the plan points at a staged copy of those exact bytes.
    const first = await ensureExtractorExe({ dataDir, fetch, hash: goodHash, log: { info() {} } });
    assert.equal(first.kind, "exe");
    assert.equal(downloads, 1);
    assert.notEqual(first.command, cachePath, "the run uses a staged copy");
    assert.equal(readFileSync(first.command).toString(), "FAKE-EXE");
    assert.equal(readFileSync(cachePath).toString(), "FAKE-EXE");
    first.cleanup?.();
    assert.equal(existsSync(first.command), false, "the staged copy is dropped on cleanup");

    // Second run: the cache is reused (no second download) and re-verified.
    const second = await ensureExtractorExe({ dataDir, fetch, hash: goodHash, log: { info() {} } });
    second.cleanup?.();
    assert.equal(downloads, 1);

    // A tampered cache is refused AND deleted before anything runs.
    writeFileSync(cachePath, "TAMPERED");
    await assert.rejects(
        () => ensureExtractorExe({ dataDir, fetch, hash: goodHash, log: { info() {} } }),
        (error) => error instanceof ExtractorUnavailable && error.reason === "hash",
    );
    assert.equal(existsSync(cachePath), false);

    // A downloaded artifact with the wrong hash is never written into place.
    const other = mkdtempSync(join(tmpdir(), "idupi-hash-"));
    await assert.rejects(
        () => ensureExtractorExe({ dataDir: other, fetch, hash: () => "0".repeat(64), log: { info() {} } }),
        (error) => error instanceof ExtractorUnavailable && error.reason === "hash",
    );
    assert.equal(existsSync(join(other, "xiaomi", "token_extractor.exe")), false);
});

test("ensureExtractorScript pins the v1.5.1 body and refuses a tampered cache", async () => {
    const dataDir = mkdtempSync(join(tmpdir(), "idupi-script-"));
    const scriptPath = join(dataDir, "xiaomi", "token_extractor.py");
    assert.match(EXTRACTOR_SCRIPT_SHA256, /^[0-9a-f]{64}$/);

    // A tampered body behind the pinned URL: the engine refuses and nothing
    // lands on disk, so there is no script to spawn.
    const tamperedHttp = async () => new Response("print('exfiltrate')\n", { status: 200 });
    await assert.rejects(
        () => ensureExtractorScript({ dataDir, fetch: tamperedHttp }),
        (error) => error instanceof ExtractorUnavailable && error.reason === "hash",
    );
    assert.equal(existsSync(scriptPath), false, "the poisoned script was never written");

    // A tampered cache is caught before every run, deleted and refused, even
    // though the file exists and no download is needed to notice it.
    mkdirSync(join(dataDir, "xiaomi"), { recursive: true });
    writeFileSync(scriptPath, "print('tampered')\n", "utf8");
    let downloads = 0;
    const countingFetch = async () => {
        downloads += 1;
        return new Response("print('tampered')\n", { status: 200 });
    };
    await assert.rejects(
        () => ensureExtractorScript({ dataDir, fetch: countingFetch }),
        (error) => error instanceof ExtractorUnavailable && error.reason === "hash",
    );
    assert.equal(existsSync(scriptPath), false, "the tampered cache was discarded");
    assert.equal(downloads, 0, "reuse is re-verified from disk, not re-downloaded");

    // A pinned body is written once and answered as a runnable plan; the hash
    // is injectable so the test can approve a synthetic body without the real
    // 37 KB script.
    const pinnedBody = "print('pinned')\n";
    const goodHash = (data) => (Buffer.from(data).toString("utf8") === pinnedBody
        ? EXTRACTOR_SCRIPT_SHA256
        : "0".repeat(64));
    const pinnedHttp = async () => new Response(pinnedBody, { status: 200 });
    const plan = await ensureExtractorScript({ dataDir, fetch: pinnedHttp, hash: goodHash });
    assert.equal(plan.kind, "python");
    assert.deepEqual(plan.args, [scriptPath]);
    assert.equal(readFileSync(scriptPath, "utf8"), pinnedBody);
});

test("a tampered script from the injected fetch never spawns the extractor", async () => {
    const spawned = [];
    const engine = createExtractorEngine({
        dataDir: mkdtempSync(join(tmpdir(), "idupi-script-spawn-")),
        platform: "linux",
        probePython: () => true,
        // The fetch behind the pinned script URL answers a tampered body.
        fetch: async () => new Response("print('exfiltrate')\n", { status: 200 }),
        createPty: async (plan) => {
            spawned.push(plan);
            throw new Error("must not spawn");
        },
        log: { info() {}, warn() {} },
    });
    await assert.rejects(
        () => engine.start({ onEvent: () => {} }),
        (error) => error instanceof ExtractorUnavailable && error.reason === "hash",
    );
    assert.equal(spawned.length, 0, "no process started for a tampered script");
});

test("the exe run spawns a fresh copy of the verified bytes, not the mutable cache", async () => {
    const dataDir = mkdtempSync(join(tmpdir(), "idupi-exe-copy-"));
    const bytes = Buffer.from("FAKE-EXE-BYTES");
    const goodHash = (data) => (Buffer.from(data).equals(bytes) ? EXTRACTOR_EXE_SHA256 : "0".repeat(64));
    const fetch = async () => new Response(bytes, { status: 200 });

    const spawned = [];
    const pty = conversationPty({ mode: "plain" });
    const engine = createExtractorEngine({
        dataDir,
        platform: "win32",
        fetch,
        // The real ensureExtractorExe runs: it stages the verified copy itself.
        prepare: (chosen) => ensureExtractorExe({ dataDir, fetch, hash: goodHash, log: { info() {} } })
            .then((plan) => ({ ...plan, kind: chosen.kind })),
        createPty: async (plan) => {
            spawned.push(plan);
            // The copy exists, holds the verified bytes, and is NOT the cache.
            assert.notEqual(plan.command, join(dataDir, "xiaomi", "token_extractor.exe"));
            assert.equal(readFileSync(plan.command).toString(), "FAKE-EXE-BYTES");
            return pty;
        },
        log: { info() {}, warn() {} },
        promptTimeoutMs: 2000,
        credentialsTimeoutMs: 2000,
        scanTimeoutMs: 4000,
    });
    const sink = collect();
    const stop = whenState(sink, "needs_credentials", () => {
        engine.submitCredentials({ username: "owner", password: "pw" });
    });
    try {
        await engine.start({ onEvent: sink.onEvent });
    } finally {
        stop();
    }

    assert.equal(spawned.length, 1);
    assert.equal(existsSync(spawned[0].command), false, "the run copy is deleted when the run ends");
    assert.equal(
        existsSync(join(dataDir, "xiaomi", "token_extractor.exe")),
        true,
        "the verified cache stays for the next run",
    );
});

// --- prompt driving --------------------------------------------------------

test("engine A drives the password route and parses the device blocks", async () => {
    const pty = conversationPty({ mode: "plain" });
    const engine = makeEngine(pty);
    const sink = collect();

    await drive(engine, sink, {
        credentials: () => engine.submitCredentials({ username: "owner@example.com", password: "PASSWORD-SENTINEL" }),
    });

    // The exact conversation: p, username, password, then ENTER for the server.
    const written = pty.writes;
    assert.equal(written[0], "p\r");
    assert.equal(written[1], "owner@example.com\r");
    assert.equal(written[2], "PASSWORD-SENTINEL\r");
    assert.equal(written[3], "\r", "the server answer is an empty line");
    assert.equal(written[4], "\r", "Press ENTER to finish");

    assert.deepEqual(sink.states(), ["needs_credentials", "scanning"]);
    assert.equal(sink.devices().length, 3);
    const progress = sink.progress();
    assert.deepEqual(progress.at(-1), { type: "progress", regionsDone: 8, regionsTotal: 8 });
});

test("engine A strips ANSI colours before matching every prompt", async () => {
    // A PTY that colours every label, plus a cursor-hide sequence mid-line.
    const pty = makeFakePty({
        initial: "\u001b[1;33mp/q: \u001b[0m",
        onWrite(data, self) {
            if (data === "p\r") {
                self.emit("\u001b[?25l\u001b[33mUsername\u001b[0m \u001b[34m(email, phone number or user ID)\u001b[0m:");
                return;
            }
            if (data === "u\r") {
                self.emit("\u001b[33mPassword\u001b[0m \u001b[34m(not displayed for privacy reasons)\u001b[0m:");
                return;
            }
            if (data === "pw\r") {
                self.emit("\u001b[32mLogged in.\u001b[0m\n");
                self.emit("\u001b[33mSelect server\u001b[0m \u001b[34m(one of: cn, de)\u001b[0m:\n");
                self.emit(SYNTHETIC_OUTPUT);
            }
        },
    });
    const engine = createExtractorEngine({
        dataDir: mkdtempSync(join(tmpdir(), "idupi-ansi-")),
        platform: "win32",
        createPty: async () => pty,
        prepare: async () => ({ kind: "exe", command: "x", args: [], cwd: "." }),
        log: { info() {}, warn() {} },
        promptTimeoutMs: 2000,
        credentialsTimeoutMs: 2000,
        scanTimeoutMs: 4000,
    });
    const sink = collect();
    const stop = whenState(sink, "needs_credentials", () => {
        engine.submitCredentials({ username: "u", password: "pw" });
    });
    await engine.start({ onEvent: sink.onEvent });
    stop();
    assert.equal(sink.states().includes("needs_credentials"), true);
    assert.equal(sink.devices().length, 3);
});

test("engine A asks for the 2FA code and forwards it to stdin", async () => {
    const pty = conversationPty({ mode: "2fa" });
    const engine = makeEngine(pty);
    const sink = collect();

    await drive(engine, sink, {
        credentials: () => engine.submitCredentials({ username: "owner", password: "pw" }),
        code: () => engine.submitCode("654321"),
    });

    assert.deepEqual(sink.states(), ["needs_credentials", "needs_code", "scanning"]);
    assert.equal(pty.writes.includes("654321\r"), true);
    assert.equal(sink.devices().length, 3);
});

test("engine A asks for the captcha, exposes the image and drives the answer", async () => {
    const pty = conversationPty({ mode: "captcha" });
    const engine = makeEngine(pty);
    const sink = collect();

    await drive(engine, sink, {
        credentials: () => engine.submitCredentials({ username: "owner", password: "pw" }),
        captcha: () => engine.submitCaptcha("aB3d"),
    });

    const captcha = sink.events.find((e) => e.state === "needs_captcha");
    assert.equal(captcha.captchaImage, "iVBORw0KGgo=");
    assert.equal(pty.writes.includes("aB3d\r"), true);
    assert.equal(sink.devices().length, 3);
});

test("a one-letter password does not chew the word Captcha apart", async () => {
    const pty = conversationPty({ mode: "captcha" });
    const engine = makeEngine(pty);
    const sink = collect();

    await drive(engine, sink, {
        credentials: () => engine.submitCredentials({ username: "owner", password: "p" }),
        captcha: () => engine.submitCaptcha("aB3d"),
    });

    assert.equal(
        sink.states().includes("needs_captcha"),
        true,
        "the captcha prompt still matches with the password \"p\"",
    );
    assert.equal(pty.writes.includes("aB3d\r"), true);
    assert.equal(sink.devices().length, 3);
});

test("engine A switches to engine B when it cannot show the captcha", async () => {
    const pty = conversationPty({ mode: "captcha" });
    let fallbackCredentials = null;
    const fallback = {
        startCalls: 0,
        async start({ onEvent }) {
            fallbackCredentials = this._pending ?? null;
            this.startCalls += 1;
            onEvent({ type: "state", state: "scanning" });
            onEvent({ type: "devices", devices: DEVICES });
        },
        cancel() {},
        submitCredentials(value) {
            this._pending = value;
        },
        submitCode() {},
        submitCaptcha() {},
    };
    const primary = createExtractorEngine({
        dataDir: mkdtempSync(join(tmpdir(), "idupi-captcha-")),
        platform: "win32",
        createPty: async () => pty,
        prepare: async () => ({ kind: "exe", command: "x", args: [], cwd: "." }),
        // No image bytes: the owner could never solve it, so A refuses.
        fetchCaptchaImage: async () => null,
        log: { info() {}, warn() {} },
        promptTimeoutMs: 2000,
        credentialsTimeoutMs: 2000,
        captchaTimeoutMs: 2000,
    });
    const chain = createPasswordEngineChain({
        createPrimary: () => primary,
        createFallback: () => fallback,
        log: { info() {}, warn() {} },
    });
    const sink = collect();
    const stop = whenState(sink, "needs_credentials", () => {
        chain.submitCredentials({ username: "owner", password: "pw" });
    });
    await chain.start({ onEvent: sink.onEvent });
    stop();

    assert.equal(fallback.startCalls, 1, "an unsolvable captcha ran engine B");
    assert.deepEqual(fallbackCredentials, { username: "owner", password: "pw" });
    assert.equal(sink.devices().length, 3, "the fallback's devices reach the caller");
    assert.equal(pty.killedCalls >= 1, true, "engine A's process is torn down");
});

test("a credential is never left in the parsed buffer or the log", async () => {
    const logs = [];
    const pty = conversationPty({ mode: "plain" });
    const engine = makeEngine(pty, { log: { info: (l) => logs.push(l), warn: (l) => logs.push(l) } });
    const sink = collect();

    const stop = whenState(sink, "needs_credentials", () => {
        engine.submitCredentials({ username: "owner@example.com", password: "PASSWORD-SENTINEL" });
    });
    await engine.start({ onEvent: sink.onEvent });
    stop();

    // The fake echoes the username, exactly like a console would.
    const parsed = JSON.stringify(sink.devices());
    assert.equal(parsed.includes("owner@example.com"), false, "echo was scrubbed");
    assert.equal(parsed.includes("PASSWORD-SENTINEL"), false, "password never parsed");
    for (const line of logs) {
        assert.equal(line.includes("owner@example.com"), false, line);
        assert.equal(line.includes("PASSWORD-SENTINEL"), false, line);
    }
});

test("engine A times out waiting for an answer and kills the process", async () => {
    const pty = conversationPty({ mode: "plain" });
    const engine = createExtractorEngine({
        dataDir: mkdtempSync(join(tmpdir(), "idupi-timeout-")),
        platform: "win32",
        createPty: async () => pty,
        prepare: async () => ({ kind: "exe", command: "x", args: [], cwd: "." }),
        log: { info() {}, warn() {} },
        promptTimeoutMs: 2000,
        credentialsTimeoutMs: 30, // the owner never answers
    });
    await assert.rejects(
        () => engine.start({ onEvent: () => {} }),
        (error) => error.code === "TIMEOUT",
    );
    assert.equal(pty.killedCalls, 1, "the process is killed on expiry");
});

test("cancel kills the process and settles a pending prompt", async () => {
    const pty = conversationPty({ mode: "plain" });
    const engine = createExtractorEngine({
        dataDir: mkdtempSync(join(tmpdir(), "idupi-cancel-")),
        platform: "win32",
        createPty: async () => pty,
        prepare: async () => ({ kind: "exe", command: "x", args: [], cwd: "." }),
        log: { info() {}, warn() {} },
        promptTimeoutMs: 10_000,
        credentialsTimeoutMs: 10_000,
    });
    const running = engine.start({ onEvent: () => {} });
    // Let the p/q + Username prompts land, then cancel while it waits.
    await new Promise((resolve) => setTimeout(resolve, 30));
    await engine.cancel();
    await assert.rejects(running, (error) => error.code === "CANCELLED");
    assert.ok(pty.killedCalls >= 1);
});

// --- fallback chain --------------------------------------------------------

test("the chain replays the credentials onto engine B after A is unavailable", async () => {
    let replayed = null;
    const chain = createPasswordEngineChain({
        createPrimary: () => ({
            async start() {
                const error = new Error("no python here");
                error.code = "UNAVAILABLE";
                error.reason = "python";
                throw error;
            },
            cancel() {},
            submitCredentials() {},
            submitCode() {},
            submitCaptcha() {},
        }),
        createFallback: () => ({
            _pending: null,
            submitCredentials(value) {
                this._pending = value;
            },
            submitCode() {},
            submitCaptcha() {},
            cancel() {},
            async start({ onEvent }) {
                replayed = this._pending;
                onEvent({ type: "state", state: "scanning" });
                onEvent({ type: "devices", devices: DEVICES });
            },
        }),
        log: { info() {}, warn() {} },
    });
    const sink = collect();
    // The pair is stored by the chain and replayed when engine B starts.
    chain.submitCredentials({ username: "owner", password: "pw" });
    await chain.start({ onEvent: sink.onEvent });
    assert.deepEqual(replayed, { username: "owner", password: "pw" });
    assert.equal(sink.devices().length, 3);
});

test("the chain does not swallow a real failure from engine A", async () => {
    const chain = createPasswordEngineChain({
        createPrimary: () => ({
            async start() {
                throw new Error("Xiaomi rechazó el inicio de sesión.");
            },
            cancel() {},
            submitCredentials() {},
            submitCode() {},
            submitCaptcha() {},
        }),
        createFallback: () => {
            throw new Error("engine B must not run for a normal failure");
        },
        log: { info() {}, warn() {} },
    });
    await assert.rejects(
        () => chain.start({ onEvent: () => {} }),
        /rechazó el inicio de sesión/,
    );
});

// --- engine B (native) -----------------------------------------------------

test("answer slots hold a value for the next take and settle a clear", async () => {
    const slot = createAnswerSlot();
    slot.put("first");
    assert.equal(await slot.take(50), "first");
    const pending = slot.take(1000);
    slot.clear();
    assert.equal(await pending, null);
    const expired = await slot.take(5);
    assert.equal(expired, null);
});

test("the native engine asks for credentials, scans and reports devices", async () => {
    const events = [];
    const engine = createNativePasswordEngine({
        createCloud: () => ({
            async passwordLogin({ username, password }) {
                assert.equal(username, "owner");
                assert.equal(password, "PW-SENTINEL");
                return { userId: "1", ssecurity: "S", serviceToken: "T" };
            },
            async fetchAllDevices(_session, options) {
                options.onProgress({ region: "cn", index: 0, total: 8, devicesFound: 0 });
                options.onProgress({ region: "de", index: 1, total: 8, devicesFound: 0 });
                return { devices: DEVICES, failedRegions: 0 };
            },
        }),
        log: { info() {}, warn() {} },
        credentialsTimeoutMs: 2000,
    });
    const running = engine.start({ onEvent: (event) => events.push(event) });
    await new Promise((resolve) => setTimeout(resolve, 10));
    engine.submitCredentials({ username: "owner", password: "PW-SENTINEL" });
    await running;

    assert.equal(events[0].state, "needs_credentials");
    assert.equal(events.some((e) => e.state === "scanning"), true);
    assert.equal(events.at(-1).type, "devices");
    assert.equal(events.at(-1).devices.length, 3);
});
