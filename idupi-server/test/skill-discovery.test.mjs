// Tests for the bounded /skill: discovery (WP-05).

import test from "node:test";
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    discoverSkills,
    normalizeSkillName,
    parseSkillFrontmatter,
    realPathWithin,
    withinRoot,
} from "../lib/skill-discovery.mjs";

function tempRoot(t) {
    const dir = mkdtempSync(join(tmpdir(), "idupi-skill-discovery-"));
    t.after(() => rmSync(dir, { recursive: true, force: true }));
    return dir;
}

function writeSkill(dir, folder, frontmatter, body = "Instructions.") {
    const skillDir = join(dir, ...folder.split("/"));
    mkdirSync(skillDir, { recursive: true });
    writeFileSync(
        join(skillDir, "SKILL.md"),
        `---\n${frontmatter}\n---\n\n${body}\n`,
        "utf8",
    );
    return skillDir;
}

test("the command name comes from frontmatter, not the folder", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "folder-a", 'name: real-name\ndescription: "Trigger: x. Do y."');

    const skills = discoverSkills({ root });
    assert.equal(skills.length, 1);
    assert.equal(skills[0].name, "real-name");
});

test("nested skills are discovered within the depth bound", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "group/sub/deep", 'name: deep-skill\ndescription: "Trigger: deep."');
    writeSkill(root, "group/sub/deep/too-far", 'name: too-far\ndescription: "Trigger: far."');

    const skills = discoverSkills({ root, maxDepth: 3 });
    assert.deepEqual(skills.map((skill) => skill.name), ["deep-skill"]);
});

test("a duplicate name is listed once", (t) => {
    const root = tempRoot(t);
    writeSkill(root, "one", 'name: same\ndescription: "Trigger: a."');
    writeSkill(root, "two", 'name: same\ndescription: "Trigger: b."');

    const skills = discoverSkills({ root });
    assert.equal(skills.length, 1);
    assert.equal(skills[0].name, "same");
});

test("a SKILL.md that resolves outside its folder is refused", (t) => {
    const root = tempRoot(t);
    const outside = join(tempRoot(t), "outside.md");
    writeFileSync(outside, '---\nname: escaped\ndescription: "Trigger: x."\n---\n', "utf8");
    const skillDir = join(root, "sneaky");
    mkdirSync(skillDir, { recursive: true });
    try {
        symlinkSync(outside, join(skillDir, "SKILL.md"), "file");
    } catch (err) {
        t.skip(`symlinks unavailable: ${err.code}`);
        return;
    }

    assert.deepEqual(discoverSkills({ root }), []);
});

test("containment helpers reject parent traversal", () => {
    const root = join("C:", "skills", "root");
    assert.equal(withinRoot(root, join(root, "child", "SKILL.md")), true);
    assert.equal(withinRoot(root, join(root, "..", "outside.md")), false);
    assert.equal(realPathWithin(process.cwd(), join(process.cwd(), "README.md")), true);
    assert.equal(realPathWithin(process.cwd(), join(process.cwd(), "..")), false);
});

test("frontmatter parsing handles folded descriptions and rejects bad names", () => {
    const folded = parseSkillFrontmatter('---\nname: my-skill\ndescription: >\n  Trigger: a.\n  Do b.\n---\n');
    assert.equal(folded.name, "my-skill");
    assert.equal(folded.description, "Trigger: a. Do b.");
    assert.equal(folded.multilineDescription, true);

    assert.equal(normalizeSkillName("my-skill"), "my-skill");
    assert.equal(normalizeSkillName("My Skill"), "");
    assert.equal(normalizeSkillName("-leading"), "");
    assert.equal(normalizeSkillName("x".repeat(65)), "");
});
