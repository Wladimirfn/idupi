// Tests for the desk PC actions (G4a).
//
// open-terminal only accepts a registered project, open refuses UNC targets and
// missing files, the approved-command runner scrubs the server token and keeps
// its timeout, and the project terminal opener leaves the G1 agent wiring as an
// explicit TODO instead of inventing an agent table.

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, mkdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    blockedOpenExtension,
    createDeskCommandRunner,
    createProjectTerminalOpener,
    resolveOpenTarget,
    scrubDeskEnv,
} from "../lib/desk-actions.mjs";

async function makeDir(t) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-actions-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

test("http and https URLs are accepted, other schemes are paths", async (t) => {
    const dir = await makeDir(t);
    assert.deepEqual(
        resolveOpenTarget({ target: "https://example.com/x", cwd: dir }),
        { ok: true, kind: "url", value: "https://example.com/x" },
    );
    assert.equal(resolveOpenTarget({ target: "javascript:alert(1)", cwd: dir }).ok, false);
    assert.equal(resolveOpenTarget({ target: "file:///etc/passwd", cwd: dir }).ok, false);
});

test("only loopback URLs may carry a query or fragment (H2)", async (t) => {
    const dir = await makeDir(t);
    for (const target of [
        "http://localhost:8788/desk/?token=abc",
        "http://127.0.0.1:8788/desk/#token=abc",
        "http://[::1]:8788/terminal/?sid=t#x",
    ]) {
        const result = resolveOpenTarget({ target, cwd: dir });
        assert.equal(result.ok, true, target);
        assert.equal(result.kind, "url", target);
    }
    for (const target of [
        "https://example.com/search?q=token",
        "https://example.com/page#secret",
        "https://example.com/page?a=1#b",
        `https://example.com/${"ab12".repeat(16)}`,
        `https://${"c0ffee".repeat(6)}.example.com/`,
        `https://example.com/x/${"Zm9vYmFy_-".repeat(5)}`,
    ]) {
        const result = resolveOpenTarget({ target, cwd: dir });
        assert.equal(result.ok, false, target);
        assert.equal(result.code, "NEEDS_APPROVAL", target);
    }
    // A remote URL with neither a query nor a fragment stays allowed.
    assert.equal(
        resolveOpenTarget({ target: "https://example.com/nota.txt", cwd: dir }).ok,
        true,
    );
});

test("trusted opens skip the executable denylist and URL approval rules", async (t) => {
    const dir = await makeDir(t);
    await writeFile(join(dir, "programa.exe"), "x");
    const exe = resolveOpenTarget({ target: "programa.exe", cwd: dir, trusted: true });
    assert.equal(exe.ok, true);
    assert.equal(exe.kind, "path");
    const url = resolveOpenTarget({ target: "https://example.com/?q=1", cwd: dir, trusted: true });
    assert.equal(url.ok, true);
    // Stream syntax and UNC stay refused even with trust.
    assert.equal(resolveOpenTarget({ target: "nota.txt:oculto", cwd: dir, trusted: true }).ok, false);
    assert.equal(resolveOpenTarget({ target: "//host/share", cwd: dir, trusted: true }).ok, false);
});

test("executable, script and shortcut files are refused with BLOCKED_TYPE (H1)", async (t) => {
    const dir = await makeDir(t);
    for (const name of ["malo.exe", "trampa.LNK", "script.ps1", "instalar.msi", "app.jar"]) {
        await writeFile(join(dir, name), "x");
        const result = resolveOpenTarget({ target: name, cwd: dir });
        assert.equal(result.ok, false, name);
        assert.equal(result.code, "BLOCKED_TYPE", name);
        assert.match(result.reason, /idupi-desk run/, name);
    }

    // An ordinary document and a folder keep working, even a folder named .exe.
    await writeFile(join(dir, "nota.txt"), "hola");
    await mkdir(join(dir, "carpeta.exe"));
    assert.equal(resolveOpenTarget({ target: "nota.txt", cwd: dir }).ok, true);
    assert.equal(resolveOpenTarget({ target: "carpeta.exe", cwd: dir }).ok, true);
});

