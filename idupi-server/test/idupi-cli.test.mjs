// Tests for the idu-pi CLI resolver (updates-inbox T1, S1).
//
// The real shim on this machine (%LOCALAPPDATA%\idu-pi\bin\idu-pi.ps1) is never
// read here: every filesystem and process seam is injected and the paths live
// under a fake LOCALAPPDATA.

import test from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";

import { createIduPiCli } from "../lib/idupi-cli.mjs";

const FAKE_HOME = join("C:", "Users", "fake");
const FAKE_LOCAL_APP_DATA = join(FAKE_HOME, "AppData", "Local");
const BIN_DIR = join(FAKE_LOCAL_APP_DATA, "idu-pi", "bin");
const PS1_PATH = join(BIN_DIR, "idu-pi.ps1");
const CMD_PATH = join(BIN_DIR, "idu-pi.cmd");
const CLI_JS = join(FAKE_LOCAL_APP_DATA, "idu-pi", "dist", "src", "cli.js");
const NODE_PATH = join("C:", "Program Files", "nodejs", "node.exe");

/** Filesystem double: only `files` exist and only they can be read. */
function fakeDisk(files = {}, present = []) {
    const presentSet = new Set([...present, ...Object.keys(files)]);
    return {
        pathExists: (path) => presentSet.has(path),
        readText: (path) => {
            if (!Object.hasOwn(files, path)) {
                throw Object.assign(new Error(`ENOENT: ${path}`), { code: "ENOENT" });
            }
            return files[path];
        },
    };
}

/** Process double: records the call and runs the scripted callback. */
function scriptedExec(handler) {
    const calls = [];
    function execFileImpl(file, args, options, callback) {
        const child = {
            stdin: {
                ended: false,
                end() {
                    this.ended = true;
                },
            },
        };
        calls.push({ file, args, options, child });
        handler({ file, args, options, callback, child });
        return child;
    }
    return { execFileImpl, calls };
}

function makeCli({ files = {}, present = [CLI_JS], handler = () => {}, env = {} } = {}) {
    const disk = fakeDisk(files, present);
    const exec = scriptedExec(handler);
    const cli = createIduPiCli({
        env,
        homedir: FAKE_HOME,
        readText: disk.readText,
        pathExists: disk.pathExists,
        execFileImpl: exec.execFileImpl,
        nodePath: NODE_PATH,
    });
    return { cli, calls: exec.calls };
}

test("resolves the quoted cli.js path from the PowerShell shim", () => {
    const { cli } = makeCli({
        files: { [PS1_PATH]: `& node "${CLI_JS}" @args` },
    });

    assert.equal(cli.resolve(), CLI_JS);
});

test("accepts the sibling idu-pi.cmd form with a quoted cli.js path", () => {
    const { cli } = makeCli({
        files: { [CMD_PATH]: `@node "${CLI_JS}" %*` },
    });

    assert.equal(cli.resolve(), CLI_JS);
});

test("IDUPI_IDUPI_CLI wins and a missing override never falls back to the shim", () => {
    const override = join(FAKE_LOCAL_APP_DATA, "custom", "cli.js");
    const withOverride = makeCli({
        env: { IDUPI_IDUPI_CLI: override },
        present: [override],
    });
    assert.equal(withOverride.cli.resolve(), override);

    const missing = createIduPiCli({
        env: { IDUPI_IDUPI_CLI: join(FAKE_LOCAL_APP_DATA, "missing", "cli.js") },
        homedir: FAKE_HOME,
        pathExists: () => false,
        readText: () => {
            throw new Error("the shim must not be read with an explicit override");
        },
        execFileImpl: () => {},
    });
    assert.throws(
        () => missing.resolve(),
        (err) => err.code === "IDUPI_CLI_NOT_FOUND" && /IDUPI_IDUPI_CLI/.test(err.message),
    );
});

test("neither shim present is a clear not-found error", () => {
    const { cli } = makeCli();

    assert.throws(
        () => cli.resolve(),
        (err) => err.code === "IDUPI_CLI_NOT_FOUND" && /idu-pi/.test(err.message),
    );
});

test("runJson runs node with the resolved cli.js and parses stdout", async () => {
    const payload = { items: [{ id: "npm:x" }], tracked: 3 };
    const { cli, calls } = makeCli({
        files: { [PS1_PATH]: `& node "${CLI_JS}" @args` },
        handler: ({ callback }) => callback(null, JSON.stringify(payload), ""),
    });

    const feed = await cli.runJson(["updates", "--json"], { timeoutMs: 4321 });

    assert.deepEqual(feed, payload);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].file, NODE_PATH);
    assert.deepEqual(calls[0].args, [CLI_JS, "updates", "--json"]);
    assert.equal(calls[0].options.timeout, 4321);
    assert.equal(calls[0].options.windowsHide, true);
    assert.equal(calls[0].child.stdin.ended, true);
});

test("a non-zero exit maps to IDUPI_CLI_FAILED without echoing argv or stdout", async () => {
    const failure = Object.assign(
        new Error(`Command failed: ${NODE_PATH} cli.js updates --json`),
        { code: 7, stderr: "npm registry unreachable\n" },
    );
    const { cli } = makeCli({
        files: { [PS1_PATH]: `& node "${CLI_JS}" @args` },
        handler: ({ callback }) => callback(failure, "SECRET_STDOUT_PAYLOAD", failure.stderr),
    });

    await assert.rejects(
        () => cli.runJson(["updates", "--json"], { timeoutMs: 1000 }),
        (err) => {
            assert.equal(err.code, "IDUPI_CLI_FAILED");
            assert.match(err.message, /npm registry unreachable/);
            assert.doesNotMatch(err.message, /SECRET_STDOUT_PAYLOAD/);
            assert.doesNotMatch(err.message, /--json/);
            return true;
        },
    );
});

test("a killed run maps to IDUPI_CLI_TIMEOUT", async () => {
    const killed = Object.assign(new Error("Command failed: node cli.js"), {
        killed: true,
        signal: "SIGTERM",
    });
    const { cli } = makeCli({
        files: { [PS1_PATH]: `& node "${CLI_JS}" @args` },
        handler: ({ callback }) => callback(killed, "", ""),
    });

    await assert.rejects(
        () => cli.runJson(["updates", "--json"], { timeoutMs: 1000 }),
        (err) => err.code === "IDUPI_CLI_TIMEOUT" && /1000 ms/.test(err.message),
    );
});

test("stdout that is not JSON maps to IDUPI_CLI_BAD_JSON", async () => {
    const { cli } = makeCli({
        files: { [PS1_PATH]: `& node "${CLI_JS}" @args` },
        handler: ({ callback }) => callback(null, "<html>not json</html>", ""),
    });

    await assert.rejects(
        () => cli.runJson(["updates", "--json"], { timeoutMs: 1000 }),
        (err) => err.code === "IDUPI_CLI_BAD_JSON" && !err.message.includes("<html>"),
    );
});
