// Pure unit tests for the round 2 terminal view (state/lastActivityAt/title)
// and the text-stream helpers (ANSI stripping and line splitting).

import test from "node:test";
import assert from "node:assert/strict";

import {
    WORKING_WINDOW_MS,
    decorateTerminals,
    shellBasename,
    terminalState,
    terminalTitle,
} from "../lib/pty-view.mjs";
import { stripAnsi, splitRawLines, tailLines } from "../lib/pty-text.mjs";

const NOW = Date.parse("2026-12-06T12:00:00.000Z");

test("terminal state follows the contract for alive terminals", () => {
    assert.equal(terminalState({ alive: true, lastActivityAt: null }, NOW), "working");
    assert.equal(
        terminalState({ alive: true, lastActivityAt: "2026-12-06T11:59:59.000Z" }, NOW),
        "working",
    );
    assert.equal(
        terminalState({ alive: true, lastActivityAt: "2026-12-06T11:59:00.000Z" }, NOW),
        "idle",
    );
    // Exactly 8 s of quiet is idle (the window is "less than 8 s").
    assert.equal(
        terminalState({
            alive: true,
            lastActivityAt: new Date(NOW - WORKING_WINDOW_MS).toISOString(),
        }, NOW),
        "idle",
    );
});

test("terminal state follows the contract for dead terminals", () => {
    assert.equal(terminalState({ alive: false, exitCode: 0, error: null }, NOW), "finished");
    // A killed terminal without an exit code is a clean shutdown.
    assert.equal(terminalState({ alive: false, exitCode: null, error: null }, NOW), "finished");
    assert.equal(terminalState({ alive: false, exitCode: 1, error: null }, NOW), "crashed");
    assert.equal(
        terminalState({ alive: false, exitCode: 0, error: "host died" }, NOW),
        "crashed",
    );
});

test("title uses the project name and falls back to the shell basename", () => {
    assert.equal(
        terminalTitle({ shell: "powershell.exe -NoLogo" }, { project: "Mi Proyecto" }),
        "Mi Proyecto",
    );
    assert.equal(
        terminalTitle({ shell: "powershell.exe -NoLogo" }, { project: null }),
        "powershell.exe",
    );
    assert.equal(
        terminalTitle({ shell: "cmd.exe /k claude" }, null),
        "cmd.exe",
    );
    assert.equal(
        terminalTitle({ shell: "C:\\Program Files\\PowerShell\\7\\pwsh.exe -NoLogo" }, null),
        "pwsh.exe",
    );
    assert.equal(terminalTitle({ shell: "" }, null), "shell");
    assert.equal(shellBasename("/bin/bash"), "bash");
});

test("decorateTerminals adds context, state and title without dropping fields", async () => {
    const items = [
        { id: "pty-1", shell: "cmd.exe", alive: true, lastActivityAt: null, keep: "yes" },
        { id: "pty-2", shell: "bash", alive: false, exitCode: 0, lastActivityAt: null },
    ];
    const context = {
        get: async () => new Map([["pty-1", { project: "API", cwd: "C:\\api" }]]),
    };
    const view = await decorateTerminals(items, context, NOW);

    assert.equal(view[0].keep, "yes");
    assert.equal(view[0].state, "working");
    assert.equal(view[0].title, "API");
    assert.deepEqual(view[0].context, { project: "API", cwd: "C:\\api" });
    assert.equal(view[1].state, "finished");
    assert.equal(view[1].title, "bash");
    assert.equal(view[1].context, null);
});

test("a failing context sampler never fails the terminal view", async () => {
    const items = [{ id: "pty-1", shell: "cmd.exe", alive: true }];
    const view = await decorateTerminals(items, {
        get: async () => {
            throw new Error("sampler down");
        },
    }, NOW);
    assert.equal(view[0].context, null);
    assert.equal(view[0].title, "cmd.exe");
});

test("stripAnsi removes CSI/OSC sequences and normalizes CR/LF", () => {
    assert.equal(stripAnsi("\x1b[31mred\x1b[0m"), "red");
    assert.equal(stripAnsi("\x1b]0;title\x07text"), "text");
    assert.equal(stripAnsi("a\r\nb\rc"), "a\nb\nc");
    assert.equal(stripAnsi("bell\x07 done"), "bell done");
});

test("splitRawLines keeps complete lines and the trailing partial", () => {
    assert.deepEqual(splitRawLines(""), { lines: [], pending: "" });
    assert.deepEqual(splitRawLines("one"), { lines: [], pending: "one" });
    assert.deepEqual(splitRawLines("one\n"), { lines: ["one"], pending: "" });
    assert.deepEqual(splitRawLines("one\ntwo"), { lines: ["one"], pending: "two" });
    assert.deepEqual(splitRawLines("\n"), { lines: [""], pending: "" });
});

test("tailLines strips ANSI and keeps at most the last N complete lines", () => {
    const text = Array.from({ length: 5 }, (_, index) => `\x1b[32ml${index}\x1b[0m`).join("\r\n") + "\r\n";
    assert.deepEqual(tailLines(text, 3), ["l2", "l3", "l4"]);
    assert.deepEqual(tailLines(text), ["l0", "l1", "l2", "l3", "l4"]);
});