test("the blocked-extension check ignores case and trailing dots/spaces", () => {
    assert.equal(blockedOpenExtension("C:\\tmp\\MALO.EXE"), ".exe");
    assert.equal(blockedOpenExtension("C:\\tmp\\malo.exe."), ".exe");
    assert.equal(blockedOpenExtension("C:\\tmp\\malo.exe   "), ".exe");
    assert.equal(blockedOpenExtension("C:\\tmp\\malo.SETTINGCONTENT-MS"), ".settingcontent-ms");
    assert.equal(blockedOpenExtension("C:\\tmp\\nota.txt"), null);
    assert.equal(blockedOpenExtension("C:\\tmp\\nota.txt."), null);
});

test("NTFS alternate-stream syntax is refused beyond the drive letter (H1)", async (t) => {
    const dir = await makeDir(t);
    await writeFile(join(dir, "nota.txt"), "hola");
    const result = resolveOpenTarget({ target: "nota.txt:oculto", cwd: dir });
    assert.equal(result.ok, false);
    assert.equal(result.code, "BLOCKED_TYPE");
    // The drive colon of an absolute path is not stream syntax.
    assert.equal(resolveOpenTarget({ target: join(dir, "nota.txt"), cwd: dir }).ok, true);
});

test("local files and folders are resolved inside the working directory", async (t) => {
    const dir = await makeDir(t);
    await writeFile(join(dir, "nota.txt"), "hola");
    await mkdir(join(dir, "sub"));

    const file = resolveOpenTarget({ target: "nota.txt", cwd: dir });
    assert.equal(file.ok, true);
    assert.equal(file.kind, "path");
    assert.equal(file.value, join(dir, "nota.txt"));

    const folder = resolveOpenTarget({ target: "sub", cwd: dir });
    assert.equal(folder.ok, true);
    assert.equal(folder.kind, "path");
    assert.equal(folder.value, join(dir, "sub"));
});

test("UNC, missing and empty targets are refused", async (t) => {
    const dir = await makeDir(t);
    assert.equal(resolveOpenTarget({ target: "\\\\server\\share\\x", cwd: dir }).ok, false);
    assert.equal(resolveOpenTarget({ target: "//server/share/x", cwd: dir }).ok, false);
    assert.equal(resolveOpenTarget({ target: "no-existe.txt", cwd: dir }).ok, false);
    assert.equal(resolveOpenTarget({ target: "", cwd: dir }).ok, false);
});

test("open-project-terminal only accepts a registered project and creates a plain PTY", async (t) => {
    const projectDir = await makeDir(t);
    const created = [];
    const opened = [];
    const opener = createProjectTerminalOpener({
        projects: () => [
            { id: "proj-1", name: "Mi Proyecto", path: projectDir },
        ],
        createTerminal: async (input) => {
            created.push(input);
            return { id: "pty-1234", cwd: input.cwd };
        },
        openExternal: async (url) => opened.push(url),
        terminalPageUrl: () => "http://127.0.0.1:8788/terminal/",
    });

    const result = await opener({ projectId: "proj-1" });
    assert.equal(result.project.id, "proj-1");
    assert.equal(result.terminal.id, "pty-1234");
    assert.equal(result.agentApplied, false);
    assert.equal(result.agentId, null);
    assert.deepEqual(created.length, 1);
    // No agentId and no resolver: a plain shell in the project directory.
    assert.deepEqual(Object.keys(created[0]), ["cwd"]);
    assert.deepEqual(opened, ["http://127.0.0.1:8788/terminal/"]);
});

test("open-project-terminal launches the resolved agent and opens it on the PC", async (t) => {
    const projectDir = await makeDir(t);
    const created = [];
    const onPc = [];
    const opened = [];
    const opener = createProjectTerminalOpener({
        projects: () => [{ id: "proj-1", name: "Mi Proyecto", path: projectDir }],
        createTerminal: async (input) => {
            created.push(input);
            return { id: "pty-9", cwd: input.cwd };
        },
        resolveAgent: async (id) => (id === "claude" ? { argv: ["cmd.exe", "/k", "claude"] } : null),
        openOnPc: async (target) => onPc.push(target),
        openExternal: async (url) => opened.push(url),
        terminalPageUrl: () => "http://127.0.0.1:8788/terminal/",
    });

    const result = await opener({ projectId: "proj-1", agentId: "claude" });
    assert.equal(result.agentApplied, true);
    assert.equal(result.openedOnPc, true);
    assert.deepEqual(created[0].shell, ["cmd.exe", "/k", "claude"]);
    assert.deepEqual(onPc, [{ id: "pty-9", cwd: projectDir }]);
    assert.deepEqual(opened, []);

    await assert.rejects(
        opener({ projectId: "proj-1", agentId: "rm -rf" }),
        (err) => err.code === "UNKNOWN_AGENT",
    );
});

