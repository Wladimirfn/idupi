// Static wiring guards for the desk routes (G4a).
//
// The desk API can spawn commands and PTYs, so it MUST sit behind requireAuth,
// exactly like every other API module. The panel page is allowed before the
// token check but only because its route answers loopback clients only; this
// test pins that order in index.mjs so a future refactor cannot mount the desk
// API before the auth guard.
//
// The attachment upload is the one route with a 50 MB body cap; the guard must
// raise its limit for that exact path and nowhere else.

import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const SERVER_FILE = join(dirname(fileURLToPath(import.meta.url)), "..", "index.mjs");
const lines = readFileSync(SERVER_FILE, "utf8").split("\n");

/** 1-indexed line of the first line satisfying `pred`, or -1. */
function lineOf(pred) {
    const index = lines.findIndex(pred);
    return index < 0 ? -1 : index + 1;
}

const authLine = lineOf((line) => line.includes("if (!requireAuth(req, res)) return;"));
const deskApiLine = lineOf((line) => line.includes("if (await handleDeskRoute(req, res, pathname)) return;"));
const deskWebLine = lineOf((line) => line.includes("if (await handleDeskWebRoute(req, res, pathname)) return;"));
const terminalWebLine = lineOf((line) => line.includes("if (await handleTerminalWebRoute(req, res, pathname)) return;"));

test("the desk API is mounted after the bearer-token guard", () => {
    assert.notEqual(authLine, -1, "requireAuth call not found");
    assert.notEqual(deskApiLine, -1, "handleDeskRoute call not found");
    assert.ok(authLine < deskApiLine, `auth at ${authLine}, desk API at ${deskApiLine}`);
});

test("the desk page is served before the guard, next to the terminal page", () => {
    assert.notEqual(deskWebLine, -1, "handleDeskWebRoute call not found");
    assert.notEqual(terminalWebLine, -1, "handleTerminalWebRoute call not found");
    assert.ok(deskWebLine < authLine, `desk page at ${deskWebLine}, auth at ${authLine}`);
    // Both static pages answer before the token check; the loopback-only rule
    // inside each module is what keeps them off the LAN.
    assert.ok(Math.abs(deskWebLine - terminalWebLine) <= 3);
});

test("only the desk attachment path raises the body cap", () => {
    const source = lines.join("\n");
    assert.ok(source.includes("MAX_DESK_ATTACHMENT_BYTES + 64 * 1024"));
    assert.ok(source.includes('pathname.replace(/\\/+$/, "") === "/api/v1/desk/attachments"'));
    // The default guard still calls checkBodyLimits with the computed limit.
    assert.ok(source.includes("checkBodyLimits(req, requestBodyLimit(req))"));
});
