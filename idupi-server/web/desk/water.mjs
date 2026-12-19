// One visible-time clock drives both the header waves and every orb. The
// renderer owns no application state and is straightforward to freeze in tests.

export const WATER_PROFILES = Object.freeze({
    ready: Object.freeze({ amplitude: 0.12, speed: 0.00048, level: 0.43, orbLevel: 39 }),
    working: Object.freeze({ amplitude: 0.23, speed: 0.00102, level: 0.36, orbLevel: 33 }),
    "needs-you": Object.freeze({ amplitude: 0.19, speed: 0.00076, level: 0.34, orbLevel: 35 }),
    controlling: Object.freeze({ amplitude: 0.16, speed: 0.00064, level: 0.38, orbLevel: 32 }),
    unavailable: Object.freeze({ amplitude: 0.045, speed: 0.00018, level: 0.67, orbLevel: 69 }),
});

export function waterProfile(state) {
    return WATER_PROFILES[state] || WATER_PROFILES.unavailable;
}

export function waveOffset(x, time, state, layer = 0) {
    const profile = waterProfile(state);
    const phase = time * profile.speed * (1 + layer * 0.13) + layer * 1.7;
    const frequency = 0.021 + layer * 0.004;
    return Math.sin(x * frequency + phase) * profile.amplitude
        + Math.sin(x * frequency * 0.43 - phase * 0.61) * profile.amplitude * 0.28;
}

export function orbMotion(time, state) {
    const profile = waterProfile(state);
    const phase = time * profile.speed;
    return {
        level: profile.orbLevel + Math.sin(phase + 0.4) * profile.amplitude * 10,
        tilt: Math.sin(phase) * profile.amplitude * 22,
        shift: Math.cos(phase * 0.83) * profile.amplitude * 8,
    };
}

