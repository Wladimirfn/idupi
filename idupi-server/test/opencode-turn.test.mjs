// Tests for the shared OpenCode turn profile (desk + phone).
//
// These pin the non-negotiable spike conditions: the pinned agent, no --auto,
// the model/variant selector, the deny-all permission JSON with the owner
// profile, NDJSON parsing to the final answer, the tool-call budget kill and
// the identical-step guard.
//
// Run (from repo root):
//   node --test idupi-server/test/opencode-turn.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { Readable } from "node:stream";

import {
    OPENCODE_TURN_AGENT,
    buildDeskOpenCodePermissions,
    buildOpenCodeModelSelector,
    buildOpenCodeTurnArgv,
    buildPhoneOpenCodePermissions,
    createOpenCodeTurnParser,
    runOpenCodeTurnProcess,
} from "../lib/opencode-turn.mjs";

const MODEL = "opencode-go/deepseek-v4.1-flash";
const DESK_CLI = "C:/Users/owner/IDUPI/idupi-server/bin/idupi-desk.mjs";
const PHONE_CLI = "C:/Users/owner/IDUPI/idupi-server/bin/idupi-phone.mjs";
const EFFORTS = ["low", "high", "max"];

function frameLines(frames) {
    return frames.map((frame) => (typeof frame === "string" ? frame : JSON.stringify(frame))).join("\n") + "\n";
}

function textFrame(text) {
    return { type: "text", part: { type: "text", text } };
}

function toolFrame(tool, input = {}) {
    return {
        type: "tool_use",
        part: {
            tool,
            state: { status: "completed", input, output: "", metadata: { metadata: { exit: 0 } } },
        },
    };
}

function fakeSpawn({ stdout = "", stderr = "", code = 0 } = {}) {
    const calls = [];
    const spawnImpl = (command, args, options) => {
        const child = new EventEmitter();
        child.stdout = Readable.from([stdout]);
        child.stderr = Readable.from([stderr]);
        child.signals = [];
        child.kill = (signal) => {
            child.signals.push(signal ?? "SIGTERM");
            return true;
        };
        calls.push({ command, args, options, child });
        let ended = 0;
        const done = () => {
            ended += 1;
            if (ended === 2) child.emit("close", code, null);
        };
        child.stdout.on("end", done);
        child.stderr.on("end", done);
        return child;
    };
    return { spawnImpl, calls };
}

function makeProcess(spec, overrides = {}) {
    const deps = fakeSpawn(spec);
    const steps = [];
    const deltas = [];
    const promise = runOpenCodeTurnProcess({
        spawnImpl: deps.spawnImpl,
        command: "C:\\opencode.exe",
        args: ["run", "PROMPT"],
        cwd: "C:\\work",
        env: { PATH: "C:\\Windows" },
        timeoutMs: 5_000,
        maxToolCalls: 40,
        maxIdenticalSteps: 4,
        summariseCommand: (command) => String(command ?? "").split(" ")[0] || "cmd",
        isPassiveTool: (tool) => ["read", "glob", "grep", "list"].includes(tool),
        codePrefix: "TEST_TURN",
        maxAnswerChars: 1200,
        onStep: (step) => steps.push(step),
        onDelta: (text) => deltas.push(text),
        ...overrides,
    });
    return { promise, deps, steps, deltas };
}

// --- argv ------------------------------------------------------------------

test("argv pins the build agent, uses standalone JSON and never --auto", () => {
    const built = buildOpenCodeTurnArgv({
        model: MODEL,
        provider: "opencode-go",
        effort: "high",
        efforts: EFFORTS,
        prompt: "hola",
    });

    assert.equal(built.command, "opencode");
    assert.deepEqual(built.args, [
        "run",
        "--standalone",
        "--format", "json",
        "--archived",
        "--agent", "build",
        "-m", `${MODEL}#high`,
        "hola",
    ]);
    assert.equal(OPENCODE_TURN_AGENT, "build");
    assert.equal(built.args.includes("--auto"), false);
    assert.equal(built.args.at(-1), "hola");
});

test("model selector composes provider/model and omits the variant for []", () => {
    assert.equal(
        buildOpenCodeModelSelector({ model: "gpt-5", provider: "openai", effort: "high", efforts: ["high"] }),
        "openai/gpt-5#high",
    );
    assert.equal(
        buildOpenCodeModelSelector({ model: "openai/gpt-5", provider: "openai", effort: "high", efforts: [] }),
        "openai/gpt-5",
    );
    // A stale effort is not turned into an invalid variant.
    assert.equal(
        buildOpenCodeModelSelector({ model: MODEL, provider: "opencode-go", effort: "medium", efforts: EFFORTS }),
        MODEL,
    );
});

// --- permissions -----------------------------------------------------------

