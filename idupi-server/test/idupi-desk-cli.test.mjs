// Tests for bin/idupi-desk.mjs (G4a).
//
// Parsing and header helpers are pure; the direct invocation test runs the CLI
// itself only for help/usage, so no server, no phone and no command is touched.

import test from "node:test";
import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

import { USAGE, deskTurnHeader, parseDeskArgs, screenErrorText } from "../bin/idupi-desk.mjs";

const run = promisify(execFile);
const CLI = join(dirname(fileURLToPath(import.meta.url)), "..", "bin", "idupi-desk.mjs");

test("open-terminal takes a project id and an optional agent", () => {
    assert.deepEqual(
        parseDeskArgs(["open-terminal", "mi-proyecto"]),
        { command: "open-terminal", projectId: "mi-proyecto" },
    );
    assert.deepEqual(
        parseDeskArgs(["open-terminal", "mi-proyecto", "--agent", "claude"]),
        { command: "open-terminal", projectId: "mi-proyecto", agentId: "claude" },
    );
    assert.equal(parseDeskArgs(["open-terminal"]).command, "error");
    assert.equal(parseDeskArgs(["open-terminal", "a", "b"]).command, "error");
});

test("add-project takes the whole path, quotes included", () => {
    assert.deepEqual(
        parseDeskArgs(["add-project", "C:\\Mis proyectos\\Programa musica live.dj"]),
        { command: "add-project", target: "C:\\Mis proyectos\\Programa musica live.dj" },
    );
    assert.deepEqual(
        parseDeskArgs(["add-project", "\"C:\\Mis proyectos\\Programa musica live.dj\""]),
        { command: "add-project", target: "\"C:\\Mis proyectos\\Programa musica live.dj\"" },
    );
    assert.equal(parseDeskArgs(["add-project"]).command, "error");
    assert.equal(parseDeskArgs(["add-project", "   "]).command, "error");
});

test("open keeps the whole path or URL", () => {
    assert.deepEqual(parseDeskArgs(["open", "https://example.com/x?a=1"]), {
        command: "open",
        target: "https://example.com/x?a=1",
    });
    assert.deepEqual(parseDeskArgs(["open", "C:\\Mi Proyecto\\README.md"]), {
        command: "open",
        target: "C:\\Mi Proyecto\\README.md",
    });
    assert.equal(parseDeskArgs(["open"]).command, "error");
});

test("copy and run join their text arguments", () => {
    assert.deepEqual(parseDeskArgs(["copy", "hola", "mundo"]), { command: "copy", text: "hola mundo" });
    assert.deepEqual(parseDeskArgs(["run", "dir", "/s"]), { command: "run", shellCommand: "dir /s" });
    assert.equal(parseDeskArgs(["copy"]).command, "error");
    assert.equal(parseDeskArgs(["run", "   "]).command, "error");
});

test("run refuses a command over the cap before calling the server", () => {
    const parsed = parseDeskArgs(["run", "x".repeat(5000)]);
    assert.equal(parsed.command, "error");
    assert.match(parsed.error, /demasiado largo/);
});

test("help is the default, unknown verbs point at help", () => {
    assert.deepEqual(parseDeskArgs([]), { command: "help" });
    assert.deepEqual(parseDeskArgs(["help"]), { command: "help" });
    assert.deepEqual(parseDeskArgs(["voltear"]), { command: "help", unknown: "voltear" });
});

test("the live turn id travels only through the env header", () => {
    assert.deepEqual(deskTurnHeader({}), {});
    assert.deepEqual(deskTurnHeader({ IDUPI_DESK_TURN_ID: "" }), {});
    assert.deepEqual(deskTurnHeader({ IDUPI_DESK_TURN_ID: "dst-0123456789ab" }), {
        "x-idupi-desk-turn": "dst-0123456789ab",
    });
});

test("the usage lists every command", () => {
    for (const command of ["open-terminal", "add-project", "open", "copy", "run", "present"]) {
        assert.ok(USAGE.includes(`idupi-desk ${command}`), command);
    }
});

test("direct invocation prints usage and exits without a server", async () => {
    const { stdout } = await run(process.execPath, [CLI, "help"], { windowsHide: true });
    assert.match(stdout, /idupi-desk/);
    assert.match(stdout, /open-terminal/);

    await assert.rejects(
        () => run(process.execPath, [CLI, "open"], { windowsHide: true }),
        (err) => {
            assert.equal(err.code, 1);
            assert.match(String(err.stderr), /Uso: idupi-desk open/);
            return true;
        },
    );
});

test("screen typed errors surface the code and the server message", () => {
    const codes = [
        "INVALID_KEY",
        "INVALID_TEXT",
        "INVALID_POINT",
        "INVALID_APP",
        "INVALID_BATCH",
        "INPUT_FAILED",
        "APP_FAILED",
        "APP_NOT_FOUND",
    ];
    for (const code of codes) {
        assert.equal(screenErrorText(code, "mensaje fijo del servidor"), `${code}: mensaje fijo del servidor`);
        const fallback = screenErrorText(code, "");
        assert.match(fallback, new RegExp(`^${code}: \\S`));
    }
    assert.equal(screenErrorText("COMPUTER_DENIED", "x"), null);
    assert.equal(screenErrorText("", "x"), null);
    assert.equal(screenErrorText(null, "x"), null);
});

