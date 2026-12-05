// Project doors, part 2 (G5e): pure helpers behind the handoff route.
//
// The route never puts owner text on a command line. What it does put there is
// a FIXED Spanish prompt that only references the handoff file path, so the
// path itself must pass `isSafeHandoffPath()` before anything is spawned.
// Everything here is deterministic and unit-tested without I/O.

export const MAX_REQUEST_CHARS = 4000;
export const MAX_CONVERSATION_ITEMS = 10;
export const MAX_CONVERSATION_TEXT_CHARS = 500;
export const MAX_START_WITH_CHARS = 200;
export const MAX_HANDOFF_FILE_CHARS = 64 * 1024;

/**
 * Characters a handoff path may contain. The path is quotable inside the
 * fixed prompt and never re-parsed as anything but a file name, so this is
 * the strict whitelist the task asks for: letters, digits, space, `_ - . :`
 * and the two separators. No quotes, no `%`, no `&`, no CR/LF.
 */
const SAFE_HANDOFF_PATH = /^[A-Za-z0-9 _.:\\/-]+$/;

export function isSafeHandoffPath(filePath) {
    if (typeof filePath !== "string" || filePath.length === 0) return false;
    if (filePath.length > 512) return false;
    if (filePath.includes("..")) return false;
    if (!SAFE_HANDOFF_PATH.test(filePath)) return false;
    return filePath.toLowerCase().endsWith(".md");
}

/**
 * `<id>.md` inside the server data dir, with the id reduced to a safe name.
 * The caller still validates the resulting absolute path.
 */
export function handoffFileName(projectId) {
    const safe = String(projectId ?? "")
        .replace(/[^A-Za-z0-9_-]+/g, "_")
        .replace(/^_+|_+$/g, "")
        .slice(0, 64);
    return `${safe || "project"}.md`;
}

/** Removes ANSI CSI/OSC sequences and other control characters. */
export function stripAnsi(text) {
    return String(text ?? "")
        .replace(/\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)/g, "")
        .replace(/\x1b\[[0-9;?]*[ -/]*[@-~]/g, "")
        .replace(/\x1b[@-_]/g, "")
        // eslint-disable-next-line no-control-regex
        .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, "");
}

/**
 * The first meaningful line an agent prints after the handoff: ANSI stripped,
 * trimmed, clipped to 200 chars. Lines carrying the handoff path are the PTY
 * echoing a typed prompt, not the agent, so they are skipped.
 */
export function sanitizeStartWith(text, { handoffPath = null } = {}) {
    const cleaned = stripAnsi(text);
    for (const raw of cleaned.split(/\r?\n/)) {
        const line = raw.replace(/\s+/g, " ").trim();
        if (!line) continue;
        if (handoffPath && line.includes(handoffPath)) continue;
        if (line.includes("Lee ") && line.includes(" y continúa")) continue;
        return line.length > MAX_START_WITH_CHARS
            ? line.slice(0, MAX_START_WITH_CHARS - 1).trimEnd() + "…"
            : line;
    }
    return null;
}

/** Bounded { role, text } list from untrusted request input (newest 10). */
export function sanitizeConversation(value) {
    if (!Array.isArray(value)) return [];
    const items = [];
    for (const entry of value) {
        if (!entry || typeof entry !== "object" || Array.isArray(entry)) continue;
        const text = String(entry.text ?? "").trim();
        if (!text) continue;
        const role = entry.role === "agent" || entry.role === "assistant"
            ? "agent"
            : entry.role === "system" ? "system" : "user";
        items.push({
            role,
            text: text.length > MAX_CONVERSATION_TEXT_CHARS
                ? text.slice(0, MAX_CONVERSATION_TEXT_CHARS - 1) + "…"
                : text,
        });
    }
    return items.slice(-MAX_CONVERSATION_ITEMS);
}

const ROLE_LABEL = { user: "Tú", agent: "Agente", system: "Sistema" };

/**
 * The handoff document. Plain text only (no HTML), written under the server
 * data dir — never inside the project repository.
 *
 * @param {{
 *   project: { id?: string, name?: string, path?: string },
 *   brief?: { available?: boolean, summary?: string, engramProject?: string|null } | null,
 *   request?: string,
 *   conversation?: Array<{ role: string, text: string }>,
 *   now?: () => Date,
 * }} input
 */
