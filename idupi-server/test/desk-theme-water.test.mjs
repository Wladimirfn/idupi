import test from "node:test";
import assert from "node:assert/strict";

import {
    argbToHex,
    contrastRatio,
    DARK_COLORS,
    DEFAULT_APP_SETTINGS,
    LIGHT_COLORS,
    lerpHex,
    mergeAppSettings,
    normalizeAppSettings,
    PRESET_COLORS,
    resolveTheme,
    THEME_PRESETS,
} from "../web/desk/theme.mjs";
import { orbMotion, waterProfile, waveOffset } from "../web/desk/water.mjs";

function composite(foreground, background, alpha) {
    const channel = (hex, offset) => parseInt(hex.slice(offset, offset + 2), 16);
    const values = [1, 3, 5].map((offset) => Math.round(
        channel(foreground, offset) * alpha + channel(background, offset) * (1 - alpha),
    ));
    return "#" + values.map((value) => value.toString(16).padStart(2, "0")).join("").toUpperCase();
}

test("DARK and LIGHT use every exact phone preset over the exact base palette", () => {
    for (const [mode, base] of [["DARK", DARK_COLORS], ["LIGHT", LIGHT_COLORS]]) {
        for (const preset of THEME_PRESETS) {
            const colors = resolveTheme({ mode, preset });
            assert.equal(colors.bg, base.bg, `${mode}/${preset} background`);
            assert.equal(colors.card, base.card, `${mode}/${preset} card`);
            assert.equal(colors.border, base.border, `${mode}/${preset} border`);
            assert.equal(colors.textPrimary, base.textPrimary, `${mode}/${preset} text`);
            assert.equal(colors.textSecondary, base.textSecondary, `${mode}/${preset} secondary text`);
            assert.equal(colors.surfaceElevated, base.surfaceElevated, `${mode}/${preset} elevation`);
            assert.equal(colors.statusConnected, base.statusConnected);
            assert.equal(colors.statusWorking, base.statusWorking);
            assert.equal(colors.statusError, base.statusError);
            assert.equal(colors.statusTerminal, base.statusTerminal);
            assert.equal(colors.primary, PRESET_COLORS[preset].accent, `${mode}/${preset} accent`);
            assert.equal(colors.secondary, PRESET_COLORS[preset].secondary, `${mode}/${preset} secondary accent`);
            assert.equal(colors.isLight, mode === "LIGHT");
        }
    }
});

test("CUSTOM reproduces signed ARGB conversion and the phone's derived colors", () => {
    const custom = {
        accentArgb: 0xFFF43F5E | 0,
        backgroundArgb: 0xFF0B0F19 | 0,
        cardArgb: 0xFF161E2E | 0,
        textArgb: 0xFFF8FAFC | 0,
    };
    const colors = resolveTheme({ mode: "CUSTOM", preset: "AMBER", custom });
    assert.equal(argbToHex(custom.backgroundArgb), "#0B0F19");
    assert.equal(colors.bg, "#0B0F19");
    assert.equal(colors.card, "#161E2E");
    assert.equal(colors.textPrimary, "#F8FAFC");
    assert.equal(colors.primary, "#F43F5E");
    assert.equal(colors.secondary, colors.primary, "CUSTOM ignores the preset accent like the phone");
    assert.equal(colors.border, lerpHex(colors.card, colors.textPrimary, 0.18));
    assert.equal(colors.textSecondary, lerpHex(colors.textPrimary, colors.bg, 0.35));
    assert.equal(colors.surfaceElevated, lerpHex(colors.card, colors.textPrimary, 0.07));
    assert.equal(colors.isLight, false);
});

test("theme and agent partial merges preserve the rest of the shared settings", () => {
    const settings = normalizeAppSettings(DEFAULT_APP_SETTINGS);
    const themed = mergeAppSettings(settings, "theme", { preset: "CORAL" });
    assert.equal(themed.theme.mode, "DARK");
    assert.equal(themed.theme.preset, "CORAL");
    assert.deepEqual(themed.agent, settings.agent);
    const agent = mergeAppSettings(themed, "agent", { effort: "high" });
    assert.equal(agent.agent.effort, "high");
    assert.deepEqual(agent.theme, themed.theme);
});

test("body and card text keep WCAG AA on pink and dark wallpaper composites", () => {
    for (const wallpaper of ["#F7D8E4", "#101827"]) {
        for (const mode of ["DARK", "LIGHT"]) {
            for (const preset of THEME_PRESETS) {
                const colors = resolveTheme({ mode, preset });
                const bodyTint = composite(colors.bg, wallpaper, 0.46);
                const body = composite(colors.bg, bodyTint, 0.12);
                const card = composite(colors.card, body, 0.68);
                assert.ok(contrastRatio(colors.textPrimary, body) >= 4.5,
                    `${mode}/${preset} body on ${wallpaper}: ${contrastRatio(colors.textPrimary, body)}`);
                assert.ok(contrastRatio(colors.textPrimary, card) >= 4.5,
                    `${mode}/${preset} card on ${wallpaper}`);
                assert.ok(contrastRatio(colors.muted, body) >= 4.5,
                    `${mode}/${preset} secondary text on ${wallpaper}`);
                assert.ok(contrastRatio(colors.accentInk, body) >= 4.5,
                    `${mode}/${preset} accent ink on ${wallpaper}`);
            }
        }
    }
});

test("water has distinct calm, working, needs-you, controlling and drained profiles", () => {
    assert.ok(waterProfile("working").amplitude > waterProfile("ready").amplitude);
    assert.ok(waterProfile("ready").amplitude > waterProfile("unavailable").amplitude);
    assert.ok(waterProfile("needs-you").amplitude > waterProfile("controlling").amplitude);
    assert.ok(waterProfile("controlling").amplitude > waterProfile("ready").amplitude);
    assert.ok(waterProfile("unavailable").level > waterProfile("ready").level);
    assert.equal(waterProfile("unknown"), waterProfile("unavailable"));
});

test("sine waves and orb sloshing are deterministic, bounded and state-aware", () => {
    for (const state of ["ready", "working", "needs-you", "controlling", "unavailable"]) {
        for (const time of [0, 1000, 5000]) {
            const wave = waveOffset(117, time, state, 1);
            assert.ok(Math.abs(wave) <= waterProfile(state).amplitude * 1.28 + Number.EPSILON);
            assert.equal(wave, waveOffset(117, time, state, 1));
            const orb = orbMotion(time, state);
            assert.ok(Number.isFinite(orb.level) && Number.isFinite(orb.tilt) && Number.isFinite(orb.shift));
            assert.equal(orb.level, orbMotion(time, state).level);
        }
    }
    assert.notEqual(waveOffset(117, 1000, "working", 0), waveOffset(117, 1000, "ready", 0));
    assert.ok(orbMotion(1000, "unavailable").level > orbMotion(1000, "ready").level);
});
