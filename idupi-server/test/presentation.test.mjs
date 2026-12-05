// Tests for presentation templates, the python-pptx builder and the delivery
// route (presentations F1).
//
// The builder test needs Python 3 with python-pptx; it skips with a clear
// message when this machine does not have it, and documents the requirement in
// idupi-server/docs/presentations.md.
//
// Run (from repo root):
//   node --test idupi-server/test/presentation.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { spawnSync } from "node:child_process";
import { mkdtemp, readFile, rm, writeFile, mkdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    BUILTIN_TEMPLATE_NAME,
    ensureBuiltinTemplate,
    listPresentationTemplates,
    normalizeTemplateName,
    resolvePresentationTemplate,
} from "../lib/presentation-templates.mjs";
import { createPresentationBuilder } from "../lib/presentation-builder.mjs";
import { createPresentationRoutes } from "../lib/presentation-routes.mjs";
import { createDeliveryRegistry } from "../lib/delivery-registry.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };
const PYTHON = process.env.IDUPI_PYTHON?.trim() || "python";

// One tiny valid PNG (1x1) reused as the two fixture images the builder embeds.
const PNG_1x1 = Buffer.from(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
    "base64",
);

async function makeTempDir(t, prefix) {
    const dir = await mkdtemp(join(tmpdir(), prefix));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

function hasPythonPptx() {
    const result = spawnSync(PYTHON, ["-c", "import pptx"], {
        windowsHide: true,
        timeout: 20_000,
    });
    return result.status === 0;
}

async function startServer(t, handler) {
    const server = http.createServer((req, res) => {
        const { pathname } = new URL(req.url || "/", "http://localhost");
        handler(req, res, pathname).then((handled) => {
            if (!handled) {
                res.writeHead(404, { "Content-Type": "application/json" });
                res.end(JSON.stringify({ error: "not handled" }));
            }
        });
    });
    await new Promise((resolve, reject) => {
        server.once("error", reject);
        server.listen(0, "127.0.0.1", resolve);
    });
    t.after(() => new Promise((resolve) => server.close(resolve)));
    const { port } = server.address();
    return { base: `http://127.0.0.1:${port}` };
}

// --- template lookup -------------------------------------------------------

test("template lookup ignores case, accents, spaces and punctuation", async (t) => {
    const dir = await makeTempDir(t, "idupi-templates-");
    await writeFile(join(dir, "Corporativa 2026.pptx"), "fake");
    await writeFile(join(dir, "idupi.pptx"), "fake");
    await writeFile(join(dir, "notas.txt"), "ignored");
    await mkdir(join(dir, "carpeta.pptx"));

    assert.equal(normalizeTemplateName("  CorpoRÁTIVA-2026 "), "corporativa2026");
    assert.deepEqual(listPresentationTemplates(dir), ["Corporativa 2026", "idupi"]);
    assert.equal(
        resolvePresentationTemplate(dir, "corporativa 2026")?.name,
        "Corporativa 2026",
    );
    assert.equal(resolvePresentationTemplate(dir, "CORPORATIVA_2026")?.name, "Corporativa 2026");
    assert.equal(resolvePresentationTemplate(dir, "idupi")?.name, "idupi");
    assert.equal(resolvePresentationTemplate(dir, "no existe"), null);
    assert.equal(resolvePresentationTemplate(dir, ""), null);
});

test("the built-in template is generated once when it is missing", async (t) => {
    const dir = await makeTempDir(t, "idupi-templates-");
    let generated = 0;
    const path = await ensureBuiltinTemplate(dir, {
        ensureBuiltinFile: async (target) => {
            generated += 1;
            await writeFile(target, "fake-pptx");
        },
    });

    assert.equal(path, join(dir, `${BUILTIN_TEMPLATE_NAME}.pptx`));
    assert.equal(generated, 1);
    assert.equal(
        resolvePresentationTemplate(dir, "idupi")?.path,
        path,
    );

    await ensureBuiltinTemplate(dir, {
        ensureBuiltinFile: async () => {
            generated += 1;
        },
    });
    assert.equal(generated, 1);
});

// --- builder ---------------------------------------------------------------

test("the builder makes a valid pptx with a title slide plus one slide per image", async (t) => {
    if (!hasPythonPptx()) {
        t.skip("python-pptx is not installed (pip install python-pptx)");
        return;
    }
    const dir = await makeTempDir(t, "idupi-presentation-");
    const templatesDir = join(dir, "templates");
    const images = [join(dir, "primera.png"), join(dir, "segunda.png")];
    await writeFile(images[0], PNG_1x1);
    await writeFile(images[1], PNG_1x1);
    const outPath = join(dir, "salida.pptx");
    const builder = createPresentationBuilder({
        templatesDir,
        python: PYTHON,
        log: silentLog,
    });

    const result = await builder.build({
        template: "idupi",
        title: "Presentación de prueba",
        subtitle: "Imágenes de WhatsApp",
        images,
        notes: true,
        outPath,
    });

    assert.equal(result.slides, 3);
    assert.equal(result.template, "idupi");
    assert.equal(result.name, "Presentación de prueba.pptx");

    const bytes = await readFile(outPath);
    assert.equal(bytes.subarray(0, 2).toString("latin1"), "PK");
    const raw = bytes.toString("latin1");
    assert.ok(raw.includes("ppt/presentation.xml"), "presentation.xml in the zip");
    assert.ok(raw.includes("ppt/slides/slide1.xml"));
    assert.ok(raw.includes("ppt/slides/slide2.xml"));
    assert.ok(raw.includes("ppt/slides/slide3.xml"));
    assert.ok(!raw.includes("ppt/slides/slide4.xml"));
    assert.ok(raw.includes("ppt/notesSlides/notesSlide1.xml"));
});

test("the builder refuses an unknown template and lists what exists", async (t) => {
    if (!hasPythonPptx()) {
        t.skip("python-pptx is not installed (pip install python-pptx)");
        return;
    }
    const dir = await makeTempDir(t, "idupi-presentation-");
    const templatesDir = join(dir, "templates");
    const image = join(dir, "foto.png");
    await writeFile(image, PNG_1x1);
    const builder = createPresentationBuilder({
        templatesDir,
        python: PYTHON,
        log: silentLog,
    });

    await assert.rejects(
        () => builder.build({
            template: "no existe",
            title: "T",
            images: [image],
            outPath: join(dir, "x.pptx"),
        }),
        (err) => {
            assert.equal(err.code, "UNKNOWN_TEMPLATE");
            assert.deepEqual(err.available, ["idupi"]);
            return true;
        },
    );
});

test("a missing python-pptx is reported as the documented requirement", async (t) => {
    const dir = await makeTempDir(t, "idupi-presentation-");
    const image = join(dir, "foto.png");
    await writeFile(image, PNG_1x1);
    const builder = createPresentationBuilder({
        templatesDir: join(dir, "templates"),
        run: async () => {
            throw new Error("error:No module named 'pptx'");
        },
        log: silentLog,
    });

    await assert.rejects(
        () => builder.build({
            template: "idupi",
            title: "T",
            images: [image],
            outPath: join(dir, "x.pptx"),
        }),
        (err) => {
            assert.equal(err.code, "PYTHON_MISSING");
            assert.match(err.message, /pip install/);
            return true;
        },
    );
});

// --- route and delivery ----------------------------------------------------

test("POST /api/v1/desk/presentations builds the deck and registers the delivery", async (t) => {
    const dir = await makeTempDir(t, "idupi-presentation-route-");
    const storeDir = join(dir, "deliveries");
    const workspaceRoot = join(dir, "desk");
    const registry = createDeliveryRegistry({ storeDir, log: silentLog });
    const deckBytes = Buffer.from("PK\u0003\u0004-deck");
    const builder = {
        async build({ outPath, title }) {
            await mkdir(join(outPath, ".."), { recursive: true });
            await writeFile(outPath, deckBytes);
            return { slides: 4, template: "idupi", path: outPath, name: `${title}.pptx` };
        },
    };
    const handler = createPresentationRoutes({
        builder,
        registry,
        workspaceRoot,
        now: () => new Date("2026-12-05T12:00:00Z"),
        log: silentLog,
    });
    const server = await startServer(t, handler);

    const response = await fetch(`${server.base}/api/v1/desk/presentations`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            template: "idupi",
            title: "Mis fotos",
            subtitle: "Resumen",
            images: [join(dir, "a.png"), join(dir, "b.png")],
            notes: true,
        }),
    });

    assert.equal(response.status, 201);
    const body = await response.json();
    assert.equal(body.slides, 4);
    assert.equal(body.template, "idupi");
    assert.match(body.delivery.id, /^dlv-[0-9a-f]{12}$/);
    assert.equal(body.delivery.name, "Mis fotos.pptx");
    assert.equal(body.delivery.kind, "file");
    assert.equal(body.delivery.size > 0, true);
    assert.equal(registry.list().length, 1);
    assert.deepEqual(await readFile(registry.filePath(body.delivery.id)), deckBytes);

    const unrelated = await handler({ method: "GET" }, {}, "/api/v1/desk/turns");
    assert.equal(unrelated, false);
});

test("the presentation route relays an unknown template with the available names", async (t) => {
    const dir = await makeTempDir(t, "idupi-presentation-route-");
    const registry = createDeliveryRegistry({ storeDir: join(dir, "deliveries"), log: silentLog });
    const builder = {
        async build() {
            const err = new Error("unknown template");
            err.code = "UNKNOWN_TEMPLATE";
            err.available = ["idupi", "corporativa"];
            throw err;
        },
    };
    const handler = createPresentationRoutes({
        builder,
        registry,
        workspaceRoot: join(dir, "desk"),
        log: silentLog,
    });
    const server = await startServer(t, handler);

    const response = await fetch(`${server.base}/api/v1/desk/presentations`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            template: "otra",
            title: "T",
            images: [join(dir, "a.png")],
        }),
    });

    assert.equal(response.status, 400);
    const body = await response.json();
    assert.equal(body.code, "UNKNOWN_TEMPLATE");
    assert.deepEqual(body.templates, ["idupi", "corporativa"]);
});
