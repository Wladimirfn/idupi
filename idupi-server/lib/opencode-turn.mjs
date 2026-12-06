// ============================================================================
// idupi-server/lib/opencode-turn.mjs
//
// Shared OpenCode v2 building blocks for owner chat turns (desk + phone).
//
// The runner is the transport boundary; OPENCODE_CONFIG_CONTENT is the
// enforcement point for which CLIs and file tools OpenCode may use:
//
//   opencode run --standalone --format json --archived --agent build
//                -m provider/model[#variant] <prompt>
//
//   - `--standalone` is required: the shared background service does not
//     inherit OPENCODE_CONFIG_CONTENT (docs/r8-runner-security.md).
//   - `--agent build` is pinned; the owner's default_agent must never decide
//     the tool surface.
//   - `--auto` is never passed.
//   - The model selector is `provider/model#variant`. The variant is appended
//     only when the catalog lists efforts for that model and the configured
//     effort is one of them. v2.4.3 `run --help` has no --variant flag; the
//     documented selector suffix is the variant.
//   - The permission profile is deny-all first and exact allows after it.
//     OPENCODE_CONFIG_CONTENT outranks a hostile project or global config.
//
// Privacy: this module never logs prompts, commands, file names or model
// output. Step summaries drop command arguments. Shell commands are kept only
// in memory for the identical-step guard, never persisted or printed.
// ============================================================================

/** Shipped agent pinned for runner turns (never the owner's default_agent). */
export const OPENCODE_TURN_AGENT = "build";

/** Same output ceiling as the Claude runners. */
export const OPENCODE_MAX_OUTPUT_BYTES = 8 * 1024 * 1024;

/** Forward slashes keep permission patterns stable on Windows. */
export function normalizeToolPath(value) {
    return String(value ?? "").replace(/\\/g, "/");
}

/** The exact command prefix the model must use; quoted only when needed. */
export function toolCommand(cliPath) {
    const path = normalizeToolPath(cliPath);
    return /\s/.test(path) ? `node "${path}"` : `node ${path}`;
}

/**
 * The `-m` value: `provider/model`, plus `#variant` when the catalog lists
 * efforts for that model and the configured effort is one of them.
 *
 * @param {{
 *   model?: string,
 *   provider?: string,
 *   effort?: string,
 *   efforts?: string[],
 * }} input
 * @returns {string}
 */
export function buildOpenCodeModelSelector({ model, provider, effort, efforts } = {}) {
    const text = typeof model === "string" ? model.trim() : "";
    if (text.length === 0) throw new Error("model is required");
    const providerText = typeof provider === "string" ? provider.trim() : "";
    const modelText = text.includes("/") || providerText.length === 0
        ? text
        : `${providerText}/${text}`;
    const variant = typeof effort === "string" ? effort.trim() : "";
    const available = Array.isArray(efforts)
        ? efforts.filter((entry) => typeof entry === "string" && entry.trim().length > 0)
        : [];
    // An empty list means the catalog does not know this model's variants: omit
    // the suffix instead of guessing one.
    return available.includes(variant) ? `${modelText}#${variant}` : modelText;
}

/**
 * Pure argv builder for one OpenCode owner turn.
 *
 * @param {{
 *   model?: string,
 *   provider?: string,
 *   effort?: string,
 *   efforts?: string[],
 *   prompt?: string,
 * }} input
 * @returns {{ command: string, args: string[] }}
 */
export function buildOpenCodeTurnArgv({
    model,
    provider,
    effort,
    efforts = [],
    prompt,
} = {}) {
    const selector = buildOpenCodeModelSelector({ model, provider, effort, efforts });
    const text = typeof prompt === "string" ? prompt : "";
    return {
        command: "opencode",
        args: [
            "run",
            // A private server inherits OPENCODE_CONFIG_CONTENT; the shared
            // background service does not.
            "--standalone",
            "--format", "json",
            // Keep scripted turns out of the owner's session lists.
            "--archived",
            "--agent", OPENCODE_TURN_AGENT,
            "-m", selector,
            text,
        ],
    };
}

/** Secrets every desktop file tool must deny, whatever folder it reads. */
const SECRET_RESOURCES = [
    "**/.idupi-token*",
    "*/.idupi-token*",
    "**/keystore.properties",
    "**/local.properties",
    "**/*.keystore",
    "**/*.jks",
];

function denyRules(actions, resources) {
    return actions.flatMap((action) => resources.map(
        (resource) => ({ action, resource, effect: "deny" }),
    ));
}

