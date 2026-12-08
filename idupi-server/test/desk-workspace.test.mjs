// Tests for the desk workspace and attachment store (G4a).
//
// Names are the upload surface, so they get the adversarial cases: traversal,
// Windows device names, reserved characters, length and empty input. The store
// then proves the bytes live under its own directory with an opaque prefix and
// the 50 MB cap is decided from the bytes, not from a header.

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, readdir, rm, stat } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    MAX_DESK_ATTACHMENT_BYTES,
    MAX_DESK_ATTACHMENT_NAME_CHARS,
    attachmentKind,
    createDeskAttachmentStore,
    sanitizeAttachmentName,
} from "../lib/desk-workspace.mjs";

const silentLog = { warn() {} };

async function makeDir(t) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-attachments-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

test("traversal and absolute names collapse to one harmless file name", () => {
    assert.equal(sanitizeAttachmentName("../../etc/passwd"), "passwd");
    assert.equal(sanitizeAttachmentName("..\\..\\Windows\\system32\\cmd.exe"), "cmd.exe");
    assert.equal(sanitizeAttachmentName("C:\\Users\\owner\\secreto.txt"), "secreto.txt");
    assert.equal(sanitizeAttachmentName("/tmp/x.png"), "x.png");
    assert.equal(sanitizeAttachmentName(".."), "archivo");
    assert.equal(sanitizeAttachmentName("..."), "archivo");
    assert.equal(sanitizeAttachmentName(""), "archivo");
    assert.equal(sanitizeAttachmentName(null), "archivo");
});

test("reserved characters and Windows device names are neutralized", () => {
    assert.equal(sanitizeAttachmentName("a<b>c:d\"e|f?g*h.txt"), "abcdefgh.txt");
    assert.equal(sanitizeAttachmentName("in\u0000voice\u001f.txt"), "invoice.txt");
    assert.equal(sanitizeAttachmentName("  spaced   name  .txt  "), "spaced name.txt");
    assert.match(sanitizeAttachmentName("CON.txt"), /^archivo-CON\.txt$/);
    assert.match(sanitizeAttachmentName("lpt1"), /^archivo-lpt1$/);
    assert.equal(sanitizeAttachmentName("informe final.pdf"), "informe final.pdf");
    assert.equal(sanitizeAttachmentName("foto-ñandú.jpeg"), "foto-ñandú.jpeg");
});

test("long names keep the extension and fit the cap", () => {
    const name = `${"x".repeat(300)}.tar.gz`;
    const clean = sanitizeAttachmentName(name);
    assert.ok(clean.length <= MAX_DESK_ATTACHMENT_NAME_CHARS, String(clean.length));
    assert.ok(clean.endsWith(".gz"), clean);
});

test("attachment kind is image, text or file", () => {
    assert.equal(attachmentKind("foto.PNG"), "image");
    assert.equal(attachmentKind("notas.md"), "text");
    assert.equal(attachmentKind("data.bin", "application/octet-stream"), "file");
    assert.equal(attachmentKind("sin-extension", "image/jpeg"), "image");
    assert.equal(attachmentKind("sin-extension", "text/plain"), "text");
});

test("store writes under its directory with the id prefix and returns an id", async (t) => {
    const dir = await makeDir(t);
    const store = createDeskAttachmentStore({ dataDir: dir, log: silentLog });

    const info = store.save({ name: "../nota.txt", bytes: Buffer.from("hola") });
    assert.match(info.id, /^att-[0-9a-f]{12}$/);
    assert.equal(info.name, "nota.txt");
    assert.equal(info.size, 4);
    assert.equal(info.kind, "text");

    const names = await readdir(join(dir, "desk", "attachments"));
    assert.deepEqual(names, [`${info.id}-nota.txt`]);

    const found = store.get(info.id);
    assert.equal(found.path, join(dir, "desk", "attachments", `${info.id}-nota.txt`));
    assert.equal(await readFile(found.path, "utf8"), "hola");
});

test("a fresh store resolves an attachment by its on-disk prefix", async (t) => {
    const dir = await makeDir(t);
    const first = createDeskAttachmentStore({ dataDir: dir, log: silentLog });
    const info = first.save({ name: "foto.jpg", bytes: Buffer.from([1, 2, 3]) });

    const second = createDeskAttachmentStore({ dataDir: dir, log: silentLog });
    const found = second.get(info.id);
    assert.equal(found.name, "foto.jpg");
    assert.equal(found.kind, "image");
    assert.equal(found.size, 3);
});

test("empty, oversized and unknown attachments are refused", async (t) => {
    const dir = await makeDir(t);
    const store = createDeskAttachmentStore({ dataDir: dir, maxBytes: 8, log: silentLog });

    assert.throws(() => store.save({ name: "vacio.txt", bytes: Buffer.alloc(0) }), /empty/);
    assert.throws(() => store.save({ name: "grande.txt", bytes: Buffer.alloc(9) }), /exceeds/);
    assert.equal(store.get("att-ffffffffffff"), null);
    assert.equal(store.get("../x"), null);

    const info = store.save({ name: "ok.txt", bytes: Buffer.from("12345678") });
    assert.equal(info.size, 8);
    const path = store.get(info.id).path;
    assert.equal((await stat(path)).size, 8);
});

test("the default cap is 50 MB", () => {
    assert.equal(MAX_DESK_ATTACHMENT_BYTES, 50 * 1024 * 1024);
});
