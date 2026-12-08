// Phone ThemePalettes.kt + ui/theme/Color.kt, ported without changing the
// source colours. CSS-only readability helpers are derived separately.

export const THEME_MODES = Object.freeze(["DARK", "LIGHT", "CUSTOM"]);
export const THEME_PRESETS = Object.freeze(["INDIGO", "COBALT", "EMERALD", "AMBER", "CORAL"]);

export const PRESET_COLORS = Object.freeze({
    INDIGO: Object.freeze({ accent: "#6366F1", secondary: "#8B5CF6", label: "Índigo" }),
    COBALT: Object.freeze({ accent: "#2563EB", secondary: "#0EA5E9", label: "Cobalto" }),
    EMERALD: Object.freeze({ accent: "#10B981", secondary: "#059669", label: "Esmeralda" }),
    AMBER: Object.freeze({ accent: "#F59E0B", secondary: "#D97706", label: "Ámbar" }),
    CORAL: Object.freeze({ accent: "#F43F5E", secondary: "#FB7185", label: "Coral" }),
});

export const DARK_COLORS = Object.freeze({
    bg: "#090D16",
    card: "#121A2B",
    border: "#24324A",
    textPrimary: "#F8FAFC",
    textSecondary: "#9BAAC0",
    statusConnected: "#22C55E",
    statusWorking: "#F59E0B",
    statusError: "#F43F5E",
    statusTerminal: "#38BDF8",
    surfaceElevated: "#1B253A",
    isLight: false,
});

export const LIGHT_COLORS = Object.freeze({
    bg: "#F5F7FB",
    card: "#FFFFFF",
    border: "#D8E1EE",
    textPrimary: "#0F172A",
    textSecondary: "#475569",
    statusConnected: "#059669",
    statusWorking: "#D97706",
    statusError: "#DC2626",
    statusTerminal: "#0284C7",
    surfaceElevated: "#EDF2FA",
    isLight: true,
});

export const DEFAULT_CUSTOM = Object.freeze({
    accentArgb: 0xFF6366F1,
    backgroundArgb: 0xFF0B0F19,
    cardArgb: 0xFF161E2E,
    textArgb: 0xFFF8FAFC,
});

export const DEFAULT_APP_SETTINGS = Object.freeze({
    revision: 0,
    catalogRevision: 0,
    theme: Object.freeze({ mode: "DARK", preset: "INDIGO", custom: DEFAULT_CUSTOM }),
    agent: Object.freeze({
        agent: "claude",
        provider: "anthropic",
        model: "claude-sonnet-5-5",
        effort: "medium",
        terminalAgentId: "claude",
        bindings: Object.freeze({
            claude: Object.freeze({ provider: "anthropic", model: "claude-sonnet-5-5", effort: "medium" }),
        }),
    }),
    options: Object.freeze({
        agents: Object.freeze([{ id: "claude", label: "Claude Code", turnSupported: true }]),
        terminalAgents: Object.freeze([{ id: "claude", label: "Claude Code", available: true }]),
        providers: Object.freeze({ claude: Object.freeze(["anthropic"]) }),
        models: Object.freeze({ claude: Object.freeze(["claude-sonnet-5-5"]) }),
        agentCatalogs: Object.freeze({}),
        efforts: Object.freeze(["low", "medium", "high", "max"]),
        modes: THEME_MODES,
        presets: THEME_PRESETS,
    }),
});

function clone(value) {
    return JSON.parse(JSON.stringify(value));
}

function validEnum(value, allowed, fallback) {
    return allowed.includes(value) ? value : fallback;
}

function normalizeBindings(agent, fallback) {
    const runner = typeof agent.agent === "string" && agent.agent ? agent.agent : fallback.agent;
    const legacy = {
        provider: typeof agent.provider === "string" && agent.provider ? agent.provider : fallback.provider,
        model: typeof agent.model === "string" && agent.model ? agent.model : fallback.model,
        effort: typeof agent.effort === "string" && agent.effort ? agent.effort : fallback.effort,
    };
    const bindings = agent.bindings && typeof agent.bindings === "object" && !Array.isArray(agent.bindings)
        ? clone(agent.bindings)
        : clone(fallback.bindings);
    if (!bindings[runner] || typeof bindings[runner] !== "object" || Array.isArray(bindings[runner])) {
        bindings[runner] = legacy;
    }
    return bindings;
}