/**
 * Desk permission JSON. The owner rule (2026-12-06) is that nothing the owner
 * can legitimately ask is blocked inside an owner turn:
 *
 *   - both IDUPI CLIs may run (`idupi-desk` runs any command under its own
 *     approval/trust flow; `idupi-phone` is the phone channel);
 *   - read/glob/grep/list may open any folder;
 *   - edit/write may change files (V2's `edit` action covers edit, write and
 *     patch);
 *   - raw shell is allowed only through those two CLIs. Any other command is
 *     refused by the tool runner, so the prompt tells the model to use
 *     `idupi-desk run "<command>"` instead of failing.
 *
 * Secret paths stay denied after the broad allows: last match wins.
 *
 * @param {{
 *   deskCliPath?: string,
 *   phoneCliPath?: string,
 *   tokenPath?: string,
 *   dataDir?: string,
 * }} input
 * @returns {string}
 */
export function buildDeskOpenCodePermissions({
    deskCliPath = "",
    phoneCliPath = "",
    tokenPath = "",
    dataDir = "",
} = {}) {
    const deskCommand = toolCommand(deskCliPath);
    const phoneCommand = toolCommand(phoneCliPath);
    const token = normalizeToolPath(tokenPath);
    const data = normalizeToolPath(dataDir);

    // The server data dir is name-scoped, exactly like the Claude desk profile:
    // the desk workspace lives under data/desk and its attachments must stay
    // readable. Only the credential-shaped names are closed.
    const resources = [
        ...SECRET_RESOURCES,
        ...(token.length > 0 ? [token] : []),
        ...(data.length > 0 ? [
            `${data}/xiaomi/**`,
            `${data}/**/*token*`,
            `${data}/**/*.key`,
            `${data}/**/credentials*`,
        ] : []),
    ];

    const permissions = [
        // Deny-all first: every later allow is an exact widening.
        { action: "*", resource: "*", effect: "deny" },
        // Any folder, for the file tools below.
        { action: "external_directory", resource: "*", effect: "allow" },
        { action: "read", resource: "*", effect: "allow" },
        { action: "glob", resource: "*", effect: "allow" },
        { action: "grep", resource: "*", effect: "allow" },
        // `list` is not a documented V2 action name, but it is a built-in tool
        // name. The rule is harmless if the tool checks `read` instead, and
        // keeps a build that checks `list` covered.
        { action: "list", resource: "*", effect: "allow" },
        // V2's `edit` action covers edit, write and patch.
        { action: "edit", resource: "*", effect: "allow" },
        // Defensive alias for a build that checks `write` as its own action.
        { action: "write", resource: "*", effect: "allow" },
        ...denyRules(["read", "grep", "glob", "list", "edit", "write"], resources),
        { action: "shell", resource: `${deskCommand} *`, effect: "allow" },
        { action: "shell", resource: `${phoneCommand} *`, effect: "allow" },
    ];

    return JSON.stringify({ permissions });
}

/**
 * Phone permission JSON: deny everything, allow exactly the phone CLI. The
 * phone bubble is the same boundary Claude has today; PC work is forwarded
 * through `idupi-phone desk ask`, never run here.
 *
 * @param {{ phoneCliPath?: string }} input
 * @returns {string}
 */
export function buildPhoneOpenCodePermissions({ phoneCliPath = "" } = {}) {
    const phoneCommand = toolCommand(phoneCliPath);
    return JSON.stringify({
        permissions: [
            { action: "*", resource: "*", effect: "deny" },
            { action: "shell", resource: `${phoneCommand} *`, effect: "allow" },
        ],
    });
}

/**
 * Parses OpenCode `--format json` NDJSON frames into text, tool steps and the
 * two runaway guards (tool-call budget and identical-step streak).
 *
 * Observed frame types (v2.4.3):
 *   step_start, text, tool_use, step_finish
 *
 * @param {{
 *   maxToolCalls?: number,
 *   maxIdenticalSteps?: number,
 *   summariseCommand?: (command: string) => string,
 *   isPassiveTool?: (tool: string) => boolean,
 * }} [options]
 */
