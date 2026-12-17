// Tests for the read-only skill linter (WP-05): strict vs advisory, broken
// symlinks, duplicate names, TODO blocks, missing references and fail-closed.

import test from "node:test";
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, unlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { ADVISORY, STRICT, lintSkills } from "../lib/skill-lint.mjs";

function tempRoot(t) {
    const dir = mkdtempSync(join(tmpdir(), "idupi-skill-lint-"));
    t.after(() => rmSync(dir, { recursive: true, force: true }));
    return dir;
}

function writeSkill(root, folder, { frontmatter, body = "Follow the steps." } = {}) {
    const skillDir = join(root, ...folder.split("/"));
    mkdirSync(skillDir, { recursive: true });
    const fm = frontmatter ?? 'name: good-skill\ndescription: "Trigger: test. Does the thing."';
    writeFileSync(join(skillDir, "SKILL.md"), `---\n${fm}\n---\n\n${body}\n`, "utf8");
    return skillDir;
}

function codes(result) {
    return result.issues.map((entry) => entry.code);
}

test("a clean skill passes both profiles", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "clean");
    for (const profile of [STRICT, ADVISORY]) {
        const result = lintSkills([{ path: root, profile }]);
        assert.equal(result.ok, true, profile);
        assert.equal(result.skillCount, 1);
        assert.deepEqual(result.issues, []);
    }
});

test("third-party frontmatter keys fail strict and only warn advisory", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "third-party", {
        frontmatter: 'name: third-party\ndescription: "Trigger: x."\ncategory: development\nrisk: safe',
    });

    const strict = lintSkills([{ path: root, profile: STRICT }]);
    assert.equal(strict.ok, false);
    assert.equal(codes(strict).filter((code) => code === "extra-frontmatter-key").length, 2);

    const advisory = lintSkills([{ path: root, profile: ADVISORY }]);
    assert.equal(advisory.ok, true);
    assert.equal(advisory.issues.some((entry) => entry.code === "extra-frontmatter-key"), false);
});

test("a broken symlink is an error strict and a warning advisory", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "linked");
    // A file symlink needs developer mode on Windows; a directory junction
    // does not, so the broken-link branch is still exercised there.
    const target = join(root, "target.txt");
    writeFileSync(target, "x", "utf8");
    let link = join(root, "broken-link");
    try {
        symlinkSync(target, link, "file");
    } catch {
        link = join(root, "broken-junction");
        const targetDir = join(root, "target-dir");
        mkdirSync(targetDir);
        try {
            symlinkSync(targetDir, link, "junction");
        } catch (err) {
            t.skip(`symlinks unavailable: ${err.code}`);
            return;
        }
        rmSync(targetDir, { recursive: true, force: true });
    }
    if (link.endsWith("broken-link")) unlinkSync(target);

    const strict = lintSkills([{ path: root, profile: STRICT }]);
    assert.equal(strict.ok, false);
    assert.ok(codes(strict).includes("broken-symlink"));

    const advisory = lintSkills([{ path: root, profile: ADVISORY }]);
    assert.equal(advisory.ok, true);
    assert.ok(advisory.issues.some((entry) => entry.code === "broken-symlink" && entry.level === "warning"));
});

test("duplicate names across folders are reported", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "one", { frontmatter: 'name: same\ndescription: "Trigger: a."' });
    writeSkill(root, "two", { frontmatter: 'name: same\ndescription: "Trigger: b."' });

    const strict = lintSkills([{ path: root, profile: STRICT }]);
    assert.equal(strict.ok, false);
    assert.ok(codes(strict).includes("duplicate-name"));

    const advisory = lintSkills([{ path: root, profile: ADVISORY }]);
    assert.equal(advisory.ok, true, "advisory downgrades the duplicate to a warning");
});

test("TODO blocks fail strict", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "unfinished", { body: "Step one.\nTODO: finish the rest." });

    const strict = lintSkills([{ path: root, profile: STRICT }]);
    assert.equal(strict.ok, false);
    assert.ok(codes(strict).includes("todo-block"));
});

test("a missing local reference fails strict", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "with-ref", { body: "Read [the guide](references/missing.md) first." });

    const strict = lintSkills([{ path: root, profile: STRICT }]);
    assert.equal(strict.ok, false);
    assert.ok(codes(strict).includes("missing-reference"));
});

test("a multiline description fails strict", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "folded", { frontmatter: "name: folded\ndescription: >\n  Trigger: a.\n  Do b." });

    const strict = lintSkills([{ path: root, profile: STRICT }]);
    assert.equal(strict.ok, false);
    assert.ok(codes(strict).includes("multiline-description"));
});

test("zero parsed skills fail closed in both profiles", (t) => {
    const root = tempRoot(t);
    for (const profile of [STRICT, ADVISORY]) {
        const result = lintSkills([{ path: root, profile }]);
        assert.equal(result.ok, false, profile);
        assert.equal(result.skillCount, 0);
        assert.deepEqual(codes(result), ["no-skills"]);
    }
});
