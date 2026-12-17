#!/usr/bin/env node
// Read-only skill linter (WP-05).
//
//   node scripts/skill-lint.mjs [--strict <dir>]... [--advisory <dir>]... [--json]
//
// With no root it uses skills-bundle/ (strict, when present) plus the global
// skill folders (advisory). Exit code 1 means at least one error.

import { existsSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";

import {
    ADVISORY,
    STRICT,
    formatLintReport,
    lintSkills,
} from "../idupi-server/lib/skill-lint.mjs";

const USAGE = "uso: node scripts/skill-lint.mjs [--strict <dir>]... [--advisory <dir>]... [--json]";

function parseArgs(argv) {
    const roots = [];
    let json = false;
    for (let index = 0; index < argv.length; index += 1) {
        const arg = argv[index];
        if (arg === "--json") {
            json = true;
            continue;
        }
        if (arg === "--strict" || arg === "--advisory") {
            const path = argv[index + 1];
            if (!path) {
                console.error(`${USAGE}\nfalta la carpeta para ${arg}`);
                process.exit(2);
            }
            index += 1;
            roots.push({ path: resolve(path), profile: arg === "--strict" ? STRICT : ADVISORY });
            continue;
        }
        console.error(USAGE);
        process.exit(2);
    }
    if (roots.length === 0) {
        const own = resolve("skills-bundle");
        if (existsSync(own)) roots.push({ path: own, profile: STRICT });
        for (const dir of [
            join(homedir(), ".pi", "agent", "skills"),
            join(homedir(), ".claude", "skills"),
            join(homedir(), ".config", "opencode", "skills"),
        ]) {
            if (existsSync(dir)) roots.push({ path: dir, profile: ADVISORY });
        }
    }
    return { roots, json };
}

const { roots, json } = parseArgs(process.argv.slice(2));
const result = lintSkills(roots);
console.log(json ? JSON.stringify(result, null, 2) : formatLintReport(result));
process.exit(result.ok ? 0 : 1);