export function createOpenCodeTurnParser({
    maxToolCalls = Infinity,
    maxIdenticalSteps = 4,
    summariseCommand = (command) => String(command ?? "").trim(),
    isPassiveTool = () => false,
} = {}) {
    const limitCalls = Number.isInteger(maxToolCalls) && maxToolCalls > 0
        ? maxToolCalls
        : Infinity;
    const limitIdentical = Number.isInteger(maxIdenticalSteps) && maxIdenticalSteps > 0
        ? maxIdenticalSteps
        : 4;
    const texts = [];
    let toolCalls = 0;
    let lastKey = "";
    let repeatStreak = 0;

    /**
     * Feeds one line and returns what the runner must do with it:
     * `{ text }`, `{ step }`, `{ budgetExceeded }` or `{ stuckLoop }`.
     * Malformed and non-JSON lines are ignored.
     */
    function pushLine(line) {
        const trimmed = String(line ?? "").trim();
        if (!trimmed.startsWith("{")) return null;
        let frame;
        try {
            frame = JSON.parse(trimmed);
        } catch {
            return null;
        }

        if (frame?.type === "text" && typeof frame.part?.text === "string") {
            const text = frame.part.text;
            if (text.length === 0) return null;
            texts.push(text);
            return { text };
        }

        if (frame?.type !== "tool_use") return null;

        toolCalls += 1;
        if (toolCalls > limitCalls) return { budgetExceeded: true };

        const part = frame.part && typeof frame.part === "object" ? frame.part : {};
        const state = part.state && typeof part.state === "object" ? part.state : {};
        const input = state.input && typeof state.input === "object" ? state.input : {};
        const tool = typeof part.tool === "string" ? part.tool : "";
        const command = typeof input.command === "string" ? input.command : "";
        const summary = tool === "shell"
            ? (summariseCommand(command) || "shell")
            : (tool || "tool");

        // The repeat key may carry the command or path (in memory only) so
        // four different commands are progress, not a loop.
        const key = tool === "shell"
            ? `shell:${command}`
            : `${tool}:${typeof input.path === "string"
                ? input.path
                : (typeof input.pattern === "string" ? input.pattern : "")}`;

        let stuckLoop = false;
        if (!isPassiveTool(tool) && key.length > `${tool}:`.length) {
            if (key === lastKey) {
                repeatStreak += 1;
                if (repeatStreak >= limitIdentical) stuckLoop = true;
            } else {
                lastKey = key;
                repeatStreak = 1;
            }
        }

        return {
            step: { kind: "cli", summary },
            stuckLoop,
        };
    }

    return {
        pushLine,
        /** The owner-facing answer: every assistant text frame, in order. */
        answer() {
            return texts.join("\n").trim();
        },
        getToolCalls() {
            return toolCalls;
        },
    };
}

/**
 * Runs one OpenCode turn process and returns the answer text. Owns the stream,
 * timeout, abort, output ceiling, tool-call budget and identical-step guard;
 * desk and phone only supply the permission env, cwd and message caps.
 *
 * @param {{
 *   spawnImpl: Function,
 *   command: string,
 *   args: string[],
 *   cwd: string,
 *   env: Record<string, string | undefined>,
 *   timeoutMs?: number,
 *   maxToolCalls?: number,
 *   maxIdenticalSteps?: number,
 *   summariseCommand?: (command: string) => string,
 *   isPassiveTool?: (tool: string) => boolean,
 *   codePrefix: string,
 *   maxAnswerChars?: number,
 *   signal?: AbortSignal | null,
 *   onDelta?: ((text: string) => void) | null,
 *   onActivity?: (() => void) | null,
 *   onStep?: ((step: { kind: string, summary: string }) => void) | null,
 * }} input
 * @returns {Promise<string>}
 */
