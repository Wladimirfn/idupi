// Tests for the shared project registration core (P1).
//
// The disk is a fake: `stat` answers from an explicit map, so nothing here
// touches a real folder. The projects array and `save` are fakes too, which
// pins the dedupe rules without a server or a data file.

import test from "node:test";
import assert from "node:assert/strict";

import {
    normalizeProjectPath,
    projectBasename,
    projectSlug,
    registerProject,
} from "../lib/project-register.mjs";

const FOLDER = "C:\\Users\\elmas\\OneDrive\\Escritorio\\Mis proyectos\\Programa musica live.dj";

function world({ dirs = [], files = [] } = {}) {
    const known = new Map();
    const key = (value) => value.replace(/\//g, "\\").toLowerCase();
    for (const dir of dirs) known.set(key(dir), true);
    for (const file of files) known.set(key(file), false);
    return (path) => {
        const entry = known.get(key(path));
        if (entry === undefined) {
            const err = new Error("missing");
            err.code = "ENOENT";
            throw err;
        }
        return { isDirectory: () => entry };
    };
}

function harness(options) {
    const projects = [];
    const saves = [];
    return {
        projects,
        saves,
        run: (input) => registerProject(input, {
            projects,
            stat: world(options),
            save: () => saves.push(true),
        }),
    };
}

test("a path-only registration derives the folder name and id", () => {
    const h = harness({ dirs: [FOLDER] });
    const result = h.run({ path: FOLDER });

    assert.equal(result.ok, true);
    assert.equal(result.created, true);
    assert.equal(result.project.id, "programa_musica_live_dj");
    assert.equal(result.project.name, "Programa musica live.dj");
    assert.equal(result.project.path, FOLDER);
    assert.equal(result.project.isActive, false);
    assert.equal(h.projects.length, 1);
    assert.equal(h.saves.length, 1);
});

test("a quoted path is cleaned before it is checked and stored", () => {
    assert.equal(normalizeProjectPath(`"${FOLDER}"`), FOLDER);
    assert.equal(normalizeProjectPath(`'${FOLDER}'`), FOLDER);

    const h = harness({ dirs: [FOLDER] });
    const result = h.run({ path: `  "${FOLDER}\\"  ` });

    assert.equal(result.ok, true);
    assert.equal(result.project.path, FOLDER);
    assert.equal(result.project.name, "Programa musica live.dj");
});

test("trailing slashes are dropped", () => {
    assert.equal(normalizeProjectPath("C:\\proyectos\\api\\"), "C:\\proyectos\\api");
    assert.equal(normalizeProjectPath("C:\\proyectos\\api///"), "C:\\proyectos\\api");
    assert.equal(normalizeProjectPath("C:/proyectos/api/"), "C:/proyectos/api");

    const h = harness({ dirs: ["C:\\proyectos\\api"] });
    assert.equal(h.run({ path: "C:\\proyectos\\api\\" }).project.path, "C:\\proyectos\\api");
});

test("a drive root keeps its separator", () => {
    assert.equal(normalizeProjectPath("C:\\"), "C:\\");
    assert.equal(normalizeProjectPath("C:/"), "C:\\");
    assert.equal(normalizeProjectPath('"D:\\"'), "D:\\");
    assert.equal(projectBasename("C:\\"), "C:\\");

    const h = harness({ dirs: ["C:\\"] });
    const result = h.run({ path: "C:/" });
    assert.equal(result.ok, true);
    assert.equal(result.project.path, "C:\\");
    assert.equal(result.project.name, "C:\\");
    assert.ok(result.project.id.length > 0);
});

test("the same path updates the existing entry instead of duplicating it", () => {
    const h = harness({ dirs: [FOLDER] });
    const first = h.run({ path: FOLDER });
    const second = h.run({ path: FOLDER.toLowerCase(), name: "Otro Nombre" });

    assert.equal(second.ok, true);
    assert.equal(second.created, false);
    assert.equal(second.project.id, first.project.id);
    assert.equal(second.project.name, "Otro Nombre");
    assert.equal(h.projects.length, 1);
    assert.equal(h.saves.length, 2);
});

test("a missing folder is not found", () => {
    const h = harness();
    assert.deepEqual(h.run({ path: "C:\\no\\existe" }), { ok: false, kind: "not_found" });
    assert.equal(h.projects.length, 0);
    assert.equal(h.saves.length, 0);
});

test("a file is refused as not a directory", () => {
    const h = harness({ files: ["C:\\proyectos\\leame.txt"] });
    assert.deepEqual(h.run({ path: "C:\\proyectos\\leame.txt" }), { ok: false, kind: "not_directory" });
});

test("a blank path is missing", () => {
    const h = harness();
    assert.deepEqual(h.run({ path: "  " }), { ok: false, kind: "missing_path" });
    assert.deepEqual(h.run({}), { ok: false, kind: "missing_path" });
    assert.deepEqual(h.run({ path: '""' }), { ok: false, kind: "missing_path" });
});

test("a given name wins over the folder basename", () => {
    const h = harness({ dirs: ["C:\\proyectos\\carpeta"] });
    const result = h.run({ path: "C:\\proyectos\\carpeta", name: "  Nombre Elegido  " });

    assert.equal(result.project.name, "Nombre Elegido");
    assert.equal(result.project.id, "nombre_elegido");
});

test("slugs strip accents, collapse spaces and never end up empty", () => {
    assert.equal(projectSlug("Programación Música"), "programacion_musica");
    assert.equal(projectSlug("  Programa   musica  "), "programa_musica");
    assert.equal(projectSlug("+++"), "");
    assert.equal(projectSlug(undefined), "");

    const h = harness({ dirs: ["C:\\proyectos\\###"] });
    const result = h.run({ path: "C:\\proyectos\\###" });
    assert.match(result.project.id, /^project_[0-9a-f]{8}$/);
});

test("two different folders with the same name keep separate entries", () => {
    const first = "C:\\work\\app";
    const second = "D:\\other\\app";
    const h = harness({ dirs: [first, second] });
    const a = h.run({ path: first });
    const b = h.run({ path: second });

    assert.equal(a.ok, true);
    assert.equal(b.ok, true);
    assert.equal(b.created, true);
    assert.equal(a.project.id, "app");
    assert.match(b.project.id, /^app_[0-9a-f]{8}$/);
    assert.equal(h.projects.length, 2);
    assert.equal(h.projects[0].path, first);
});
