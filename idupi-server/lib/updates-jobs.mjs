// Updates apply jobs (updates-inbox T3, S4/S5/S9).
//
// One owner action starts one job, and the job is the only place an installer
// ever runs. Rules that keep this safe with untrusted feed data:
//
// - the argv comes from the server's current feed item, looked up by id; the
//   request body only names ids. A body can never inject a command.
// - only `npm` and `winget` may be argv[0], and every argument must be a
//   non-empty string without NUL.
// - `npm` on Windows is a .cmd shim, so the resolved npm-cli.js runs under the
//   same node binary as this server: execFile(process.execPath, [npmCliJs,
//   ...args]). No shell, no .cmd.
// - installs are queued behind ONE global promise chain: two jobs never touch
//   the package manager at the same time.
// - records and notes never carry whole stdout; each item keeps at most the
//   last ~2000 chars as `outputTail`.
//
// Item statuses: queued -> previewing -> applying -> applied|failed, or the
// three terminal shortcuts manual (no update argv: `note` is the item's joined
// notes), awaiting_confirmation (owner jobs whose verdict is review/unchecked:
// `note` carries the preview reason) and skipped (auto jobs with a non
// compatible verdict). An install is only "applied" until the feed is re-read:
// a successful refresh that still lists the same `latest` turns it into
// UPDATES_STILL_OUTDATED, while a failed refresh leaves it applied with
// UPDATES_VERIFY_PENDING.
//
// Only the three exact argv shapes idu-pi emits are accepted, each bound to its
// own feed item (name/id/latest): npm install -g with an optional
// --allow-scripts, the fixed winget upgrade flag set, and `idu-pi update <flag>`
// for `family:<name>` items only (--idupi for idu-pi, --<name> otherwise)
// through the T1 resolver. Anything else fails UPDATES_BAD_ARGV unrun.
//
// Lifecycle: at most MAX_UNRESOLVED_JOBS live jobs (running or awaiting), an id
// in a live job cannot be started again (UPDATES_ALREADY_ACTIVE), and auto
// updates skip every id a live job still owns. Failure codes: UPDATES_BAD_ARGV,
// UPDATES_UNSUPPORTED_INSTALLER, UPDATES_INSTALLER_NOT_FOUND,
// UPDATES_INSTALL_FAILED, UPDATES_INSTALL_TIMEOUT, UPDATES_STILL_OUTDATED,
// UPDATES_VERIFY_PENDING, UPDATES_BAD_PREVIEW, UPDATES_TOO_MANY_JOBS,
// UPDATES_ALREADY_ACTIVE and the idu-pi CLI codes from a failed preview.
//
// The job map mirrors the health refresh jobs: MAX_JOBS with TTL pruning of
// finished jobs, created/started/finished stamps and GET by id.