export function buildHandoffMarkdown({
    project,
    brief = null,
    request = "",
    conversation = [],
    now = () => new Date(),
} = {}) {
    const name = String(project?.name ?? project?.id ?? "proyecto");
    const path = String(project?.path ?? "");
    const requestText = String(request ?? "").trim().slice(0, MAX_REQUEST_CHARS);
    const lines = [];

    lines.push(`# Continuación en «${name}»`, "");
    lines.push(`- Proyecto: ${name}`);
    if (path) lines.push(`- Ruta: ${path}`);
    lines.push(`- Fecha: ${now().toISOString()}`, "");

    lines.push("## Dónde lo dejaste", "");
    const summary = brief && typeof brief.summary === "string" ? brief.summary.trim() : "";
    lines.push(summary || "Sin memoria previa registrada.", "");
    if (brief && brief.engramProject) {
        lines.push(`Memoria de Engram: ${brief.engramProject}`, "");
    }

    lines.push("## Lo que pide el dueño", "");
    lines.push(requestText || "(sin pedido adicional)", "");

    const items = sanitizeConversation(conversation);
    if (items.length > 0) {
        lines.push("## Conversación reciente", "");
        for (const item of items) {
            lines.push(`- ${ROLE_LABEL[item.role] ?? "Sistema"}: ${item.text}`);
        }
        lines.push("");
    }

    lines.push("## Instrucción", "");
    lines.push("Continúa este trabajo; di primero en una línea con qué vas a empezar.", "");

    return lines.join("\n");
}

/**
 * Prompt plan per agent id.
 *
 * Verified against each installed CLI's own `--help`:
 *   claude    positional prompt, interactive by default
 *   opencode  `--prompt <text>` (interactive TUI)
 *   codex     positional `[PROMPT]`
 *   gemini    positional query, interactive by default
 *   qwen      `-i/--prompt-interactive` (its positional prompt is one-shot)
 *   pi        positional initial prompt, interactive mode
 *   cmdc      positional `[prompt]`
 *
 * Any other agent id has no verified prompt argument, so `buildHandoffLaunch`
 * types the fixed prompt into the PTY once the CLI is ready instead.
 */
const PROMPT_PLAN = Object.freeze({
    claude: { mode: "argv", args: (prompt) => [prompt] },
    opencode: { mode: "argv", args: (prompt) => ["--prompt", prompt] },
    codex: { mode: "argv", args: (prompt) => [prompt] },
    gemini: { mode: "argv", args: (prompt) => [prompt] },
    qwen: { mode: "argv", args: (prompt) => ["-i", prompt] },
    pi: { mode: "argv", args: (prompt) => [prompt] },
    cmdc: { mode: "argv", args: (prompt) => [prompt] },
});

export const TYPED_PROMPT_AGENTS = Object.freeze([]);

/** Agent ids that receive the prompt on the command line, for the docs. */
export function promptAgentsByFlag() {
    return Object.keys(PROMPT_PLAN);
}

/** Plan for one agent id (argv or typed). */
export function promptPlanFor(agentId) {
    return PROMPT_PLAN[String(agentId ?? "")] ?? { mode: "typed", args: null };
}

/** The fixed prompt: references the handoff path and nothing owner-typed. */
export function handoffPrompt(filePath) {
    return `Lee ${filePath} y continúa`;
}

/**
 * Quotes one shell token for a `cmd.exe /k` or `bash -lc` command line. Only
 * the fixed prompt reaches here with spaces; anything carrying a quote is
 * refused (it cannot come from the whitelisted path anyway).
 */
function quoteToken(token) {
    const text = String(token);
    if (text.includes('"') || text.includes("\r") || text.includes("\n")) {
        const err = new Error("unsafe token");
        err.code = "UNSAFE_PROMPT";
        throw err;
    }
    if (/^[A-Za-z0-9_./:\\-]+$/.test(text)) return text;
    return `"${text}"`;
}

/**
 * Builds the PTY launch argv for a handoff. In `argv` mode the fixed prompt
 * rides as one quoted token; in `typed` mode the caller writes `typedPrompt`
 * into the PTY once the CLI is ready.
 *
 * @param {{ agentId: string, command: string, handoffPath: string, platform?: string }} input
 * @returns {{ mode: "argv"|"typed", shellArgv: string[], typedPrompt: string|null, prompt: string }}
 */
export function buildHandoffLaunch({
    agentId,
    command,
    handoffPath,
    platform = process.platform,
}) {
    if (!isSafeHandoffPath(handoffPath)) {
        const err = new Error("unsafe handoff path");
        err.code = "UNSAFE_PATH";
        throw err;
    }
    const prompt = handoffPrompt(handoffPath);
    const plan = promptPlanFor(agentId);
    const isWin = platform === "win32";

    if (plan.mode === "argv") {
        const commandLine = [command, ...plan.args(prompt)].map(quoteToken).join(" ");
        return {
            mode: "argv",
            shellArgv: isWin ? ["cmd.exe", "/k", commandLine] : ["bash", "-lc", commandLine],
            typedPrompt: null,
            prompt,
        };
    }

    return {
        mode: "typed",
        shellArgv: isWin ? ["cmd.exe", "/k", String(command)] : ["bash", "-lc", String(command)],
        typedPrompt: prompt,
        prompt,
    };
}
