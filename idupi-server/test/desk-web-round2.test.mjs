import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

import {
    adjacentPanelTab,
    mergeTerminalLines,
    normalizePanelTab,
    PANEL_TABS,
    relativeTimeLabel,
    terminalState,
} from "../web/desk/ui-state.mjs";

const WEB = join(dirname(fileURLToPath(import.meta.url)), "..", "web", "desk");
const [html, app, css] = await Promise.all(
    ["index.html", "app.js", "app.css"].map((name) => readFile(join(WEB, name), "utf8")),
);

test("the visible panel omits approvals and keeps keyboard navigation coherent", () => {
    assert.deepEqual(PANEL_TABS, ["chat", "notices", "projects", "settings"]);
    assert.equal(normalizePanelTab("approvals"), "chat");
    assert.equal(adjacentPanelTab("notices", 1), "projects");
    assert.equal(adjacentPanelTab("projects", -1), "notices");
    assert.equal((html.match(/role="tab"/g) || []).length, 4);
    assert.doesNotMatch(html, /id="tab-approvals"|id="panel-approvals"|>Aprobaciones</);
    assert.doesNotMatch(html, /TÚ DECIDES|Tienes el control/);
    assert.ok(html.indexOf('id="approvals"') > html.indexOf('class="content"'));
    assert.ok(html.indexOf('id="approvals"') < html.indexOf('id="composer"'));
});

test("settings keep one terminal-agent selector and a separate chat-model group", () => {
    assert.match(html, /<span>Agente de terminal<\/span>/);
    assert.match(html, /<h3>Modelo del chat<\/h3>/);
    assert.doesNotMatch(html, /id="agent-turn"|data-agent-field="agent"/);
    assert.equal((html.match(/data-agent-field="terminalAgentId"/g) || []).length, 1);
    for (const field of ["provider", "model", "effort"]) {
        assert.match(html, new RegExp(`data-agent-field="${field}"`));
    }
    assert.doesNotMatch(app, /agentTurn/);
});

test("maximize is between minimize and close and is native-only", () => {
    assert.ok(html.indexOf('id="minimize"') < html.indexOf('id="maximize"'));
    assert.ok(html.indexOf('id="maximize"') < html.indexOf('id="close-window"'));
    assert.match(html, /id="maximize"[^>]+title="Maximizar o restaurar"[^>]+hidden/);
    assert.match(app, /maximizeButton\.hidden = !WEBVIEW/);
    assert.match(app, /postMessage\(\{ type: "maximize" \}\)/);
    const actions = css.match(/\.window-actions\s*\{([^}]*)\}/);
    assert.ok(actions && /align-items: center/.test(actions[1]));
});

test("the 260px drawer handles shell messages and has a browser toggle", () => {
    const drawer = css.match(/\.terminal-drawer\s*\{([^}]*)\}/);
    assert.ok(drawer && /flex: 0 0 260px/.test(drawer[1]) && /width: 260px/.test(drawer[1]));
    assert.match(css, /html\[data-shell="browser"\]\[data-drawer="open"\] \.terminal-drawer/);
    assert.match(html, /id="drawer-toggle"/);
    assert.match(html, /id="drawer-close"/);
    assert.match(app, /data\.type !== "drawer"/);
    assert.match(app, /postMessage\(\{ type: "drawer", open: false \}\)/);
});

