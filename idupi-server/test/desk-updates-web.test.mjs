// Desk "Actualizaciones" tab (T4, S6/S8): the static shell must carry the tab,
// the badge, the panel controls and the wiring into the updates API and SSE.
// The pure decisions live in ui-state.mjs and are tested in desk-ui-state.

import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const WEB = join(dirname(fileURLToPath(import.meta.url)), "..", "web", "desk");
const [html, app, css] = await Promise.all(
    ["index.html", "app.js", "app.css"].map((name) => readFile(join(WEB, name), "utf8")),
);

test("the updates tab starts hidden with a badge next to Avisos (S6)", () => {
    assert.match(html, /id="tab-updates" class="tab" role="tab" type="button" data-tab="updates"/);
    assert.match(html, /aria-controls="panel-updates"[^>]*hidden/);
    assert.match(html, />Actualizaciones</);
    assert.match(html, /id="updates-badge" class="badge" aria-hidden="true" hidden/);
    assert.ok(html.indexOf('id="tab-notices"') < html.indexOf('id="tab-updates"'));
    assert.ok(html.indexOf('id="tab-updates"') < html.indexOf('id="tab-projects"'));
});

test("the panel offers refresh, auto-update, multi-select apply and the job view (S6)", () => {
    assert.match(html, /id="panel-updates" class="tab-panel scroll-panel" role="tabpanel" aria-labelledby="tab-updates"[^>]*hidden/);
    assert.match(html, /id="updates-refresh"[^>]*>[\s\S]{0,80}Buscar actualizaciones/);
    assert.match(html, /Actualizar automáticamente \(solo compatibles\)/);
    assert.match(html, /id="updates-auto"[^>]*type="checkbox"/);
    assert.match(html, /id="updates-list" class="feed"/);
    assert.match(html, />Aplicar seleccionadas</);
    assert.match(html, /id="updates-job"/);
    assert.match(html, /id="updates-empty"[^>]*hidden/);
});

test("app wiring: live badge from snapshot and SSE, encoded item paths and 2 s polling", () => {
    assert.match(app, /event === "updates"/);
    assert.match(app, /data\.updates/);
    assert.match(app, /updatesTab\.hidden/);
    assert.match(app, /item\.updateAvailable === true \|\| item\.status === "broken"/);
    assert.match(app, /\/api\/v1\/updates"/);
    assert.match(app, /\/api\/v1\/updates\/refresh"/);
    assert.match(app, /\/api\/v1\/updates\/apply"/);
    assert.match(app, /\/api\/v1\/updates\/settings"/);
    assert.match(app, /"\/api\/v1\/updates\/" \+ encodeURIComponent\(item\.id\) \+ "\/notes"/);
    assert.match(app, /"\/api\/v1\/updates\/" \+ encodeURIComponent\(item\.id\) \+ "\/summary"/);
    assert.match(app, /"\/api\/v1\/updates\/jobs\/" \+ encodeURIComponent\(/);
    assert.match(app, /pollUpdateSummary|UPDATE_POLL_MS/);
    assert.match(app, /2000/);
    assert.match(app, /"Ver novedades"/);
    assert.match(app, /"Resumir"/);
    assert.match(app, /"Confirmar"/);
    assert.match(app, /UPDATES_ALREADY_ACTIVE/);
    assert.match(app, /UPDATES_TOO_MANY_JOBS/);
});

test("the broken marker and the manual note reuse the card styling (S8)", () => {
    assert.match(app, /"Roto"/);
    assert.match(app, /"Actualización manual"/);
    assert.match(css, /\.update-card \{/);
    assert.match(css, /\.update-broken \{[^}]*color: var\(--red\)/);
});
