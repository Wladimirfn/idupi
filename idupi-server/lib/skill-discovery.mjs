// Bounded, containment-checked skill discovery for the /skill: commands.
//
// Identity is the frontmatter `name`, never the folder name: a skill moved to
// another folder keeps its command. The walk is bounded (depth + entries) and
// every SKILL.md must resolve inside its own skill folder, so a symlink or a
// `..` reference can never expose a file outside the skills tree.

import { existsSync, lstatSync, readdirSync, readFileSync, realpathSync, statSync } from "node:fs";
import { isAbsolute, join, relative, sep } from "node:path";

export const MAX_SKILL_DEPTH = 3;
export const MAX_SKILL_ENTRIES = 300;
export const MAX_SKILL_NAME_CHARS = 64;

const NAME_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;

/** True when [child] stays inside [root] after resolving `..` (no symlinks). */
export function withinRoot(root, child) {
    const rel = relative(root, child);
    return rel === "" || (rel !== ".." && !rel.startsWith(`..${sep}`) && !isAbsolute(rel));
}

/** True when the real path of [child] stays inside the real path of [root]. */
export function realPathWithin(root, child) {
    try {
        return withinRoot(realpathSync(root), realpathSync(child));
    } catch {
        return false;
    }
}

/** A name the command surface accepts: hyphen-case, bounded. */
export function normalizeSkillName(raw) {
    const name = String(raw ?? "").trim().toLowerCase();
    if (name.length === 0 || name.length > MAX_SKILL_NAME_CHARS) return "";
    return NAME_PATTERN.test(name) ? name : "";
}

/**
 * Reads the frontmatter fields the command surface needs. Folded (`>`) and
 * literal (`|`) blocks are joined; the first occurrence of a key wins.
 */
export function parseSkillFrontmatter(raw) {
    const lines = String(raw ?? "").split(/\r?\n/);
    if ((lines[0] ?? "").trim() !== "---") {
        return { name: "", description: "", fields: {}, multilineDescription: false };
    }
    let end = -1;
    for (let index = 1; index < lines.length; index += 1) {
        if (lines[index].trim() === "---") {
            end = index;
            break;
        }
    }
    if (end === -1) {
        return { name: "", description: "", fields: {}, multilineDescription: false };
    }
    const fields = {};
    let multilineDescription = false;
    for (let index = 1; index < end; index += 1) {
        const match = lines[index].match(/^([A-Za-z][A-Za-z0-9_-]*):\s*(.*)$/);
        if (!match) continue;
        const key = match[1];
        let value = match[2].trim();
        if (value === "" || value === ">" || value === "|") {
            const parts = [];
            for (let next = index + 1; next < end; next += 1) {
                if (/^\s+\S/.test(lines[next])) {
                    parts.push(lines[next].trim());
                } else if (lines[next].trim() === "") {
                    continue;
                } else {
                    break;
                }
            }
            value = (value === "|" ? parts.join("\n") : parts.join(" ")).trim();
            if (key === "description") multilineDescription = true;
        } else {
            value = value.replace(/^["']|["']$/g, "").trim();
        }
        if (fields[key] === undefined) fields[key] = value;
    }
    return {
        name: fields.name ?? "",
        description: fields.description ?? "",
        fields,
        multilineDescription,
    };
}

/**
 * Every SKILL.md under [root], up to [maxDepth] folder levels and
 * [maxEntries] filesystem entries.
 *
 * @param {{ root?: string, maxDepth?: number, maxEntries?: number }} [options]
 * @returns {Array<{ name: string, description: string, dir: string, file: string }>}
 */
export function discoverSkills({
    root,
    maxDepth = MAX_SKILL_DEPTH,
    maxEntries = MAX_SKILL_ENTRIES,
} = {}) {
    if (typeof root !== "string" || root.length === 0) return [];
    let rootReal;
    try {
        rootReal = realpathSync(root);
    } catch {
        return [];
    }

    const found = [];
    const seen = new Set();
    let visited = 0;

    const walk = (dir, depth) => {
        // depth counts folder levels below root: a skill at depth+1 is only
        // inspected while depth+1 <= maxDepth.
        if (depth >= maxDepth || visited >= maxEntries) return;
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
            // Dirent.isDirectory is false for a symlink: only real folders are
            // walked, so a link can never widen the tree.
            if (!entry.isDirectory()) continue;
            const full = join(dir, entry.name);
            if (!realPathWithin(rootReal, full)) continue;
            const skillFile = join(full, "SKILL.md");
            if (existsSync(skillFile)) {
                const fileReal = realpathSync(skillFile);
                // The file must live inside THIS skill folder, not merely the root.
                if (withinRoot(realpathSync(full), fileReal)) {
                    const parsed = parseSkillFrontmatter(readFileSync(skillFile, "utf8"));
                    const name = normalizeSkillName(parsed.name);
                    if (name && !seen.has(name)) {
                        seen.add(name);
                        found.push({
                            name,
                            description: parsed.description,
                            dir: realpathSync(full),
                            file: fileReal,
                        });
                    }
                }
            }
            walk(full, depth + 1);
        }
    };

    walk(rootReal, 0);
    return found;
}

/** Broken symlinks under [root], for the linter. */
export function brokenSymlinks(root, maxEntries = 2000) {
    const broken = [];
    let visited = 0;
    const walk = (dir) => {
        let entries;
        try {
            entries = readdirSync(dir, { withFileTypes: true });
        } catch {
            return;
        }
        for (const entry of entries) {
            if (visited >= maxEntries) return;
            visited += 1;
            const full = join(dir, entry.name);
            let stat;
            try {
                stat = lstatSync(full);
            } catch {
                continue;
            }
            if (stat.isSymbolicLink()) {
                try {
                    statSync(full);
                } catch {
                    broken.push(full);
                }
                continue;
            }
            if (stat.isDirectory()) walk(full);
        }
    };
    walk(root);
    return broken;
}