test("terminal state labels, relative times and bounded line aggregation are deterministic", () => {
    const now = Date.parse("2026-12-06T12:00:00Z");
    assert.equal(terminalState({ state: "working" }, now), "working");
    assert.equal(terminalState({ alive: false, exitCode: 0 }, now), "finished");
    assert.equal(terminalState({ alive: false, exitCode: 2 }, now), "crashed");
    assert.equal(terminalState({ alive: true, lastActivityAt: "2026-12-06T11:59:56Z" }, now), "working");
    assert.equal(terminalState({ alive: true, lastActivityAt: "2026-12-06T11:59:40Z" }, now), "idle");
    assert.equal(relativeTimeLabel("2026-12-06T11:59:30Z", now), "ahora");
    assert.equal(relativeTimeLabel("2026-12-06T11:57:00Z", now), "hace 3 min");
    assert.equal(relativeTimeLabel("2026-12-06T09:00:00Z", now), "hace 3 h");
    assert.equal(relativeTimeLabel("2026-12-04T09:00:00Z", now), "hace 2 d");
    assert.deepEqual(mergeTerminalLines(["old"], ["one", "two"], true), ["one", "two"]);
    assert.deepEqual(mergeTerminalLines(["old"], ["new"]), ["old", "new"]);
    const bounded = mergeTerminalLines([], Array.from({ length: 2050 }, (_, index) => String(index)));
    assert.equal(bounded.length, 2000);
    assert.equal(bounded.at(-1), "2049");
});

test("terminal streaming follows snapshots, text events, input and exit state", () => {
    assert.match(app, /data\.terminals/);
    assert.match(app, /event === "terminals"/);
    assert.match(app, /\/api\/v1\/pty\/" \+ encodeURIComponent\(id\) \+ "\/text/);
    for (const event of ["tail", "lines", "exit"]) {
        assert.match(app, new RegExp(`event === "${event}"`));
    }
    assert.match(app, /JSON\.stringify\(\{ data: text \+ "\\r" \}\)/);
    assert.match(html, />Volver al chat</);
    assert.match(html, /id="terminal-output"[^>]+aria-label="Salida de la terminal"/);
    for (const color of ["#F59E0B", "#EF4444", "#22C55E", "#9CA3AF"]) {
        assert.ok(css.includes(color), color);
    }
});

test("notices and settings omit filler headings while keeping their controls", () => {
    assert.doesNotMatch(html, /TU TELÉFONO|Lo que merece tu atención|A TU MANERA|Control y tranquilidad/);
    assert.match(html, /id="notices-count"/);
    assert.match(html, /id="notifications-clear"/);
    assert.match(html, /id="terminal-agent-settings"/);
});

test("notices support individual and confirmed bulk deletion plus removal events", () => {
    assert.match(html, /id="notifications-clear"/);
    assert.match(html, /id="notifications-clear-confirm"[^>]+hidden/);
    assert.match(html, /id="notifications-clear-cancel"/);
    assert.match(app, /\/api\/v1\/inbox\/" \+ encodeURIComponent\(item\.id\), \{ method: "DELETE" \}/);
    assert.match(app, /\/api\/v1\/inbox", \{ method: "DELETE" \}/);
    assert.match(app, /event === "notification_removed"/);
    assert.match(app, /notifications\.delete\(data\.id\)/);
});

test("projects add existing folders, browse, create new projects and show inline errors", () => {
    assert.doesNotMatch(html, /TUS ESPACIOS|Retoma donde lo dejaste/);
    assert.match(html, />Agregar proyecto</);
    assert.match(html, /id="project-existing-error" class="form-error" role="alert" hidden/);
    assert.match(html, /id="project-create-error" class="form-error" role="alert" hidden/);
    assert.match(app, /\/api\/v1\/projects\/add/);
    assert.match(app, /JSON\.stringify\(\{ path: path \}\)/);
    assert.match(app, /\/api\/v1\/projects\/create/);
    assert.match(app, /JSON\.stringify\(\{ name: name \}\)/);
    assert.match(app, /\/api\/v1\/fs\/browse\?path=/);
    assert.match(app, /body\.directories/);
});

test("idle and trust copy is explicit and new optional endpoints degrade on 404", () => {
    assert.match(html, /id="computer-status" class="count-label">sin uso</);
    assert.match(html, /id="computer-trust"[^>]+hidden>Modo confianza: activo \(siempre\)</);
    assert.match(app, /computerStatus\.textContent = computer\.active === true \? "Activo" : "sin uso"/);
    assert.match(app, /computerTrust\.hidden = trust\.enabled !== true/);
    assert.ok((app.match(/res\.status === 404/g) || []).length >= 7);
});
