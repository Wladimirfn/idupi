// Tests for project-memory (G5e): directory/name matching (including
// worktree directories), the deterministic resume summary, ODD parsing, the
// Engram-down contract and the handoff observation write. A fake fetch stands
// in for the local Engram HTTP API; no network is touched.
//
// Run (from repo root):
//   node --test idupi-server/test/project-memory.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, mkdir, rm, writeFile, utimes } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    MAX_SUMMARY_CHARS,
    buildResumeSummary,
    canonicalRepoPath,
    extractGoalNextSteps,
    extractOddProgress,
    matchEngramProject,
    normalizeNameKey,
    readOddNextStep,
    resumeBrief,
    saveHandoffObservation,
} from "../lib/project-memory.mjs";

// --- helpers ---------------------------------------------------------------

function jsonResponse(payload, { ok = true, status = 200 } = {}) {
    return {
        ok,
        status,
        async json() {
            return payload;
        },
    };
}

/**
 * Fake Engram: `routes` maps a URL suffix (path + query) to a payload or a
 * function. Unlisted paths reject like an unreachable server.
 */
function fakeFetch(routes) {
    const calls = [];
    const impl = async (url) => {
        calls.push(String(url));
        for (const [pattern, handler] of Object.entries(routes)) {
            if (String(url).includes(pattern)) {
                const value = typeof handler === "function" ? await handler(url) : handler;
                if (value instanceof Error) throw value;
                return jsonResponse(value);
            }
        }
        throw new Error(`unexpected fetch: ${url}`);
    };
    impl.calls = calls;
    return impl;
}

const PROJECTS = {
    count: 2,
    projects: [
        {
            name: "ordenes-web",
            observation_count: 40,
            directories: ["c:/users/elmas/ordenes-web"],
        },
        {
            name: "sistema de mantención",
            observation_count: 4283,
            directories: [
                "c:/users/elmas/onedrive/escritorio/mis proyectos/sistema_de_mantencion-worktrees/c-iot-canales",
            ],
        },
    ],
};

// --- matching --------------------------------------------------------------

test("normalizeNameKey strips accents and separators", () => {
    assert.equal(normalizeNameKey("Sistema de Mantención"), "sistemademantencion");
    assert.equal(normalizeNameKey("sistema_de_mantencion"), "sistemademantencion");
    assert.equal(normalizeNameKey("Ordenes-Web"), "ordenesweb");
});

test("canonicalRepoPath collapses a worktree directory to its repo", () => {
    assert.equal(
        canonicalRepoPath("C:\\Users\\elmas\\OneDrive\\Escritorio\\Mis Proyectos\\Sistema_de_mantencion-worktrees\\c-iot-canales\\"),
        "c:/users/elmas/onedrive/escritorio/mis proyectos/sistema_de_mantencion",
    );
    assert.equal(canonicalRepoPath("c:/users/elmas/ordenes-web/"), "c:/users/elmas/ordenes-web");
    assert.equal(canonicalRepoPath(null), "");
});

test("matchEngramProject matches a worktree directory to its main repo", () => {
    const match = matchEngramProject(
        { id: "sm", name: "Sistema de Mantención", path: "C:/Users/elmas/Sistema_de_mantencion-worktrees/pg-a1a" },
        PROJECTS.projects,
    );
    assert.equal(match.name, "sistema de mantención");
});

test("matchEngramProject matches across separators and trailing slashes", () => {
    const match = matchEngramProject(
        { id: "ow", name: "Ordenes Web", path: "C:\\Users\\Elmas\\Ordenes-Web\\" },
        PROJECTS.projects,
    );
    assert.equal(match.name, "ordenes-web");
});

test("matchEngramProject falls back to the normalized name", () => {
    const match = matchEngramProject(
        { id: "sm", name: "sistema_de_mantencion", path: "D:/somewhere/else" },
        PROJECTS.projects,
    );
    assert.equal(match.name, "sistema de mantención");
});

test("matchEngramProject picks the candidate with most observations", () => {
    const candidates = [
        { name: "a", observation_count: 5, directories: ["c:/x/repo-worktrees/y"] },
        { name: "b", observation_count: 900, directories: ["c:/x/repo-worktrees/z"] },
    ];
    assert.equal(matchEngramProject({ path: "C:/x/repo" }, candidates).name, "b");
});

test("matchEngramProject answers null when nothing matches", () => {
    assert.equal(matchEngramProject({ name: "nope", path: "c:/nope" }, PROJECTS.projects), null);
    assert.equal(matchEngramProject({ name: "nope" }, []), null);
    assert.equal(matchEngramProject(null, PROJECTS.projects), null);
});

// --- ODD parsing -----------------------------------------------------------

test("extractOddProgress reads the next step and last progress line", () => {
    const text = [
        "# Feature 2.44",
        "",
        "## Progress",
        "- Step one done",
        "- Step two done",
        "",
        "## Next step",
        "Wire the resume route into the server chain",
        "",
    ].join("\n");
    const parsed = extractOddProgress(text);
    assert.equal(parsed.nextStep, "Wire the resume route into the server chain");
    assert.equal(parsed.lastProgress, "Step two done");
});

test("extractGoalNextSteps handles inline **Goal** and heading bullets", () => {
    const content = [
        "**Goal**: ship project doors",
        "",
        "## Next Steps",
        "- Resume any project",
        "- Hand off to its agent",
    ].join("\n");
    const parsed = extractGoalNextSteps(content);
    assert.equal(parsed.goal, "ship project doors");
    assert.deepEqual(parsed.nextSteps, ["Resume any project", "Hand off to its agent"]);
});