export function normalizeAppSettings(value) {
    const fallback = clone(DEFAULT_APP_SETTINGS);
    const body = value && typeof value === "object" ? value : {};
    const theme = body.theme && typeof body.theme === "object" ? body.theme : {};
    const custom = theme.custom && typeof theme.custom === "object" ? theme.custom : {};
    const agent = body.agent && typeof body.agent === "object" ? body.agent : {};
    const options = body.options && typeof body.options === "object" ? body.options : {};
    const normalized = {
        revision: Number.isFinite(body.revision) ? body.revision : fallback.revision,
        catalogRevision: Number.isFinite(body.catalogRevision) ? body.catalogRevision : fallback.catalogRevision,
        theme: {
            mode: validEnum(theme.mode, THEME_MODES, fallback.theme.mode),
            preset: validEnum(theme.preset, THEME_PRESETS, fallback.theme.preset),
            custom: {
                accentArgb: Number.isFinite(custom.accentArgb) ? custom.accentArgb : fallback.theme.custom.accentArgb,
                backgroundArgb: Number.isFinite(custom.backgroundArgb) ? custom.backgroundArgb : fallback.theme.custom.backgroundArgb,
                cardArgb: Number.isFinite(custom.cardArgb) ? custom.cardArgb : fallback.theme.custom.cardArgb,
                textArgb: Number.isFinite(custom.textArgb) ? custom.textArgb : fallback.theme.custom.textArgb,
            },
        },
        agent: {
            agent: typeof agent.agent === "string" && agent.agent ? agent.agent : fallback.agent.agent,
            provider: typeof agent.provider === "string" && agent.provider ? agent.provider : fallback.agent.provider,
            model: typeof agent.model === "string" && agent.model ? agent.model : fallback.agent.model,
            effort: typeof agent.effort === "string" && agent.effort ? agent.effort : fallback.agent.effort,
            terminalAgentId: typeof agent.terminalAgentId === "string" && agent.terminalAgentId
                ? agent.terminalAgentId
                : fallback.agent.terminalAgentId,
            bindings: normalizeBindings(agent, fallback.agent),
        },
        options: {
            agents: Array.isArray(options.agents) && options.agents.length > 0 ? clone(options.agents) : fallback.options.agents,
            terminalAgents: Array.isArray(options.terminalAgents) && options.terminalAgents.length > 0
                ? clone(options.terminalAgents)
                : fallback.options.terminalAgents,
            providers: options.providers && typeof options.providers === "object" ? clone(options.providers) : fallback.options.providers,
            models: options.models && typeof options.models === "object" ? clone(options.models) : fallback.options.models,
            agentCatalogs: options.agentCatalogs && typeof options.agentCatalogs === "object" && !Array.isArray(options.agentCatalogs)
                ? clone(options.agentCatalogs)
                : fallback.options.agentCatalogs,
            efforts: Array.isArray(options.efforts) && options.efforts.length > 0 ? options.efforts.slice() : fallback.options.efforts,
            modes: Array.isArray(options.modes) && options.modes.length > 0
                ? options.modes.filter((mode) => THEME_MODES.includes(mode))
                : fallback.options.modes,
            presets: Array.isArray(options.presets) && options.presets.length > 0
                ? options.presets.filter((preset) => THEME_PRESETS.includes(preset))
                : fallback.options.presets,
        },
    };
    if (normalized.options.modes.length === 0) normalized.options.modes = THEME_MODES.slice();
    if (normalized.options.presets.length === 0) normalized.options.presets = THEME_PRESETS.slice();
    return normalized;
}

export function mergeAppSettings(current, section, patch) {
    const next = normalizeAppSettings(current);
    if (section !== "theme" && section !== "agent") return next;
    const source = clone(patch || {});
    const bindingPatch = section === "agent" && source.bindings && typeof source.bindings === "object"
        ? source.bindings
        : null;
    if (bindingPatch) delete source.bindings;
    next[section] = Object.assign({}, next[section], source);
    if (bindingPatch) {
        const bindings = Object.assign({}, next.agent.bindings);
        Object.entries(bindingPatch).forEach(([agentId, binding]) => {
            if (!binding || typeof binding !== "object" || Array.isArray(binding)) return;
            bindings[agentId] = Object.assign({}, bindings[agentId], clone(binding));
        });
        next.agent.bindings = bindings;
    }
    return normalizeAppSettings(next);
}

export function argbToHex(value) {
    const rgb = (Number(value) >>> 0) & 0xFFFFFF;
    return "#" + rgb.toString(16).toUpperCase().padStart(6, "0");
}

export function rgbParts(hex) {
    const normalized = String(hex || "#000000").replace("#", "");
    return [0, 2, 4].map((offset) => parseInt(normalized.slice(offset, offset + 2), 16));
}

export function rgbTriplet(hex) {
    return rgbParts(hex).join(", ");
}

export function lerpHex(first, second, amount) {
    const a = rgbParts(first);
    const b = rgbParts(second);
    return "#" + a.map((channel, index) => Math.round(channel + (b[index] - channel) * amount)
        .toString(16).toUpperCase().padStart(2, "0")).join("");
}