test("open-project-terminal falls back to the web page when the PC window fails", async (t) => {
    const projectDir = await makeDir(t);
    const opened = [];
    const opener = createProjectTerminalOpener({
        projects: () => [{ id: "proj-1", name: "Mi Proyecto", path: projectDir }],
        createTerminal: async (input) => ({ id: "pty-9", cwd: input.cwd }),
        openOnPc: async () => { throw new Error("no window"); },
        openExternal: async (url) => opened.push(url),
        terminalPageUrl: () => "http://127.0.0.1:8788/terminal/",
    });
    const result = await opener({ projectId: "proj-1" });
    assert.equal(result.openedOnPc, false);
    assert.deepEqual(opened, ["http://127.0.0.1:8788/terminal/"]);
});

test("open-project-terminal rejects unknown projects and missing directories", async (t) => {
    const dir = await makeDir(t);
    const opener = createProjectTerminalOpener({
        projects: () => [
            { id: "ok", name: "Ok", path: dir },
            { id: "gone", name: "Gone", path: join(dir, "no-existe") },
        ],
        createTerminal: async () => ({ id: "pty-1" }),
    });

    await assert.rejects(() => opener({ projectId: "nope" }), /project not found/);
    await assert.rejects(() => opener({ projectId: "gone" }), /not available/);
    assert.equal((await opener({ projectId: "ok" })).terminal.id, "pty-1");
});

test("the approved command runner scrubs the token and reports the exit code", async () => {
    let captured = null;
    const runner = createDeskCommandRunner({
        env: {
            PATH: "C:\\Windows",
            IDUPI_TOKEN: "secret",
            IDUPI_DESK_TOKEN: "other",
            IDUPI_PORT: "8799",
        },
        execImpl: (command, options, callback) => {
            captured = { command, options };
            callback(null, "salida\n", "");
        },
    });

    const result = await runner("dir", { cwd: "C:\\x" });
    assert.equal(captured.command, "dir");
    assert.equal(captured.options.cwd, "C:\\x");
    assert.equal(captured.options.env.IDUPI_TOKEN, undefined);
    assert.equal(captured.options.env.IDUPI_DESK_TOKEN, undefined);
    assert.equal(captured.options.env.IDUPI_PORT, "8799");
    assert.equal(captured.options.timeout, 60_000);
    assert.deepEqual(result, { exitCode: 0, output: "salida", timedOut: false });
});

test("the command runner marks a failed command without throwing", async () => {
    const runner = createDeskCommandRunner({
        execImpl: (command, options, callback) => {
            const error = new Error("exit 2");
            error.code = 2;
            callback(error, "", "boom");
        },
    });
    const result = await runner("falso", { cwd: "C:\\x" });
    assert.equal(result.exitCode, 2);
    assert.equal(result.output, "boom");
});

test("the command runner rejects empty commands and empty cwd", async () => {
    const runner = createDeskCommandRunner({ execImpl: () => {} });
    await assert.rejects(() => runner("  ", { cwd: "C:\\x" }), /command is required/);
    await assert.rejects(() => runner("dir", { cwd: "" }), /working directory is required/);
});

test("scrubDeskEnv removes every token-like key only", () => {
    const clean = scrubDeskEnv({
        IDUPI_TOKEN: "a",
        IDUPI_PHONE_TOKEN: "b",
        IDUPI_DESK_TOKEN: "c",
        IDUPI_PORT: "8788",
        PATH: "x",
    });
    assert.deepEqual(clean, { IDUPI_PORT: "8788", PATH: "x" });
});