function cssRgb(style, name, fallback) {
    const raw = style.getPropertyValue(name).trim();
    const match = raw.match(/(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/);
    return match ? match.slice(1, 4).join(",") : fallback;
}

export function createWaterAnimation({ canvas, stateElement, orbs = [], win = window, doc = document }) {
    if (!canvas || !stateElement) return { destroy() {}, redraw() {} };
    const context = canvas.getContext("2d");
    if (!context) return { destroy() {}, redraw() {} };

    const motionQuery = win.matchMedia("(prefers-reduced-motion: reduce)");
    let frame = 0;
    let elapsed = 0;
    let previous = null;
    let width = 0;
    let height = 0;
    let running = false;
    let active = true;
    let focused = true;
    let cachedPalette = null;
    let currentState = stateElement.dataset.state || "unavailable";
    let shownLevel = waterProfile(currentState).level;
    let shownAmplitude = waterProfile(currentState).amplitude;

    function resize() {
        const bounds = canvas.getBoundingClientRect();
        const ratio = Math.max(1, win.devicePixelRatio || 1);
        width = Math.max(1, bounds.width);
        height = Math.max(1, bounds.height);
        const pixelWidth = Math.max(1, Math.round(width * ratio));
        const pixelHeight = Math.max(1, Math.round(height * ratio));
        if (canvas.width !== pixelWidth || canvas.height !== pixelHeight) {
            canvas.width = pixelWidth;
            canvas.height = pixelHeight;
        }
        context.setTransform(ratio, 0, 0, ratio, 0, 0);
        draw();
    }

    function colors() {
        if (cachedPalette) return cachedPalette;
        const style = win.getComputedStyle(stateElement);
        cachedPalette = {
            back: cssRgb(style, "--wave-back", "165,180,252"),
            middle: cssRgb(style, "--wave-middle", "99,102,241"),
            front: cssRgb(style, "--wave-front", "99,102,241"),
            crest: cssRgb(style, "--wave-crest", "219,227,255"),
        };
        return cachedPalette;
    }

    function paintLayer(profile, palette, layer) {
        const amplitude = shownAmplitude * height * (1 - layer * 0.13);
        const baseline = height * (shownLevel + (2 - layer) * 0.095);
        const phase = elapsed * profile.speed * (1 + layer * 0.13) + layer * 1.7;
        const frequency = 0.021 + layer * 0.004;
        context.beginPath();
        context.moveTo(0, height + 1);
        for (let x = 0; x <= width + 5; x += 4) {
            const y = baseline
                + Math.sin(x * frequency + phase) * amplitude
                + Math.sin(x * frequency * 0.43 - phase * 0.61) * amplitude * 0.28;
            context.lineTo(x, y);
        }
        context.lineTo(width + 1, height + 1);
        context.closePath();
        const rgb = layer === 0 ? palette.back : layer === 1 ? palette.middle : palette.front;
        const alpha = layer === 0 ? 0.23 : layer === 1 ? 0.31 : 0.58;
        context.fillStyle = `rgba(${rgb},${alpha})`;
        context.fill();
        if (layer === 2) {
            context.beginPath();
            for (let x = 0; x <= width + 5; x += 4) {
                const y = baseline
                    + Math.sin(x * frequency + phase) * amplitude
                    + Math.sin(x * frequency * 0.43 - phase * 0.61) * amplitude * 0.28;
                if (x === 0) context.moveTo(x, y);
                else context.lineTo(x, y);
            }
            context.strokeStyle = `rgba(${palette.crest},${currentState === "needs-you" ? 0.82 : 0.3})`;
            context.lineWidth = currentState === "needs-you" ? 1.35 : 0.8;
            context.stroke();
        }
    }

    function draw() {
        if (width <= 0 || height <= 0) return;
        currentState = stateElement.dataset.state || "unavailable";
        const profile = waterProfile(currentState);
        const blend = motionQuery.matches || previous === null ? 1 : 0.16;
        shownLevel += (profile.level - shownLevel) * blend;
        shownAmplitude += (profile.amplitude - shownAmplitude) * blend;
        context.clearRect(0, 0, width, height);
        const palette = colors();
        paintLayer(profile, palette, 0);
        paintLayer(profile, palette, 1);
        paintLayer(profile, palette, 2);
        const orb = orbMotion(elapsed, currentState);
        orbs.forEach((element) => {
            element.style.setProperty("--orb-level", `${orb.level.toFixed(3)}%`);
            element.style.setProperty("--orb-tilt", `${orb.tilt.toFixed(3)}deg`);
            element.style.setProperty("--orb-shift", `${orb.shift.toFixed(3)}px`);
        });
    }

    function tick(now) {
        frame = 0;
        if (!running || doc.hidden || motionQuery.matches) return;
        // The waves are slow; 30 fps looks the same and halves the paint cost.
        if (previous !== null && now - previous < 33) {
            frame = win.requestAnimationFrame(tick);
            return;
        }
        if (previous !== null) elapsed += Math.min(64, Math.max(0, now - previous));
        previous = now;
        draw();
        frame = win.requestAnimationFrame(tick);
    }

    function syncPlayback() {
        running = active && focused && !doc.hidden && !motionQuery.matches;
        canvas.dataset.motion = !active || !focused || doc.hidden ? "paused"
            : motionQuery.matches ? "reduced" : "running";
        if (frame) win.cancelAnimationFrame(frame);
        frame = 0;
        previous = null;
        if (running) frame = win.requestAnimationFrame(tick);
        else draw();
    }

    const observer = typeof ResizeObserver !== "undefined" ? new ResizeObserver(resize) : null;
    if (observer) observer.observe(canvas);
    win.addEventListener("resize", resize);
    doc.addEventListener("visibilitychange", syncPlayback);
    if (typeof motionQuery.addEventListener === "function") motionQuery.addEventListener("change", syncPlayback);
    else motionQuery.addListener(syncPlayback);
    const mutation = new MutationObserver(function () {
        cachedPalette = null;
        if (!running) draw();
    });
    mutation.observe(stateElement, { attributes: true, attributeFilter: ["data-state", "style"] });
    mutation.observe(doc.documentElement, { attributes: true, attributeFilter: ["style", "data-theme-mode", "data-theme-preset"] });
    const onBlur = function () { focused = false; syncPlayback(); };
    const onFocus = function () { focused = true; syncPlayback(); };
    win.addEventListener("blur", onBlur);
    win.addEventListener("focus", onFocus);

    resize();
    syncPlayback();

    return {
        redraw: draw,
        setActive(visible) {
            active = visible !== false;
            syncPlayback();
        },
        destroy() {
            running = false;
            if (frame) win.cancelAnimationFrame(frame);
            if (observer) observer.disconnect();
            mutation.disconnect();
            win.removeEventListener("resize", resize);
            win.removeEventListener("blur", onBlur);
            win.removeEventListener("focus", onFocus);
            doc.removeEventListener("visibilitychange", syncPlayback);
            if (typeof motionQuery.removeEventListener === "function") motionQuery.removeEventListener("change", syncPlayback);
            else motionQuery.removeListener(syncPlayback);
        },
    };
}