export function relativeLuminance(hex) {
    const channels = rgbParts(hex).map((channel) => {
        const value = channel / 255;
        return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
}

export function contrastRatio(first, second) {
    const a = relativeLuminance(first);
    const b = relativeLuminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

function readableDerivative(source, backgrounds, ink) {
    const surfaces = Array.isArray(backgrounds) ? backgrounds : [backgrounds];
    const readable = (color) => surfaces.every((surface) => contrastRatio(color, surface) >= 4.6);
    if (readable(source)) return source;
    for (let step = 1; step <= 20; step += 1) {
        const candidate = lerpHex(source, ink, step / 20);
        if (readable(candidate)) return candidate;
    }
    return ink;
}

export function resolveTheme(settings) {
    const normalized = normalizeAppSettings({ theme: settings }).theme;
    const family = PRESET_COLORS[normalized.preset];
    let colors;
    if (normalized.mode === "CUSTOM") {
        const custom = normalized.custom;
        const bg = argbToHex(custom.backgroundArgb);
        const card = argbToHex(custom.cardArgb);
        const textPrimary = argbToHex(custom.textArgb);
        const primary = argbToHex(custom.accentArgb);
        const isLight = relativeLuminance(bg) > 0.5;
        const statusBase = isLight ? LIGHT_COLORS : DARK_COLORS;
        colors = {
            bg,
            card,
            border: lerpHex(card, textPrimary, 0.18),
            textPrimary,
            textSecondary: lerpHex(textPrimary, bg, 0.35),
            primary,
            secondary: primary,
            statusConnected: statusBase.statusConnected,
            statusWorking: statusBase.statusWorking,
            statusError: statusBase.statusError,
            statusTerminal: statusBase.statusTerminal,
            surfaceElevated: lerpHex(card, textPrimary, isLight ? 0.04 : 0.07),
            isLight,
        };
    } else {
        const base = normalized.mode === "LIGHT" ? LIGHT_COLORS : DARK_COLORS;
        colors = Object.assign({}, base, { primary: family.accent, secondary: family.secondary });
    }
    // The native body uses 0.46-0.50 tint and the inner app adds 0.12. Derive
    // secondary/accent ink against the most translucent combined surface.
    const nativeTextSurfaces = [
        lerpHex(colors.bg, "#F7D8E4", 0.475),
        lerpHex(colors.bg, "#101827", 0.475),
    ];
    return Object.assign(colors, {
        accentInk: readableDerivative(colors.primary, nativeTextSurfaces, colors.textPrimary),
        muted: readableDerivative(colors.textSecondary, nativeTextSurfaces, colors.textPrimary),
        onAccent: relativeLuminance(colors.primary) > 0.45 ? "#0F172A" : "#FFFFFF",
    });
}

export function applyTheme(settings, root) {
    const colors = resolveTheme(settings);
    const target = root || document.documentElement;
    const variables = {
        "--bg": colors.bg,
        "--bg-rgb": rgbTriplet(colors.bg),
        "--bg-soft": lerpHex(colors.bg, colors.card, 0.45),
        "--card": colors.card,
        "--card-rgb": rgbTriplet(colors.card),
        "--elevated": colors.surfaceElevated,
        "--elevated-rgb": rgbTriplet(colors.surfaceElevated),
        "--border": colors.border,
        "--border-rgb": rgbTriplet(colors.border),
        "--primary": colors.primary,
        "--primary-rgb": rgbTriplet(colors.primary),
        "--primary-deep": lerpHex(colors.primary, colors.bg, colors.isLight ? 0.14 : 0.18),
        "--secondary": colors.secondary,
        "--secondary-rgb": rgbTriplet(colors.secondary),
        "--light": colors.accentInk,
        "--text": colors.textPrimary,
        "--text-rgb": rgbTriplet(colors.textPrimary),
        "--muted": colors.muted,
        "--on-accent": colors.onAccent,
        "--connected": colors.statusConnected,
        "--amber": colors.statusWorking,
        "--red": colors.statusError,
        "--sky": colors.statusTerminal,
        "--state-accent": rgbTriplet(colors.primary),
        "--wave-front": rgbTriplet(colors.primary),
        "--wave-middle": rgbTriplet(colors.primary),
        "--wave-back": rgbTriplet(colors.secondary),
        "--wave-crest": rgbTriplet(colors.textPrimary),
        "--water-light": rgbTriplet(colors.secondary),
        "--water-dark": rgbTriplet(colors.primary),
        "--rim": `rgba(${rgbTriplet(colors.border)}, ${colors.isLight ? 0.78 : 0.72})`,
        "--line": `rgba(${rgbTriplet(colors.border)}, ${colors.isLight ? 0.68 : 0.62})`,
    };
    Object.entries(variables).forEach(([name, value]) => target.style.setProperty(name, value));
    target.dataset.themeMode = colors.isLight ? "light" : "dark";
    target.dataset.themePreset = settings && THEME_PRESETS.includes(settings.preset) ? settings.preset : "INDIGO";
    target.style.colorScheme = colors.isLight ? "light" : "dark";
    const meta = document.querySelector('meta[name="color-scheme"]');
    if (meta) meta.content = colors.isLight ? "light" : "dark";
    return colors;
}