test("readOddNextStep reads the newest ODD document read-only", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-odd-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const tasks = join(dir, "odd", "tasks");
    await mkdir(tasks, { recursive: true });
    const older = join(tasks, "old.md");
    const newer = join(tasks, "new.md");
    await writeFile(older, "## Next step\nold goal\n");
    await writeFile(newer, "## Progress\nlatest progress\n\n## Next step\nhandoff it\n");
    await utimes(older, new Date("2026-01-01T00:00:00Z"), new Date("2026-01-01T00:00:00Z"));
    await utimes(newer, new Date("2026-06-01T00:00:00Z"), new Date("2026-06-01T00:00:00Z"));

    const parsed = readOddNextStep(dir);
    assert.equal(parsed.nextStep, "handoff it");
    assert.equal(parsed.lastProgress, "latest progress");
    assert.equal(readOddNextStep(join(dir, "missing")), null);
});

// --- summary ---------------------------------------------------------------

test("buildResumeSummary prefers goal + next step from observations", () => {
    const hits = [
        { title: "newest", content: "**Goal**: finish G5e\n**Next step**: run the suite" },
        { title: "older", content: "noise" },
    ];
    const summary = buildResumeSummary({ hits });
    assert.match(summary, /^Meta: finish G5e/);
    assert.match(summary, /Siguiente paso: run the suite/);
});

test("buildResumeSummary falls back to the newest observation titles", () => {
    const hits = [
        { title: "t-one", content: "plain", created_at: "2026-01-02T00:00:00Z" },
        { title: "t-two", content: "plain", created_at: "2026-01-03T00:00:00Z" },
    ];
    const summary = buildResumeSummary({ hits });
    assert.equal(summary, "Últimas notas: t-two; t-one");
});

test("buildResumeSummary stays within 700 chars", () => {
    const long = "x".repeat(2000);
    const summary = buildResumeSummary({ hits: [{ title: "t", content: long }] });
    assert.ok(summary.length <= MAX_SUMMARY_CHARS, `length ${summary.length}`);
});

test("buildResumeSummary uses the ODD next step when observations lack one", () => {
    const summary = buildResumeSummary({
        hits: [],
        odd: { nextStep: "open the door", lastProgress: "wired matching" },
    });
    assert.match(summary, /Siguiente paso: open the door/);
    assert.match(summary, /Último avance: wired matching/);
});

// --- resumeBrief -----------------------------------------------------------

test("resumeBrief answers the brief when Engram is up", async () => {
    const fetchImpl = fakeFetch({
        "/projects": PROJECTS,
        "/context?project=ordenes-web": { context: "## memory" },
        "/search?": [
            {
                id: 1,
                title: "session summary",
                content: "**Goal**: close feature 2.44\n## Next Steps\n- verify on phone",
                created_at: "2026-12-04T10:00:00Z",
            },
        ],
    });

    const brief = await resumeBrief(
        { id: "ow", name: "Ordenes Web", path: "C:/Users/elmas/Ordenes-Web" },
        { fetchImpl },
    );

    assert.equal(brief.available, true);
    assert.equal(brief.engramProject, "ordenes-web");
    assert.equal(brief.lastActivityAt, "2026-12-04T10:00:00Z");
    assert.deepEqual(brief.sources, ["engram"]);
    assert.match(brief.summary, /Meta: close feature 2\.44/);
});

test("resumeBrief answers { available: false } when Engram is down", async () => {
    const fetchImpl = async () => {
        throw new Error("ECONNREFUSED");
    };
    const brief = await resumeBrief({ name: "x", path: "c:/x" }, { fetchImpl });
    assert.deepEqual(brief, { available: false });
});

test("resumeBrief still works with no Engram match but an ODD document", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-odd-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    await mkdir(join(dir, "odd", "tasks"), { recursive: true });
    await writeFile(join(dir, "odd", "tasks", "f.md"), "## Next step\ncontinue here\n");

    const fetchImpl = fakeFetch({ "/projects": PROJECTS });
    const brief = await resumeBrief(
        { id: "unmatched", name: "unmatched", path: dir },
        { fetchImpl },
    );

    assert.equal(brief.available, true);
    assert.equal(brief.engramProject, null);
    assert.deepEqual(brief.sources, ["odd"]);
    assert.match(brief.summary, /Siguiente paso: continue here/);
});

// --- handoff observation ---------------------------------------------------

test("saveHandoffObservation creates a session then the observation", async () => {
    const seen = [];
    const fetchImpl = async (url, init) => {
        seen.push({ url: String(url), body: JSON.parse(init.body) });
        if (String(url).endsWith("/sessions")) return jsonResponse({ status: "created" }, { status: 201 });
        return jsonResponse({ status: "saved" }, { status: 201 });
    };

    const ok = await saveHandoffObservation({
        projectName: "ordenes-web",
        projectPath: "C:/Users/elmas/Ordenes-Web",
        request: "Let's advance project X",
        fetchImpl,
    });

    assert.equal(ok, true);
    assert.equal(seen.length, 2);
    assert.equal(seen[0].url.endsWith("/sessions"), true);
    assert.match(seen[0].body.id, /^ses_idupi_[0-9a-f]+$/);
    assert.equal(seen[0].body.project, "ordenes-web");
    assert.equal(seen[1].url.endsWith("/observations"), true);
    assert.equal(seen[1].body.session_id, seen[0].body.id);
    assert.equal(seen[1].body.title, "IDUPI handoff");
    assert.match(seen[1].body.content, /Let's advance project X/);
});

test("saveHandoffObservation answers false when Engram is down", async () => {
    const fetchImpl = async () => {
        throw new Error("down");
    };
    assert.equal(
        await saveHandoffObservation({ projectName: "p", request: "r", fetchImpl }),
        false,
    );
    assert.equal(await saveHandoffObservation({ projectName: "", fetchImpl }), false);
});