test("desk permissions are deny-all plus the owner profile", () => {
    const config = JSON.parse(buildDeskOpenCodePermissions({
        deskCliPath: DESK_CLI,
        phoneCliPath: PHONE_CLI,
        tokenPath: "C:\\repo\\.idupi-token",
        dataDir: "C:\\repo\\idupi-server\\data",
    }));
    const rules = config.permissions;

    assert.deepEqual(rules[0], { action: "*", resource: "*", effect: "deny" });
    assert.ok(rules.some((rule) => rule.action === "external_directory" && rule.effect === "allow"));
    for (const action of ["read", "glob", "grep", "list", "edit", "write"]) {
        assert.ok(rules.some((rule) => rule.action === action && rule.effect === "allow"), action);
    }
    assert.ok(rules.some(
        (rule) => rule.action === "shell" && rule.effect === "allow"
            && rule.resource === `node ${DESK_CLI} *`,
    ));
    assert.ok(rules.some(
        (rule) => rule.action === "shell" && rule.effect === "allow"
            && rule.resource === `node ${PHONE_CLI} *`,
    ));

    // Secrets are denied after the broad allows, so the last match wins.
    const tokenDeny = rules.findIndex(
        (rule) => rule.action === "read" && rule.resource === "C:/repo/.idupi-token" && rule.effect === "deny",
    );
    const readAllow = rules.findIndex((rule) => rule.action === "read" && rule.resource === "*");
    assert.ok(tokenDeny > readAllow);
    for (const resource of ["**/local.properties", "**/*.keystore", "C:/repo/idupi-server/data/xiaomi/**"]) {
        assert.ok(rules.some((rule) => rule.action === "read" && rule.resource === resource && rule.effect === "deny"), resource);
    }
});

test("phone permissions are deny-all plus exactly the phone CLI", () => {
    const config = JSON.parse(buildPhoneOpenCodePermissions({ phoneCliPath: PHONE_CLI }));
    assert.deepEqual(config.permissions, [
        { action: "*", resource: "*", effect: "deny" },
        { action: "shell", resource: `node ${PHONE_CLI} *`, effect: "allow" },
    ]);
});

// --- parser ----------------------------------------------------------------

test("parser returns the final answer and ignores noise and unknown frames", () => {
    const parser = createOpenCodeTurnParser();
    assert.equal(parser.pushLine("Notice: something"), null);
    assert.equal(parser.pushLine("{not json"), null);
    assert.deepEqual(parser.pushLine(JSON.stringify({ type: "step_start" })), null);
    assert.deepEqual(parser.pushLine(JSON.stringify(textFrame("OK"))), { text: "OK" });
    assert.deepEqual(parser.pushLine(JSON.stringify({ type: "step_finish" })), null);
    assert.equal(parser.answer(), "OK");
});

test("parser summarises shell commands and counts tool calls", () => {
    const seen = [];
    const parser = createOpenCodeTurnParser({
        maxToolCalls: 2,
        summariseCommand: (command) => String(command ?? "").trim().split(/\s+/).slice(0, 2).join(" "),
        isPassiveTool: (tool) => tool === "read",
    });
    const first = parser.pushLine(JSON.stringify(toolFrame("shell", { command: `node ${PHONE_CLI} status` })));
    assert.deepEqual(first, { step: { kind: "cli", summary: `node ${PHONE_CLI}` }, stuckLoop: false });
    seen.push(first);
    const second = parser.pushLine(JSON.stringify(toolFrame("read", { path: "note.txt" })));
    assert.deepEqual(second.step, { kind: "cli", summary: "read" });
    const third = parser.pushLine(JSON.stringify(toolFrame("shell", { command: `node ${PHONE_CLI} status` })));
    assert.deepEqual(third, { budgetExceeded: true });
    assert.equal(parser.getToolCalls(), 3);
    assert.equal(seen.length, 1);
});

test("parser flags the identical-step streak and lets different commands pass", () => {
    const parser = createOpenCodeTurnParser({ maxIdenticalSteps: 3, summariseCommand: () => "run" });
    const call = (command) => parser.pushLine(JSON.stringify(toolFrame("shell", { command })));
    assert.equal(call("run one").stuckLoop, false); // streak 1
    assert.equal(call("run two").stuckLoop, false); // different key, streak 1
    assert.equal(call("run two").stuckLoop, false); // streak 2
    assert.equal(call("run two").stuckLoop, true);  // streak 3 kills
});

// --- process ---------------------------------------------------------------

test("runs a turn, streams steps and answers from the text frames", async () => {
    const { promise, deps, steps, deltas } = makeProcess({
        stdout: frameLines([
            { type: "step_start" },
            toolFrame("shell", { command: `node ${DESK_CLI} run "x"` }),
            textFrame("Listo."),
            { type: "step_finish" },
        ]),
    });

    const answer = await promise;
    assert.equal(answer, "Listo.");
    assert.deepEqual(steps, [{ kind: "cli", summary: "node" }]);
    assert.deepEqual(deltas, ["Listo."]);
    assert.equal(deps.calls.length, 1);
    assert.equal(deps.calls[0].options.shell, false);
    assert.equal(deps.calls[0].options.cwd, "C:\\work");
});

test("kills the child when the tool-call budget is exceeded", async () => {
    const { promise, deps } = makeProcess({
        stdout: frameLines([
            toolFrame("read", { path: "a.txt" }),
            toolFrame("read", { path: "b.txt" }),
            toolFrame("read", { path: "c.txt" }),
        ]),
    }, { maxToolCalls: 2 });

    await assert.rejects(promise, (error) => {
        assert.equal(error.code, "TEST_TURN_STEP_BUDGET");
        return true;
    });
    assert.deepEqual(deps.calls[0].child.signals, ["SIGTERM"]);
});

test("fails on a non-zero exit without leaking stderr", async () => {
    const { promise } = makeProcess({ stdout: "", stderr: "secret output", code: 4 });
    await assert.rejects(promise, (error) => {
        assert.equal(error.code, "TEST_TURN_EXIT");
        assert.equal(error.message.includes("secret output"), false);
        return true;
    });
});

test("fails when the stream produced no answer", async () => {
    const { promise } = makeProcess({
        stdout: frameLines([{ type: "step_start" }, { type: "step_finish" }]),
    });
    await assert.rejects(promise, (error) => {
        assert.equal(error.code, "TEST_TURN_EMPTY");
        return true;
    });
});