export function runOpenCodeTurnProcess({
    spawnImpl,
    command,
    args,
    cwd,
    env,
    timeoutMs = 10 * 60 * 1000,
    maxToolCalls = Infinity,
    maxIdenticalSteps = 4,
    summariseCommand,
    isPassiveTool,
    codePrefix,
    maxAnswerChars = 1200,
    signal = null,
    onDelta = null,
    onActivity = null,
    onStep = null,
} = {}) {
    if (typeof spawnImpl !== "function") throw new Error("spawnImpl is required");
    if (typeof codePrefix !== "string" || codePrefix.length === 0) {
        throw new Error("codePrefix is required");
    }
    const limitMs = Number.isFinite(timeoutMs) && timeoutMs > 0
        ? timeoutMs
        : 10 * 60 * 1000;
    const limitCalls = Number.isInteger(maxToolCalls) && maxToolCalls > 0
        ? maxToolCalls
        : Infinity;
    const limitAnswer = Number.isInteger(maxAnswerChars) && maxAnswerChars > 0
        ? maxAnswerChars
        : 1200;
    const code = (suffix) => `${codePrefix}_${suffix}`;

    return new Promise((resolve, reject) => {
        let settled = false;
        let stdoutBytes = 0;
        let pendingLine = "";
        let timer = null;

        const parser = createOpenCodeTurnParser({
            maxToolCalls: limitCalls,
            maxIdenticalSteps,
            summariseCommand,
            isPassiveTool,
        });

        const child = spawnImpl(command, args, {
            cwd,
            env,
            // Never a shell: the argv array is the whole command.
            shell: false,
            windowsHide: true,
            stdio: ["ignore", "pipe", "pipe"],
        });

        const cleanup = () => {
            if (timer) {
                clearTimeout(timer);
                timer = null;
            }
            if (signal) signal.removeEventListener?.("abort", onAbort);
            try {
                child.stdout?.removeAllListeners?.();
                child.stderr?.removeAllListeners?.();
            } catch {
                // A fake or already-closed child has nothing to detach.
            }
        };

        const finish = (fn, value) => {
            if (settled) return;
            settled = true;
            cleanup();
            fn(value);
        };

        const fail = (message, errorCode) => {
            const error = new Error(message);
            error.code = errorCode;
            finish(reject, error);
        };

        const emitActivity = () => {
            if (settled || typeof onActivity !== "function") return;
            try {
                onActivity();
            } catch {
                // A broken activity collector never fails the turn.
            }
        };

        function onAbort() {
            try {
                child.kill?.("SIGTERM");
            } catch {
                // The child may already be gone.
            }
            fail("Pedido cancelado.", code("ABORTED"));
        }

        if (signal) signal.addEventListener?.("abort", onAbort);

        timer = setTimeout(() => {
            try {
                child.kill?.("SIGTERM");
            } catch {
                // Already gone.
            }
            fail("El agente no terminó a tiempo.", code("TIMEOUT"));
        }, limitMs);

        const handleLine = (line) => {
            if (settled) return;
            let event;
            try {
                event = parser.pushLine(line);
            } catch {
                return;
            }
            if (!event) return;
            if (typeof event.text === "string") {
                if (typeof onDelta === "function") {
                    try {
                        onDelta(event.text);
                    } catch {
                        // A broken delta collector never fails the turn.
                    }
                }
                return;
            }
            if (event.budgetExceeded) {
                try {
                    child.kill?.("SIGTERM");
                } catch {
                    // Already gone.
                }
                fail(
                    `El agente superó el límite de ${limitCalls} pasos.`,
                    code("STEP_BUDGET"),
                );
                return;
            }
            if (event.stuckLoop) {
                try {
                    child.kill?.("SIGTERM");
                } catch {
                    // Already gone.
                }
                fail(
                    "El agente quedó repitiendo el mismo paso sin avanzar.",
                    code("STUCK_LOOP"),
                );
                return;
            }
            if (event.step && typeof onStep === "function") {
                try {
                    onStep(event.step);
                } catch {
                    // A broken step collector never fails the turn.
                }
            }
        };

        child.stdout?.setEncoding?.("utf8");
        child.stdout?.on("data", (chunk) => {
            if (settled) return;
            emitActivity();
            const piece = String(chunk);
            stdoutBytes += Buffer.byteLength(piece);
            if (stdoutBytes > OPENCODE_MAX_OUTPUT_BYTES) {
                try {
                    child.kill?.("SIGTERM");
                } catch {
                    // Already gone.
                }
                fail("El agente devolvió demasiada información.", code("OUTPUT"));
                return;
            }
            pendingLine += piece;
            let index;
            while (!settled && (index = pendingLine.indexOf("\n")) >= 0) {
                handleLine(pendingLine.slice(0, index));
                pendingLine = pendingLine.slice(index + 1);
            }
        });

        // Stderr is drained but never read: it can contain file or terminal
        // text. Any byte still proves the child is alive.
        child.stderr?.setEncoding?.("utf8");
        child.stderr?.on("data", () => {
            if (settled) return;
            emitActivity();
        });

        child.on?.("error", (err) => {
            fail(
                err && err.code === "ENOENT"
                    ? "El agente no está instalado."
                    : "No se pudo iniciar el agente.",
                code("SPAWN"),
            );
        });

        child.on?.("close", (exitCode) => {
            if (settled) return;
            if (pendingLine.trim().length > 0) handleLine(pendingLine);
            if (exitCode !== 0) {
                fail("El agente terminó con un error.", code("EXIT"));
                return;
            }
            const answer = parser.answer().slice(0, limitAnswer);
            if (answer.length === 0) {
                fail("El agente no devolvió una respuesta.", code("EMPTY"));
                return;
            }
            finish(resolve, answer);
        });
    });
}
