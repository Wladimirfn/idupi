// Tests for the frozen-capture overlay logic (WP-08B).

import test from "node:test";
import assert from "node:assert/strict";

import {
    MIN_SELECTION_PX,
    QUICK_SUGGESTIONS,
    captureFileName,
    captureKeyAction,
    normalizeSelection,
} from "../web/desk/capture.mjs";

const BOUNDS = { width: 1280, height: 720 };

test("a drag normalizes in any direction and clamps to the image", () => {
    assert.deepEqual(
        normalizeSelection({ x: 100, y: 80 }, { x: 300, y: 200 }, BOUNDS),
        { x: 100, y: 80, width: 200, height: 120 },
    );
    // Reversed drag (bottom-right to top-left) is the same rectangle.
    assert.deepEqual(
        normalizeSelection({ x: 300, y: 200 }, { x: 100, y: 80 }, BOUNDS),
        { x: 100, y: 80, width: 200, height: 120 },
    );
    // Outside the image: clamped, never negative.
    assert.deepEqual(
        normalizeSelection({ x: -50, y: -10 }, { x: 5000, y: 5000 }, BOUNDS),
        { x: 0, y: 0, width: 1280, height: 720 },
    );
});

test("a tiny or degenerate selection is discarded", () => {
    const tiny = MIN_SELECTION_PX - 1;
    assert.equal(normalizeSelection({ x: 10, y: 10 }, { x: 10 + tiny, y: 10 + tiny }, BOUNDS), null);
    assert.equal(normalizeSelection({ x: 10, y: 10 }, { x: 10, y: 10 }, BOUNDS), null);
    assert.equal(normalizeSelection({ x: 10, y: 10 }, { x: 20, y: 20 }, { width: 0, height: 0 }), null);
});

test("Enter confirms or takes the full screen; Esc cancels", () => {
    assert.equal(captureKeyAction("Enter", true), "confirm");
    assert.equal(captureKeyAction("Enter", false), "confirm-full");
    assert.equal(captureKeyAction("Escape", true), "cancel");
    assert.equal(captureKeyAction("Escape", false), "cancel");
    assert.equal(captureKeyAction("a", true), "ignore");
});

test("the file name is stable, path-free and shaped by the selection", () => {
    const now = Date.parse("2026-12-17T14:30:00.000Z");
    assert.equal(captureFileName(null, now), "captura-pantalla-2026-12-17T14-30-00-000Z.png");
    assert.equal(
        captureFileName({ width: 200, height: 100 }, now),
        "captura-200x100-2026-12-17T14-30-00-000Z.png",
    );
    for (const name of [captureFileName(null, now), captureFileName({ width: 1, height: 1 }, now)]) {
        assert.equal(name.includes("/"), false);
        assert.equal(name.includes("\\"), false);
    }
});

test("quick suggestions carry text for the composer and never a send action", () => {
    assert.ok(QUICK_SUGGESTIONS.length >= 2 && QUICK_SUGGESTIONS.length <= 3);
    for (const suggestion of QUICK_SUGGESTIONS) {
        assert.ok(suggestion.label.length > 0);
        assert.ok(suggestion.text.length > 0);
        assert.equal("action" in suggestion, false);
    }
});
