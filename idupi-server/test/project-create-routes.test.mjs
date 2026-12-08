// HTTP and unit tests for POST /api/v1/projects/create (round 2).
//
// A real http.Server on an ephemeral port wires the handler exactly as
// index.mjs does (minus auth), with a temporary projects root so no real
// folder is created. The default-root helper is tested with an injected env
// and home so it does not depend on the machine.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdir, mkdtemp, rm, stat } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";

import {
    createProjectCreateRoute,
    projectSlug,
    resolveProjectsRoot,
    uniqueProjectId,
    validateProjectName,
} from "../lib/project-create-routes.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

async function startHarness(t, { projects = [] } = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-project-create-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const root = join(dir, "Projects");
    const list = [...projects];
    let saves = 0;
    const handle = createProjectCreateRoute({
        projects: () => list,
        saveProjects: () => { saves += 1; },
        projectsRoot: () => root,
        log: silentLog,
    });
    const server = http.createServer(async (req, res) => {
        try {
            const pathname = new URL(req.url, "http://localhost").pathname;
            if (await handle(req, res, pathname)) return;
            res.writeHead(418);
            res.end();
        } catch (err) {
            if (!res.headersSent) res.writeHead(500);
            res.end(String((err && err.message) || err));
        }
    });
    await new Promise((resolveListen) => server.listen(0, "127.0.0.1", resolveListen));
    const base = `http://127.0.0.1:${server.address().port}`;
    t.after(async () => {
        server.closeAllConnections?.();
        await new Promise((resolveClose) => server.close(resolveClose));
    });
    return { base, root, list, saves: () => saves };
}

function postCreate(base, body) {
    return fetch(base + "/api/v1/projects/create", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: typeof body === "string" ? body : JSON.stringify(body),
    });
}

test("POST /api/v1/projects/create creates the folder and registers it", async (t) => {
    const h = await startHarness(t);

    const res = await postCreate(h.base, { name: "Mi App" });
    assert.equal(res.status, 201);
    const body = await res.json();
    assert.equal(body.project.id, "mi_app");
    assert.equal(body.project.name, "Mi App");
    assert.equal(body.project.path, join(h.root, "Mi App"));
    assert.equal(body.project.isActive, false);
    assert.equal((await stat(body.project.path)).isDirectory(), true);
    assert.equal(h.list.length, 1);
    assert.equal(h.saves(), 1);
});

test("name validation rejects separators, '..' and over 64 chars", () => {
    for (const bad of ["", "   ", "a/b", "a\\b", "..", "a..b", ".", 42, "x".repeat(65), "a\u0000b"]) {
        assert.throws(() => validateProjectName(bad), (error) => {
            assert.equal(error.code, "INVALID_NAME");
            return true;
        }, `expected ${JSON.stringify(bad)} to be rejected`);
    }
    assert.equal(validateProjectName("  Mi App  "), "Mi App");
    assert.equal(validateProjectName("x".repeat(64)), "x".repeat(64));
});

test("invalid names answer 400 and create nothing", async (t) => {
    const h = await startHarness(t);
    for (const bad of ["", "a/b", "a\\b", "..", "x".repeat(65)]) {
        const res = await postCreate(h.base, { name: bad });
        assert.equal(res.status, 400, `name=${JSON.stringify(bad)}`);
        assert.equal((await res.json()).code, "INVALID_NAME");
    }
    assert.equal(h.list.length, 0);
    assert.equal(h.saves(), 0);
});

test("an existing folder answers 409 and registers nothing", async (t) => {
    const h = await startHarness(t);
    await mkdir(h.root, { recursive: true });
    await mkdir(join(h.root, "Repetido"));

    const res = await postCreate(h.base, { name: "Repetido" });
    assert.equal(res.status, 409);
    assert.equal((await res.json()).code, "EXISTS");
    assert.equal(h.list.length, 0);
    assert.equal(h.saves(), 0);
});

test("a colliding slug gets a unique id", async (t) => {
    const h = await startHarness(t, {
        projects: [{ id: "mi_app", name: "Otro", path: "C:\\otro" }],
    });

    const res = await postCreate(h.base, { name: "Mi App" });
    assert.equal(res.status, 201);
    const body = await res.json();
    assert.equal(body.project.id, "mi_app_2");
    assert.equal(h.list.length, 2);
});

test("the projects root is the setting or %USERPROFILE%\\Projects", () => {
    const home = join("C:", "Users", "owner");
    assert.equal(resolveProjectsRoot({ env: {}, home }), join(home, "Projects"));
    assert.equal(
        resolveProjectsRoot({ env: { IDUPI_PROJECTS_ROOT: "D:\\Work" }, home }),
        resolve("D:\\Work"),
    );
    assert.equal(
        resolveProjectsRoot({ env: { IDUPI_PROJECTS_ROOT: "  " }, home }),
        join(home, "Projects"),
    );
});

test("wrong methods answer 405 with an Allow header", async (t) => {
    const h = await startHarness(t);
    const res = await fetch(h.base + "/api/v1/projects/create");
    assert.equal(res.status, 405);
    assert.equal(res.headers.get("allow"), "POST");
    await res.arrayBuffer();
});

test("slugs and folder creation are deterministic", () => {
    assert.equal(projectSlug("Mi App"), "mi_app");
    assert.equal(projectSlug("  ---  "), "project");
    assert.equal(uniqueProjectId([], "a"), "a");
    assert.equal(uniqueProjectId([{ id: "a" }, { id: "a_2" }], "a"), "a_3");
});
