// Presentation builder (presentations F1): turns image files into a .pptx
// through the python-pptx script, using the owner's template so the deck keeps
// its layouts and theme.
//
// Why Python and not pptxgenjs: pptxgenjs creates a presentation from scratch
// and cannot read an existing .pptx template, and reusing the owner's template
// is the requirement. The trade-off is one documented runtime requirement:
// Python 3 with `python-pptx` installed. The server stays zero-npm-dependency.
//
// Boundaries kept here:
//   - Template names resolve through presentation-templates.mjs (accent/case
//     insensitive); an unknown name lists what exists instead of guessing.
//   - Images are absolute paths to regular files with a supported extension,
//     at most 40 per deck; sizes are capped by the caller/store that produced
//     them (the phone media pull caps each file at 20 MiB).
//   - The script runs with an argv array and no shell.
//   - Titles, file names and paths never reach the log: only counts.

import { execFile } from "node:child_process";
import { statSync } from "node:fs";
import { extname, isAbsolute, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import {
    ensureBuiltinTemplate,
    listPresentationTemplates,
    resolvePresentationTemplate,
    templateDisplayName,
} from "./presentation-templates.mjs";

/** Absolute path of the builder script. */
export const PRESENTATION_SCRIPT_PATH = fileURLToPath(
    new URL("../scripts/presentation-build.py", import.meta.url),
);

export const MAX_PRESENTATION_IMAGES = 40;
export const MAX_PRESENTATION_TITLE_CHARS = 120;
export const MAX_PRESENTATION_SUBTITLE_CHARS = 160;

const BUILD_TIMEOUT_MS = 120_000;
const IMAGE_EXTENSIONS = new Set(["png", "jpg", "jpeg", "gif", "bmp", "tif", "tiff"]);

function typedError(code, message, extra = null) {
    const err = new Error(message);
    err.code = code;
    if (extra && typeof extra === "object") Object.assign(err, extra);
    return err;
}

function defaultRun(command, args, options) {
    return new Promise((resolvePromise, rejectPromise) => {
        execFile(command, args, options, (error, stdout, stderr) => {
            if (error) {
                const detail = String(stderr || "").trim();
                rejectPromise(typedError(
                    error.code === "ENOENT" ? "ENOENT" : "BUILD_FAILED",
                    detail || error.message || "presentation build failed",
                ));
                return;
            }
            resolvePromise({ stdout: String(stdout || ""), stderr: String(stderr || "") });
        });
    });
}

/**
 * @param {{
 *   templatesDir: string,
 *   scriptPath?: string,
 *   python?: string,
 *   run?: (command: string, args: string[], options: object) => Promise<{stdout: string, stderr: string}>,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createPresentationBuilder({
    templatesDir,
    scriptPath = PRESENTATION_SCRIPT_PATH,
    python = process.env.IDUPI_PYTHON?.trim() || "python",
    run = defaultRun,
    log = console,
} = {}) {
    if (typeof templatesDir !== "string" || templatesDir.length === 0) {
        throw new Error("templatesDir is required");
    }

    async function runScript(args) {
        try {
            return await run(python, [scriptPath, ...args], {
                windowsHide: true,
                timeout: BUILD_TIMEOUT_MS,
                maxBuffer: 1024 * 1024,
            });
        } catch (err) {
            if (err && err.code === "ENOENT") {
                throw typedError(
                    "PYTHON_MISSING",
                    "python was not found; install Python 3 with python-pptx",
                );
            }
            const detail = String(err && err.message ? err.message : "");
            if (/module named ['"]?pptx|python-pptx/i.test(detail)) {
                throw typedError(
                    "PYTHON_MISSING",
                    "python-pptx is not installed; run: python -m pip install --user -r idupi-server/scripts/requirements-presentations.txt",
                );
            }
            throw err;
        }
    }

    async function ensureBuiltin() {
        return ensureBuiltinTemplate(templatesDir, {
            ensureBuiltinFile: async (path) => {
                await runScript(["--make-template", path]);
            },
        });
    }

    function listTemplates() {
        return listPresentationTemplates(templatesDir);
    }

    function resolveTemplate(name) {
        return resolvePresentationTemplate(templatesDir, name);
    }

    /**
     * @param {{
     *   template: string,
     *   title: string,
     *   subtitle?: string,
     *   images: string[],
     *   notes?: boolean,
     *   outPath: string,
     * }} input
     * @returns {Promise<{ slides: number, template: string, path: string, name: string }>}
     */
    async function build({ template, title, subtitle = "", images, notes = false, outPath }) {
        if (typeof title !== "string" || title.trim().length === 0) {
            throw typedError("INVALID_TITLE", "title is required");
        }
        if (title.length > MAX_PRESENTATION_TITLE_CHARS) {
            throw typedError("INVALID_TITLE", "title is too long");
        }
        if (subtitle && subtitle.length > MAX_PRESENTATION_SUBTITLE_CHARS) {
            throw typedError("INVALID_SUBTITLE", "subtitle is too long");
        }
        if (typeof outPath !== "string" || !isAbsolute(outPath)) {
            throw typedError("INVALID_PATH", "output path must be absolute");
        }
        if (!Array.isArray(images) || images.length === 0) {
            throw typedError("INVALID_IMAGE", "at least one image is required");
        }
        if (images.length > MAX_PRESENTATION_IMAGES) {
            throw typedError(
                "TOO_MANY_IMAGES",
                `at most ${MAX_PRESENTATION_IMAGES} images per presentation`,
            );
        }

        const resolvedImages = [];
        for (const image of images) {
            if (typeof image !== "string" || !isAbsolute(image)) {
                throw typedError("INVALID_IMAGE", "every image needs an absolute path");
            }
            const path = resolve(image);
            let info;
            try {
                info = statSync(path);
            } catch {
                throw typedError("INVALID_IMAGE", "an image is missing");
            }
            if (!info.isFile() || info.size <= 0) {
                throw typedError("INVALID_IMAGE", "an image is not a readable file");
            }
            const extension = extname(path).slice(1).toLowerCase();
            if (!IMAGE_EXTENSIONS.has(extension)) {
                throw typedError("INVALID_IMAGE", "an image type is not supported");
            }
            resolvedImages.push(path);
        }

        await ensureBuiltin();
        const found = resolvePresentationTemplate(templatesDir, template);
        if (!found) {
            throw typedError("UNKNOWN_TEMPLATE", "unknown template", {
                available: listPresentationTemplates(templatesDir),
            });
        }

        const args = [
            "--template", found.path,
            "--out", outPath,
            "--title", title,
            ...(subtitle ? ["--subtitle", subtitle] : []),
            ...(notes ? ["--notes"] : []),
            ...resolvedImages,
        ];
        const result = await runScript(args);
        const slidesMatch = /slides:(\d+)/.exec(result.stdout || "");
        const slides = slidesMatch ? Number(slidesMatch[1]) : resolvedImages.length + 1;
        log?.info?.(`[presentation] ${slides} diapositivas`);
        return {
            slides,
            template: found.name,
            path: outPath,
            name: `${templateDisplayName(title) || "presentacion"}.pptx`,
        };
    }

    return {
        templatesDir,
        ensureBuiltin,
        listTemplates,
        resolveTemplate,
        build,
        python,
        scriptPath,
        // Used by tests to point the module at a fake runtime.
        runScript,
    };
}
