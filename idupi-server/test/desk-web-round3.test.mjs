import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

import { nextUnreadCount, scrollFollowState } from "../web/desk/ui-state.mjs";

const WEB = join(dirname(fileURLToPath(import.meta.url)), "..", "web", "desk");
const [html, app, css] = await Promise.all(
    ["index.html", "app.js", "app.css"].map((name) => readFile(join(WEB, name), "utf8")),
);

test("jump-to-latest appears only beyond one viewport and settles at the bottom", () => {
    const view = { scrollHeight: 1200, clientHeight: 300 };
    assert.equal(scrollFollowState({ ...view, scrollTop: 600 }).showJump, false);
    assert.equal(scrollFollowState({ ...view, scrollTop: 599 }).showJump, true);
    assert.equal(scrollFollowState({ ...view, scrollTop: 899 }).atBottom, true);
    assert.equal(scrollFollowState({ ...view, scrollTop: 899 }).showJump, false);
    assert.equal(scrollFollowState({ ...view, scrollTop: 800 }).atBottom, false);
    assert.equal(scrollFollowState({ scrollHeight: 0, clientHeight: 0, scrollTop: 0 }).showJump, false);
});

test("unread counters preserve detached arrivals and stay clear while following", () => {
    assert.equal(nextUnreadCount(0, true, 1), 0);
    assert.equal(nextUnreadCount(0, false, 1), 1);
    assert.equal(nextUnreadCount(1, false, 3), 4);
    assert.equal(nextUnreadCount(4, false, 0), 4);
});

test("notice deletion is a labelled destructive chip in the existing action row", () => {
    assert.match(app, /el\("button", "text-button destructive-chip notification-delete"\)/);
    assert.doesNotMatch(app, /head\.appendChild\(remove\)/);
    assert.ok(app.indexOf("actions.appendChild(ask)") < app.indexOf("actions.appendChild(remove)"));
    assert.ok(app.indexOf("actions.appendChild(remove)") < app.indexOf("card.appendChild(actions)"));
    assert.match(app, /document\.createTextNode\("Borrar"\)/);
    assert.match(html, /id="notifications-clear" class="text-button destructive-chip"/);
    assert.match(css, /\.destructive-chip:hover\s*\{[^}]*var\(--red\)/s);
    assert.match(css, /\.notification-actions \.text-button,\s*#notifications-clear\s*\{\s*min-height:\s*34px;/s);
});

test("chat and terminal-follow expose one accessible glass jump control", () => {
    assert.match(html, /id="jump-latest" class="jump-latest glass" type="button"[^>]+hidden/);
    assert.match(html, /id="jump-latest-badge" class="jump-latest-badge" aria-hidden="true" hidden/);
    assert.match(html, /data-icon="down"/);
    assert.match(app, /messagesEl\.addEventListener\("scroll"/);
    assert.match(app, /terminalOutput\.addEventListener\("scroll"/);
    assert.match(app, /nextUnreadCount\(chatScroll\.unread, chatScroll\.following, incoming \? 1 : 0\)/);
    assert.match(app, /nextUnreadCount\(terminalScroll\.unread, terminalScroll\.following, added\)/);
    assert.match(app, /applyTurn\(body\.turn, \{ forceLatest: true \}\)/);
    assert.match(app, /prefers-reduced-motion: reduce/);
    assert.match(app, /behavior: reducedMotion \? "auto" : "smooth"/);
    assert.match(css, /\.jump-latest\s*\{[^}]*border-radius: 50%/s);
    assert.match(css, /@media \(prefers-reduced-motion: reduce\)/);
});
