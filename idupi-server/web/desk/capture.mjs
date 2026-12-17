// Pure logic for the frozen-capture overlay (WP-08B). The page owns the
// canvas and the shell messages; this module decides the rectangle, the key
// action and the attachment name, so all of it is unit-tested without a DOM.

export const MIN_SELECTION_PX = 4;

/**
 * Maps a pointer position (viewport CSS pixels) to frozen-image pixels. The
 * image is usually displayed smaller than its natural size, so a raw CSS
 * offset would crop the wrong region.
 */
export function imagePoint(clientX, clientY, box, bounds) {
    const width = Math.max(1, Number(bounds?.width) || 1);
    const height = Math.max(1, Number(bounds?.height) || 1);
    const boxWidth = Math.max(1, Number(box?.width) || 1);
    const boxHeight = Math.max(1, Number(box?.height) || 1);
    const x = (Number(clientX) - Number(box?.left || 0)) * width / boxWidth;
    const y = (Number(clientY) - Number(box?.top || 0)) * height / boxHeight;
    return {
        x: Math.max(0, Math.min(width, x)),
        y: Math.max(0, Math.min(height, y)),
    };
}

/**
 * Maps a screen rectangle (physical desktop pixels, what the native overlay
 * returns) to frozen-image pixels. The preview is usually downscaled and the
 * virtual desktop may start at a negative origin.
 */
export function screenRectToImage(selection, source, bounds) {
    const sourceWidth = Number(source?.width) || 0;
    const sourceHeight = Number(source?.height) || 0;
    const width = Math.max(0, Number(bounds?.width) || 0);
    const height = Math.max(0, Number(bounds?.height) || 0);
    if (!selection || sourceWidth <= 0 || sourceHeight <= 0 || width === 0 || height === 0) {
        return null;
    }
    const scaleX = width / sourceWidth;
    const scaleY = height / sourceHeight;
    const x1 = (Number(selection.x) - (Number(source.x) || 0)) * scaleX;
    const y1 = (Number(selection.y) - (Number(source.y) || 0)) * scaleY;
    const x2 = x1 + Number(selection.width) * scaleX;
    const y2 = y1 + Number(selection.height) * scaleY;
    return normalizeSelection({ x: x1, y: y1 }, { x: x2, y: y2 }, { width, height });
}

/**
 * Clamps one drag (in frozen-image pixels) to the image and returns null when
 * it is too small to be a real selection. A drag may run in any direction.
 */
export function normalizeSelection(start, end, bounds) {
    const width = Math.max(0, Math.round(Number(bounds?.width) || 0));
    const height = Math.max(0, Math.round(Number(bounds?.height) || 0));
    if (width === 0 || height === 0) return null;
    const clamp = (value, max) => Math.max(0, Math.min(max, Math.round(Number(value) || 0)));
    const x1 = clamp(Math.min(start.x, end.x), width);
    const y1 = clamp(Math.min(start.y, end.y), height);
    const x2 = clamp(Math.max(start.x, end.x), width);
    const y2 = clamp(Math.max(start.y, end.y), height);
    if (x2 - x1 < MIN_SELECTION_PX || y2 - y1 < MIN_SELECTION_PX) return null;
    return { x: x1, y: y1, width: x2 - x1, height: y2 - y1 };
}

/**
 * Keyboard contract of the frozen overlay: Esc discards; Enter confirms the
 * selection, or the whole screen when there is none.
 */
export function captureKeyAction(key, hasSelection) {
    if (key === "Escape") return "cancel";
    if (key === "Enter") return hasSelection ? "confirm" : "confirm-full";
    return "ignore";
}

/** Chips offered after the capture becomes an attachment; they never send. */
export const QUICK_SUGGESTIONS = Object.freeze([
    { label: "Explicar", text: "Explica esta captura: " },
    { label: "Resumir", text: "Resume esta captura: " },
    { label: "Revisar", text: "Revisa esta captura y dime si hay algo raro: " },
]);

/** Stable, path-free attachment name for the cropped PNG. */
export function captureFileName(selection, nowMillis) {
    const stamp = new Date(Number(nowMillis) || 0).toISOString().replace(/[:.]/g, "-");
    const shape = selection ? `${selection.width}x${selection.height}` : "pantalla";
    return `captura-${shape}-${stamp}.png`;
}