test("present takes a template, a title, optional subtitle and one or more images", () => {
    assert.deepEqual(
        parseDeskArgs([
            "present",
            "--template", "idupi",
            "--title", "Mis fotos",
            "--images", "C:\idupi\media\a.jpg", "C:\idupi\media\b.jpg",
        ]),
        {
            command: "present",
            template: "idupi",
            title: "Mis fotos",
            images: ["C:\idupi\media\a.jpg", "C:\idupi\media\b.jpg"],
            notes: false,
        },
    );
    assert.deepEqual(
        parseDeskArgs([
            "present",
            "--title", "Resumen",
            "--template", "Corporativa 2026",
            "--subtitle", "Diciembre",
            "--notes",
            "--images", "C:\idupi\media\a.jpg",
        ]),
        {
            command: "present",
            template: "Corporativa 2026",
            title: "Resumen",
            subtitle: "Diciembre",
            images: ["C:\idupi\media\a.jpg"],
            notes: true,
        },
    );

    for (const argv of [
        ["present"],
        ["present", "--template", "idupi", "--title", "T"],
        ["present", "--template", "idupi", "--images", "C:\a.jpg"],
        ["present", "--title", "T", "--images", "C:\a.jpg"],
        ["present", "--template", "idupi", "--title", "T", "--images"],
        ["present", "--template", "idupi", "--title", "T", "--nope"],
    ]) {
        assert.equal(parseDeskArgs(argv).command, "error", JSON.stringify(argv));
        assert.ok(parseDeskArgs(argv).error, JSON.stringify(argv));
    }

    // Repeating --images appends: the agent may build the list in two calls.
    assert.deepEqual(
        parseDeskArgs([
            "present", "--template", "idupi", "--title", "T",
            "--images", "a", "--images", "b",
        ]).images,
        ["a", "b"],
    );
});

test("screen parses screenshot, pointer, keyboard and app commands", () => {
    assert.deepEqual(
        parseDeskArgs(["screen", "screenshot"]),
        { command: "screen", action: "screenshot", window: false, desktop: false },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "screenshot", "--window"]),
        { command: "screen", action: "screenshot", window: true, desktop: false },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "screenshot", "--desktop"]),
        { command: "screen", action: "screenshot", window: false, desktop: true },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "screenshot", "--monitor", "1"]),
        { command: "screen", action: "screenshot", window: false, desktop: false, monitor: 1 },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "click", "640", "360", "--right", "--double"]),
        { command: "screen", action: "click", x: 640, y: 360, right: true, double: true },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "move", "10", "20"]),
        { command: "screen", action: "move", x: 10, y: 20 },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "drag", "1", "2", "30", "40"]),
        { command: "screen", action: "drag", x1: 1, y1: 2, x2: 30, y2: 40 },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "type", "hola", "mundo"]),
        { command: "screen", action: "type", text: "hola mundo" },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "key", "ctrl+s"]),
        { command: "screen", action: "key", combo: "ctrl+s" },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "scroll", "-2", "3"]),
        { command: "screen", action: "scroll", dx: -2, dy: 3 },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "open-app", "Bloc", "de", "notas"]),
        { command: "screen", action: "open-app", name: "Bloc de notas" },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "windows"]),
        { command: "screen", action: "windows" },
    );
    assert.deepEqual(
        parseDeskArgs(["screen", "tabs"]),
        { command: "screen", action: "tabs" },
    );
    assert.equal(parseDeskArgs(["screen", "windows", "extra"]).command, "error");
    assert.equal(parseDeskArgs(["screen", "tabs", "brave"]).command, "error");
});

test("screen batch takes up to twenty JSON steps and nothing malformed", () => {
    const steps = [{ action: "click", x: 1, y: 2 }];
    assert.deepEqual(
        parseDeskArgs(["screen", "batch", JSON.stringify(steps)]),
        { command: "screen", action: "batch", steps },
    );
    const twenty = Array.from({ length: 20 }, () => ({ action: "move", x: 1, y: 1 }));
    assert.equal(parseDeskArgs(["screen", "batch", JSON.stringify(twenty)]).command, "screen");
    const twentyOne = Array.from({ length: 21 }, () => ({ action: "move", x: 1, y: 1 }));
    assert.equal(parseDeskArgs(["screen", "batch", JSON.stringify(twentyOne)]).command, "error");
});

test("screen refuses malformed coordinates, empty text and inline newlines", () => {
    const bad = [
        ["screen"],
        ["screen", "screenshot", "--fake"],
        ["screen", "screenshot", "--monitor"],
        ["screen", "screenshot", "--monitor", "-1"],
        ["screen", "screenshot", "--monitor", "a"],
        ["screen", "screenshot", "--window", "--desktop"],
        ["screen", "screenshot", "--desktop", "--monitor", "0"],
        ["screen", "click", "1"],
        ["screen", "click", "-1", "2"],
        ["screen", "click", "a", "2"],
        ["screen", "move", "1"],
        ["screen", "drag", "1", "2", "3"],
        ["screen", "type"],
        ["screen", "type", "a\nb"],
        ["screen", "key"],
        ["screen", "scroll", "0", "0"],
        ["screen", "scroll", "100", "0"],
        ["screen", "open-app"],
        ["screen", "batch", "[{"],
        ["screen", "batch", "{}"],
        ["screen", "voltear"],
    ];
    for (const argv of bad) {
        assert.equal(parseDeskArgs(argv).command, "error", JSON.stringify(argv));
    }
});

test("present refuses oversized titles and too many images before calling the server", () => {
    assert.equal(
        parseDeskArgs([
            "present", "--template", "idupi", "--title", "x".repeat(121),
            "--images", "C:\a.jpg",
        ]).command,
        "error",
    );
    const images = Array.from({ length: 41 }, (_, index) => `C:\i${index}.jpg`);
    assert.equal(
        parseDeskArgs(["present", "--template", "idupi", "--title", "T", "--images", ...images])
            .command,
        "error",
    );
});