import { execFile as nodeExecFile } from "node:child_process";
import { randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { dirname, join } from "node:path";

import { IDUPI_CLI_ERROR_CODES } from "./idupi-cli.mjs";

export const MAX_JOBS = 20;
export const MAX_UNRESOLVED_JOBS = 5;
export const JOB_TTL_MS = 30 * 60 * 1000;
export const MAX_OUTPUT_TAIL_CHARS = 2000;
export const MAX_INSTALL_OUTPUT_BYTES = 8 * 1024 * 1024;
export const DEFAULT_PREVIEW_TIMEOUT_MS = 120000;
export const DEFAULT_INSTALL_TIMEOUT_MS = 900000;

/** The only installers the feed may name; anything else is refused unrun. */
export const ALLOWED_INSTALLERS = new Set(["npm", "winget", "idu-pi"]);

/** Every winget flag idu-pi passes after `--id <package>`, in order. */
const WINGET_UPDATE_TAIL = Object.freeze([
    "--exact",
    "--silent",
    "--accept-package-agreements",
    "--accept-source-agreements",
    "--disable-interactivity",
]);

/** `idu-pi update <flag>`: one lowercase family flag, e.g. --engram. */
const IDUPI_UPDATE_FLAG = /^--[a-z0-9][a-z0-9-]{0,40}$/;

/** npm's JS entry point next to the node binary that runs this server. */
export const DEFAULT_NPM_CLI_PATH = join(
    dirname(process.execPath),
    "node_modules",
    "npm",
    "bin",
    "npm-cli.js",
);

const JOB_ID_PREFIX = "upj";
const MAX_ERROR_CHARS = 300;
const MAX_ITEM_NOTE_CHARS = 300;

const ACTIVE_ITEM_STATUSES = new Set(["queued", "previewing", "applying"]);
const ID_TERMINAL_STATUSES = new Set(["manual", "applied", "failed", "skipped"]);

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function clip(value, maxChars) {
    const text = String(value ?? "");
    return text.length > maxChars ? text.slice(0, maxChars) : text;
}

/** Last [maxChars] of combined output, so a big install log stays bounded. */
function outputTail(value, maxChars = MAX_OUTPUT_TAIL_CHARS) {
    const text = String(value ?? "");
    return text.length > maxChars ? text.slice(-maxChars) : text;
}

function previewErrorCode(err) {
    const code = typeof err?.code === "string" ? err.code : "";
    if (IDUPI_CLI_ERROR_CODES.has(code)) return code;
    if (code === "UPDATES_BAD_PREVIEW") return code;
    return "UPDATES_PREVIEW_FAILED";
}

function shortMessage(err, fallback) {
    return clip(err?.message || fallback, MAX_ERROR_CHARS);
}

/**
 * B1: validates one job item's argv against the exact shape idu-pi emits for
 * that item (inventory.ts:382/413/454, doctor.ts:245/285/312). Binding the
 * argv to the item means a tampered or stale feed entry can never turn an
 * update into an arbitrary command: a URL, a path, a tarball, a git spec, an
 * extra flag or a mismatched version/name is refused before anything runs.
 *
 * @param {{ id: string, name: string, to: unknown, argv: unknown }} item
 * @returns {{ ok: true, kind: "npm"|"winget"|"idupi", args?: string[], flag?: string }
 *   | { ok: false, code: string, message: string }}
 */
function classifyInstaller(item) {
    const argv = item.argv;
    if (!Array.isArray(argv) || argv.length === 0) {
        return {
            ok: false,
            code: "UPDATES_BAD_ARGV",
            message: "the update command is empty",
        };
    }
    for (const part of argv) {
        if (typeof part !== "string" || part.length === 0 || part.includes("\u0000")) {
            return {
                ok: false,
                code: "UPDATES_BAD_ARGV",
                message: "the update command has an invalid argument",
            };
        }
    }

    const installer = argv[0];
    if (installer === "npm") {
        if (!matchesNpmUpdate(item, argv)) {
            return {
                ok: false,
                code: "UPDATES_BAD_ARGV",
                message: "the npm update command does not match the item",
            };
        }
        return { ok: true, kind: "npm", args: argv.slice(1) };
    }
    if (installer === "winget") {
        if (!matchesWingetUpdate(item, argv)) {
            return {
                ok: false,
                code: "UPDATES_BAD_ARGV",
                message: "the winget update command does not match the item",
            };
        }
        return { ok: true, kind: "winget", args: argv.slice(1) };
    }
    if (installer === "idu-pi") {
        if (!matchesIduPiUpdate(item, argv)) {
            return {
                ok: false,
                code: "UPDATES_BAD_ARGV",
                message: "the idu-pi update command does not match the item",
            };
        }
        return { ok: true, kind: "idupi", flag: argv[2] };
    }
    return {
        ok: false,
        code: "UPDATES_UNSUPPORTED_INSTALLER",
        message: `installing through "${clip(installer, 80)}" is not supported`,
    };
}

/**
 * npm: ["npm","install","-g",`${name}@${latest|latest}`] with at most one
 * `--allow-scripts=${name}`. Anything else (URL, path, registry, extra flags,
 * another version or name) does not match.
 */
function matchesNpmUpdate(item, argv) {
    if (argv.length !== 4 && argv.length !== 5) return false;
    if (argv[1] !== "install" || argv[2] !== "-g") return false;
    const name = item.name;
    const latest = item.to;
    if (typeof name !== "string" || name.length === 0) return false;
    if (typeof latest !== "string" || latest.length === 0) return false;
    const packageArg = argv[3];
    if (packageArg !== `${name}@${latest}` && packageArg !== `${name}@latest`) return false;
    if (argv.length === 5 && argv[4] !== `--allow-scripts=${name}`) return false;
    return true;
}

/**
 * winget: exactly the shape idu-pi emits, with the package taken from the
 * item id minus its "winget:" prefix.
 */
function matchesWingetUpdate(item, argv) {
    if (argv.length !== 4 + WINGET_UPDATE_TAIL.length) return false;
    if (argv[1] !== "upgrade" || argv[2] !== "--id") return false;
    const prefix = "winget:";
    if (!item.id.startsWith(prefix)) return false;
    const expectedId = item.id.slice(prefix.length);
    if (expectedId.length === 0 || argv[3] !== expectedId) return false;
    return WINGET_UPDATE_TAIL.every((flag, index) => argv[4 + index] === flag);
}

/**
 * idu-pi: ["idu-pi","update",flag] only for family items, with the one flag
 * doctor.ts emits for that family: `--idupi` for idu-pi itself, `--<name>` for
 * the rest. A non-family id or another flag never runs.
 */
function matchesIduPiUpdate(item, argv) {
    if (argv.length !== 3 || argv[1] !== "update") return false;
    if (item.id !== `family:${item.name}`) return false;
    const expected = item.name === "idu-pi" ? "--idupi" : `--${item.name}`;
    return argv[2] === expected && IDUPI_UPDATE_FLAG.test(argv[2]);
}

/**
 * The updates job registry: preview, apply, confirm and auto-update.
 *
 * @param {{
 *   cli: { runJson: (args: string[], options?: { timeoutMs?: number }) => Promise<object> },
 *   service: { get: () => object, refresh: () => Promise<object> },
 *   execFileImpl?: Function,
 *   npmCliPath?: string,
 *   getSettings?: () => { autoUpdate?: boolean },
 *   now?: () => Date,
 *   log?: { warn?: Function },
 *   previewTimeoutMs?: number,
 *   installTimeoutMs?: number,
 * }} options
 */
export function createUpdatesJobs({
    cli,
    service,
    execFileImpl = nodeExecFile,
    npmCliPath = DEFAULT_NPM_CLI_PATH,
    getSettings = () => ({ autoUpdate: false }),
    now = () => new Date(),
    log = console,
    previewTimeoutMs = DEFAULT_PREVIEW_TIMEOUT_MS,
    installTimeoutMs = DEFAULT_INSTALL_TIMEOUT_MS,
} = {}) {
    if (!cli || typeof cli.runJson !== "function") {
        throw new TypeError("createUpdatesJobs requires cli.runJson");
    }
    if (!service || typeof service.get !== "function" || typeof service.refresh !== "function") {
        throw new TypeError("createUpdatesJobs requires a feed service");
    }

    /** @type {Map<string, object>} */
    const jobs = new Map();
    /** One promise chain shared by every job: installs never overlap. */
    let installQueue = Promise.resolve();

    function feedItems() {
        const feed = service.get();
        return Array.isArray(feed?.items) ? feed.items : [];
    }

    function toJobItem(feedItem) {
        const notes = Array.isArray(feedItem.notes)
            ? feedItem.notes.filter((note) => typeof note === "string" && note.length > 0)
            : [];
        return {
            id: String(feedItem.id),
            name: typeof feedItem.name === "string" && feedItem.name.length > 0
                ? feedItem.name
                : String(feedItem.id),
            from: feedItem.installed ?? null,
            to: feedItem.latest ?? null,
            verdict: null,
            status: "queued",
            code: null,
            note: null,
            outputTail: null,
            // Private: the argv this job will run and the manual notes. The
            // argv is copied so a later feed refresh cannot change it.
            argv: Array.isArray(feedItem.update)
                ? [...feedItem.update]
                : (feedItem.update === null || feedItem.update === undefined
                    ? null
                    : feedItem.update),
            notes,
        };
    }

    /** Public copy: the private argv/notes never leave this module. */
    function publicJob(job) {
        return {
            id: job.id,
            status: job.status,
            origin: job.origin,
            createdAt: job.createdAt,
            startedAt: job.startedAt,
            finishedAt: job.finishedAt,
            items: job.items.map((item) => ({
                id: item.id,
                name: item.name,
                from: item.from,
                to: item.to,
                verdict: item.verdict,
                status: item.status,
                code: item.code,
                note: item.note,
                outputTail: item.outputTail,
            })),
        };
    }

    function finishItem(item, status, { code = null, note = null } = {}) {
        item.status = status;
        item.code = code;
        item.note = note;
    }

    function pruneJobs() {
        const cutoff = now().getTime() - JOB_TTL_MS;
        for (const [id, job] of jobs) {
            if (!job.finishedAt) continue;
            const finished = Date.parse(job.finishedAt);
            if (Number.isFinite(finished) && finished < cutoff) jobs.delete(id);
        }
        // Live jobs (running or awaiting confirmation) are never evicted; the
        // cap only drops older finished ones.
        while (jobs.size > MAX_JOBS) {
            let victim = null;
            for (const [id, job] of jobs) {
                if (job.status === "running" || job.status === "awaiting_confirmation") continue;
                victim = id;
                break;
            }
            if (victim === null) break;
            jobs.delete(victim);
        }
    }

    /** Jobs the owner can still act on; they count against MAX_UNRESOLVED_JOBS. */
    function unresolvedJobs() {
        const live = [];
        for (const job of jobs.values()) {
            if (job.status === "running" || job.status === "awaiting_confirmation") {
                live.push(job);
            }
        }
        return live;
    }

    function computeStatus(job) {
        if (job.items.some((item) => ACTIVE_ITEM_STATUSES.has(item.status))) return "running";
        if (job.items.some((item) => item.status === "awaiting_confirmation")) {
            return "awaiting_confirmation";
        }
        return "done";
    }

    /**
     * Recomputes the job status. Whenever no install or preview is in flight it
     * re-reads the feed for the items installed since the last check, even if
     * other items still await confirmation, and then reports running, awaiting
     * or done. Serialized per job so overlapping terminal events cannot verify
     * twice.
     */
    function settle(job) {
        if (job.settling) return job.settling;
        job.settling = (async () => {
            for (;;) {
                const status = computeStatus(job);
                if (status === "running") {
                    job.status = "running";
                    return;
                }
                if (job.pendingCheck.size > 0) {
                    const ids = [...job.pendingCheck];
                    job.pendingCheck.clear();
                    await verifyInstalled(job, ids);
                    continue;
                }
                if (status === "awaiting_confirmation") {
                    job.status = "awaiting_confirmation";
                    return;
                }
                job.status = "done";
                if (!job.finishedAt) job.finishedAt = now().toISOString();
                return;
            }
        })().finally(() => {
            job.settling = null;
        });
        return job.settling;
    }

    /**
     * S8: a failed re-read proves nothing, so an item only fails as still
     * outdated after a successful refresh (B4). Otherwise it stays applied and
     * reports UPDATES_VERIFY_PENDING.
     */
    async function verifyInstalled(job, ids) {
        let feed = null;
        let readFailed = false;
        try {
            feed = await service.refresh();
        } catch (err) {
            readFailed = true;
            log?.warn?.(`[updates] job ${job.id} could not re-read the feed: ${(err && err.code) || "error"}`);
        }
        if (readFailed || !feed || feed.error) {
            markVerifyPending(job, ids);
            return;
        }
        markStillOutdated(job, ids);
    }

    function markVerifyPending(job, ids) {
        const wanted = new Set(ids);
        for (const item of job.items) {
            if (!wanted.has(item.id) || item.status !== "applied") continue;
            finishItem(item, "applied", {
                code: "UPDATES_VERIFY_PENDING",
                note: "the feed could not be re-read after the install; the result is unverified",
            });
        }
    }

    /**
     * S8: an item disappears from the inbox once updated. The same id with the
     * same `latest` still flagged is a failed install, not a success.
     */
    function markStillOutdated(job, ids) {
        const wanted = new Set(ids);
        const items = feedItems();
        for (const item of job.items) {
            if (!wanted.has(item.id) || item.status !== "applied") continue;
            const fresh = items.find((candidate) => candidate && candidate.id === item.id);
            if (!fresh) continue;
            const latest = typeof fresh.latest === "string" && fresh.latest.length > 0
                ? fresh.latest
                : null;
            if (fresh.updateAvailable === true && latest !== null && latest === item.to) {
                finishItem(item, "failed", {
                    code: "UPDATES_STILL_OUTDATED",
                    note: "the item still reports the same newer version after the install",
                });
            }
        }
    }

    /** Runs one installer with stdin closed; resolves, never rejects. */
    function runProcess(file, args) {
        return new Promise((resolve) => {
            let settled = false;
            const settleRun = (value) => {
                if (settled) return;
                settled = true;
                resolve(value);
            };
            let child;
            try {
                child = execFileImpl(
                    file,
                    args,
                    {
                        timeout: installTimeoutMs,
                        windowsHide: true,
                        maxBuffer: MAX_INSTALL_OUTPUT_BYTES,
                        encoding: "utf8",
                    },
                    (err, stdout, stderr) => {
                        const output = `${stdout ?? ""}${stderr ?? ""}`;
                        if (!err) {
                            settleRun({ ok: true, output });
                            return;
                        }
                        if (err.code === "ENOENT") {
                            settleRun({
                                ok: false,
                                code: "UPDATES_INSTALLER_NOT_FOUND",
                                message: "the installer executable was not found",
                                output,
                            });
                            return;
                        }
                        if (err.killed || err.signal) {
                            settleRun({
                                ok: false,
                                code: "UPDATES_INSTALL_TIMEOUT",
                                message: `the installer did not finish within ${installTimeoutMs} ms`,
                                output,
                            });
                            return;
                        }
                        const exit = err.code !== undefined && err.code !== null
                            ? `exit ${err.code}`
                            : "error";
                        settleRun({
                            ok: false,
                            code: "UPDATES_INSTALL_FAILED",
                            message: `the installer failed (${exit})`,
                            output,
                        });
                    },
                );
            } catch (err) {
                settleRun({
                    ok: false,
                    code: err?.code === "ENOENT"
                        ? "UPDATES_INSTALLER_NOT_FOUND"
                        : "UPDATES_INSTALL_FAILED",
                    message: "the installer could not start",
                    output: "",
                });
                return;
            }
            // One-shot runs get no stdin: an inherited pipe can block a CLI.
            try {
                child?.stdin?.end?.();
            } catch {
                // A fake or already-exited child has nothing to close.
            }
        });
    }

    async function executeInstall(job, item) {
        const target = classifyInstaller(item);
        if (!target.ok) {
            finishItem(item, "failed", { code: target.code, note: target.message });
            return;
        }

        let file;
        let args;
        if (target.kind === "npm") {
            if (
                typeof npmCliPath !== "string" ||
                npmCliPath.length === 0 ||
                !existsSync(npmCliPath)
            ) {
                finishItem(item, "failed", {
                    code: "UPDATES_INSTALLER_NOT_FOUND",
                    note: "npm's cli.js was not found next to the running Node.js",
                });
                return;
            }
            file = process.execPath;
            args = [npmCliPath, ...target.args];
        } else if (target.kind === "winget") {
            // libuv resolves winget.exe from PATH; no shell, no .cmd.
            file = "winget";
            args = target.args;
        } else {
            // idu-pi updates its own family through the T1 resolver: the same
            // node binary runs the resolved cli.js, never the .ps1/.cmd shim.
            let cliJs;
            try {
                if (!cli || typeof cli.resolve !== "function") {
                    throw typedError(
                        "IDUPI_CLI_NOT_FOUND",
                        "the idu-pi CLI resolver is not available",
                    );
                }
                cliJs = cli.resolve();
            } catch (err) {
                finishItem(item, "failed", {
                    code: "UPDATES_INSTALLER_NOT_FOUND",
                    note: shortMessage(err, "the idu-pi CLI could not be resolved"),
                });
                return;
            }
            if (typeof cliJs !== "string" || cliJs.length === 0) {
                finishItem(item, "failed", {
                    code: "UPDATES_INSTALLER_NOT_FOUND",
                    note: "the idu-pi CLI could not be resolved",
                });
                return;
            }
            file = process.execPath;
            args = [cliJs, "update", target.flag];
        }

        const result = await runProcess(file, args);
        item.outputTail = outputTail(result.output);
        if (result.ok) {
            finishItem(item, "applied");
            return;
        }
        finishItem(item, "failed", { code: result.code, note: result.message });
    }

    /** Queues one install behind every other install in this process. */
    function enqueueInstall(job, item) {
        const run = installQueue.then(
            () => executeInstall(job, item),
            () => executeInstall(job, item),
        );
        installQueue = run.then(() => {}, () => {});
        return run;
    }

    async function runItem(job, item) {
        if (item.argv === null) {
            item.status = "manual";
            item.note = item.notes.length > 0 ? item.notes.join("\n") : null;
            return;
        }

        item.status = "previewing";
        let payload;
        try {
            payload = await cli.runJson(["updates", "--preview", item.id, "--json"], {
                timeoutMs: previewTimeoutMs,
            });
        } catch (err) {
            finishItem(item, "failed", {
                code: previewErrorCode(err),
                note: shortMessage(err, "the update preview failed"),
            });
            return;
        }

        const preview = payload && typeof payload === "object" ? payload.preview : null;
        if (!preview || typeof preview !== "object" || Array.isArray(preview)) {
            finishItem(item, "failed", {
                code: "UPDATES_BAD_PREVIEW",
                note: "idu-pi updates --preview returned an unexpected shape",
            });
            return;
        }
        const verdict = typeof preview.verdict === "string" && preview.verdict.length > 0
            ? preview.verdict
            : "unchecked";
        item.verdict = verdict;

        if (verdict === "compatible") {
            item.status = "applying";
            job.pendingCheck.add(item.id);
            await enqueueInstall(job, item);
            return;
        }
        if (job.origin === "auto") {
            // S5/A3: automatic updates apply only compatible items.
            item.status = "skipped";
            return;
        }
        item.status = "awaiting_confirmation";
        item.note = typeof preview.reason === "string" && preview.reason.trim().length > 0
            ? clip(preview.reason.trim(), MAX_ITEM_NOTE_CHARS)
            : null;
    }

    async function runJob(job) {
        try {
            for (const item of job.items) {
                await runItem(job, item);
            }
        } catch (err) {
            log?.warn?.(`[updates] job ${job.id} failed: ${(err && err.message) || "error"}`);
            for (const item of job.items) {
                if (ACTIVE_ITEM_STATUSES.has(item.status)) {
                    finishItem(item, "failed", {
                        code: "UPDATES_JOB_FAILED",
                        note: "the update job stopped unexpectedly",
                    });
                }
            }
        } finally {
            await settle(job);
        }
    }

    /**
     * Starts one job. Unknown ids, a sixth live job and an id already handled
     * by a live job all fail before the job exists, so a request can never
     * partially start one.
     */
    function start({ ids, origin = "owner" } = {}) {
        const requested = Array.isArray(ids)
            ? [...new Set(ids.filter((id) => typeof id === "string" && id.length > 0))]
            : [];
        if (requested.length === 0) {
            throw typedError("UPDATES_BAD_REQUEST", "at least one update id is required");
        }

        const live = unresolvedJobs();
        if (live.length >= MAX_UNRESOLVED_JOBS) {
            throw typedError(
                "UPDATES_TOO_MANY_JOBS",
                `too many update jobs are still active (max ${MAX_UNRESOLVED_JOBS})`,
            );
        }
        // B3a: an item still being handled by a live job is not started again.
        for (const job of live) {
            for (const item of job.items) {
                if (!requested.includes(item.id)) continue;
                if (ID_TERMINAL_STATUSES.has(item.status)) continue;
                throw typedError(
                    "UPDATES_ALREADY_ACTIVE",
                    `update already active: ${item.id}`,
                );
            }
        }

        const items = feedItems();
        const selected = requested.map(
            (id) => items.find((item) => item && item.id === id) ?? null,
        );
        if (selected.some((item) => item === null)) {
            throw typedError("UPDATE_NOT_FOUND", "update not found in the current feed");
        }

        const job = {
            id: `${JOB_ID_PREFIX}-${randomBytes(6).toString("hex")}`,
            status: "running",
            origin: origin === "auto" ? "auto" : "owner",
            createdAt: now().toISOString(),
            startedAt: null,
            finishedAt: null,
            items: selected.map(toJobItem),
            pendingCheck: new Set(),
            settling: null,
        };
        jobs.set(job.id, job);
        pruneJobs();
        job.startedAt = now().toISOString();

        runJob(job).catch((err) => {
            log?.warn?.(`[updates] job ${job.id} crashed: ${(err && err.message) || "error"}`);
        });
        return publicJob(job);
    }

    /** Moves every requested id from awaiting_confirmation into the queue. */
    function confirm(jobId, ids) {
        const job = jobs.get(jobId);
        if (!job) throw typedError("UPDATE_JOB_NOT_FOUND", "update job not found");

        const requested = Array.isArray(ids) ? [...new Set(ids)] : [];
        for (const id of requested) {
            const item = job.items.find((candidate) => candidate.id === id);
            if (!item || item.status !== "awaiting_confirmation") {
                throw typedError("UPDATES_NOT_AWAITING", "this item is not waiting for confirmation");
            }
        }
        for (const id of requested) {
            const item = job.items.find((candidate) => candidate.id === id);
            item.status = "applying";
            item.code = null;
            job.pendingCheck.add(item.id);
            enqueueInstall(job, item).then(
                () => settle(job),
                () => settle(job),
            );
        }
        settle(job);
        return publicJob(job);
    }

    function get(jobId) {
        const job = jobs.get(jobId);
        return job ? publicJob(job) : null;
    }

    function list() {
        return [...jobs.values()].map(publicJob);
    }

    /**
     * A3: after a scheduled refresh, apply every compatible-looking item with a
     * command, but never while another job is running, never a manual item and
     * never an id that already belongs to a live job (B3c).
     */
    function autoUpdate() {
        let settings;
        try {
            settings = typeof getSettings === "function" ? getSettings() : null;
        } catch (err) {
            log?.warn?.(`[updates] could not read the auto-update setting: ${(err && err.code) || "error"}`);
            return null;
        }
        if (!settings || settings.autoUpdate !== true) return null;

        const live = unresolvedJobs();
        for (const job of live) {
            if (job.status === "running") return null;
        }
        const busy = new Set();
        for (const job of live) {
            for (const item of job.items) busy.add(item.id);
        }

        const ids = feedItems()
            .filter((item) => (
                item &&
                item.updateAvailable === true &&
                Array.isArray(item.update) &&
                item.update.length > 0 &&
                !busy.has(item.id)
            ))
            .map((item) => item.id);
        if (ids.length === 0) return null;

        try {
            return start({ ids, origin: "auto" });
        } catch (err) {
            log?.warn?.(`[updates] auto-update could not start: ${(err && err.code) || "error"}`);
            return null;
        }
    }

    return { start, confirm, get, list, autoUpdate };
}
