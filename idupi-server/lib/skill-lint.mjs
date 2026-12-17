// Read-only skill linter (WP-05).
//
// Two profiles: `strict` for skills IDUPI owns (skills-bundle/) and
// `advisory` for global folders, so a third-party skill with extra frontmatter
// keys is reported without breaking the run. Both profiles fail closed when no
// SKILL.md could be parsed at all.
//
// Checks: frontmatter shape, local reference resolution, broken symlinks,
// duplicate names across roots and TODO/FIXME blocks.

import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, isAbsolute, join, resolve } from "node:path";

import {
    brokenSymlinks,
    normalizeSkillName,
    parseSkillFrontmatter,
} from "./skill-discovery.mjs";

export const STRICT = "strict";
export const ADVISORY = "advisory";
export const MAX_LINT_DEPTH = 6;
export const MAX_LINT_ENTRIES = 5000;
export const MAX_DESCRIPTION_TARGET = 160;
export const MAX_DESCRIPTION_HARD = 250;

/** Keys an IDUPI-owned skill may use at the top level of its frontmatter. */
export const STRICT_FRONTMATTER_KEYS = new Set([
    "name",
    "description",
    "license",
    "metadata",
    "allowed-tools",
    "compatibility",
]);

function issue(level, code, file, message) {
    return { level, code, file, message };
}

/** Markdown links to local files, minus fenced code blocks. */
export function localReferences(raw) {
    const text = String(raw ?? "").replace(/^ {0,3}(```|~~~)[\s\S]*?^ {0,3}\1\s*$/gm, "");
    const refs = [];
    const pattern = /\[[^\]]*\]\(\s*([^)\s]+)(?:\s+"[^"]*")?\s*\)/g;
    let match;
    while ((match = pattern.exec(text)) !== null) {
        const target = match[1];
        if (/^(?:[a-z][a-z0-9+.-]*:|\/\/|#)/i.test(target)) continue;
        if (isAbsolute(target) || /^[A-Za-z]:[\\/]/.test(target)) continue;
        refs.push(target.split(/[?#]/)[0]);
    }
    return refs.filter((target) => target.length > 0);
}

function skillFiles(root, maxDepth, maxEntries) {
    const files = [];
    let visited = 0;
    const walk = (dir, depth) => {
        if (depth > maxDepth || visited >= maxEntries) return;
        let entries;
        try {
            entries = readdirSync(dir, { withFileTypes: true });
        } catch {
            return;
        }
        entries.sort((left, right) => left.name.localeCompare(right.name));
        for (const entry of entries) {
            if (visited >= maxEntries) return;
            visited += 1;
            const full = join(dir, entry.name);
            let isDirectory = entry.isDirectory();
            if (!isDirectory && entry.isSymbolicLink()) {
                try {
                    isDirectory = statSync(full).isDirectory();
                } catch {
                    continue; // broken: reported separately
                }
            }
            if (isDirectory) {
                if (existsSync(join(full, "SKILL.md"))) {
                    files.push(join(full, "SKILL.md"));
                }
                walk(full, depth + 1);
            }
        }
    };
    walk(root, 0);
    return files;
}

/**
 * Lints [roots] and returns every issue.
 *
 * @param {Array<{ path: string, profile?: string, label?: string }>} roots
 * @param {{ maxDepth?: number, maxEntries?: number }} [options]
 * @returns {{ ok: boolean, skillCount: number, issues: object[] }}
 */
export function lintSkills(roots, { maxDepth = MAX_LINT_DEPTH, maxEntries = MAX_LINT_ENTRIES } = {}) {
    const issues = [];
    const seenNames = new Map();
    let skillCount = 0;

    for (const root of Array.isArray(roots) ? roots : []) {
        if (!root || typeof root.path !== "string" || root.path.length === 0) continue;
        const profile = root.profile === STRICT ? STRICT : ADVISORY;
        const level = (kind) => (profile === STRICT ? kind : "warning");

        for (const link of brokenSymlinks(root.path)) {
            issues.push(issue(level("error"), "broken-symlink", link, "the symlink target does not exist"));
        }

        for (const file of skillFiles(root.path, maxDepth, maxEntries)) {
            let raw;
            try {
                raw = readFileSync(file, "utf8");
            } catch {
                issues.push(issue(level("error"), "unreadable", file, "the skill file could not be read"));
                continue;
            }
            skillCount += 1;
            const dir = dirname(file);
            const parsed = parseSkillFrontmatter(raw);
            const name = normalizeSkillName(parsed.name);

            if (!name) {
                issues.push(issue(level("error"), "invalid-name", file, "name must be hyphen-case, lowercase and at most 64 characters"));
            } else if (seenNames.has(name)) {
                issues.push(issue(level("error"), "duplicate-name", file, `the name "${name}" is already used by ${seenNames.get(name)}`));
            } else {
                seenNames.set(name, file);
            }

            if (parsed.description.length === 0) {
                issues.push(issue(level("error"), "missing-description", file, "description is required"));
            }
            if (parsed.multilineDescription) {
                issues.push(issue(level("error"), "multiline-description", file, "description must be one physical line"));
            }
            if (parsed.description.length > MAX_DESCRIPTION_HARD) {
                issues.push(issue(level("error"), "description-too-long", file, `description exceeds ${MAX_DESCRIPTION_HARD} characters`));
            } else if (parsed.description.length > MAX_DESCRIPTION_TARGET) {
                issues.push(issue("warning", "description-long", file, `description exceeds the ${MAX_DESCRIPTION_TARGET}-character target`));
            }

            if (profile === STRICT) {
                for (const key of Object.keys(parsed.fields)) {
                    if (!STRICT_FRONTMATTER_KEYS.has(key)) {
                        issues.push(issue("error", "extra-frontmatter-key", file, `"${key}" must live under metadata`));
                    }
                }
            }

            const body = raw.replace(/^---[\s\S]*?\r?\n---\r?\n?/, "");
            if (/\b(?:TODO|FIXME|TBD)\b/.test(body)) {
                issues.push(issue(level("error"), "todo-block", file, "the skill still has a TODO/FIXME/TBD block"));
            }

            for (const target of localReferences(body)) {
                const resolved = resolve(dir, decodeURIComponent(target));
                if (!existsSync(resolved)) {
                    issues.push(issue(level("error"), "missing-reference", file, `reference not found: ${target}`));
                }
            }
        }
    }

    // Fail closed: a run that parsed nothing proves nothing about the skills.
    if (skillCount === 0) {
        issues.push(issue("error", "no-skills", "", "no SKILL.md was parsed; check the roots instead of trusting an empty run"));
    }

    return {
        ok: issues.every((entry) => entry.level !== "error"),
        skillCount,
        issues,
    };
}

/** Human-readable lines for the CLI and for tests. */
export function formatLintReport(result) {
    const lines = [`skills: ${result.skillCount}`, `result: ${result.ok ? "ok" : "failed"}`];
    for (const entry of result.issues) {
        const where = entry.file ? ` ${entry.file}` : "";
        lines.push(`  ${entry.level} ${entry.code}${where}: ${entry.message}`);
    }
    return lines.join("\n");
}
