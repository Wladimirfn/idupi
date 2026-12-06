// Static contract for the panel's ready handshake and composer draft (R6).
// The page is a plain script served as an asset; the runtime behaviour lives in
// app.js, so these assertions pin the shell-facing messages it must send.

import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const WEB = join(dirname(fileURLToPath(import.meta.url)), "..", "web", "desk");
const app = await readFile(join(WEB, "app.js"), "utf8");

test("the panel reports ready with the server boot id after its first snapshot", () => {
    assert.match(app, /window\.idupiPanelMessage\(JSON\.stringify\(\{ type: "ready", boot: serverBootId \}\)\)/);
    assert.match(app, /serverBootId = typeof data\.bootId === "string" \? data\.bootId : ""/);
    assert.match(app, /if \(readySent \|\| typeof window\.idupiPanelMessage !== "function"\) return/);
});

test("the composer draft survives a forced reload and clears on send", () => {
    assert.match(app, /window\.sessionStorage\.setItem\(DRAFT_KEY, text\)/);
    assert.match(app, /window\.sessionStorage\.removeItem\(DRAFT_KEY\)/);
    assert.match(app, /window\.addEventListener\("pagehide", saveDraft\)/);
    assert.match(app, /window\.addEventListener\("beforeunload", saveDraft\)/);
    assert.match(app, /restoreDraft\(\);/);
    assert.match(app, /inputEl\.value = "";\s*\n\s*clearDraft\(\);/);
});
