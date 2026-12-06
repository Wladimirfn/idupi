// UI-shaped view of a live PTY (round 2): the fields the phone/desk lists need
// on top of the manager's raw entry.
//
//   state          working | idle | finished | crashed
//   lastActivityAt ISO time of the last output byte, or null
//   title          project name when the context found one, else the shell
//
// Everything here is pure plus one optional async context lookup, so the
// terminal list and the desk stream decorate entries the SAME way and can be
// tested without a PTY.

/** An alive terminal that produced output within this window is "working". */
export const WORKING_WINDOW_MS = 8_000;

/**
 * Contract state of one terminal entry.
 *
 *   crashed  = !alive && (error || exitCode !== 0)
 *   finished = !alive && no error and exitCode is 0 or null (clean shutdown)
 *   working  = alive && last output < 8 s ago (or no output yet)
 *   idle     = alive && quiet >= 8 s
 */
export function terminalState(item, now = Date.now()) {
    if (!item || item.alive !== true) {
        if (item && (item.error || (item.exitCode !== null && item.exitCode !== 0))) {
            return "crashed";
        }
        return "finished";
    }
    if (!item.lastActivityAt) return "working";
    const last = Date.parse(item.lastActivityAt);
    if (!Number.isFinite(last)) return "working";
    return now - last < WORKING_WINDOW_MS ? "working" : "idle";
}

/** "powershell.exe -NoLogo" / "C:\\x\\cmd.exe /k claude" -> "powershell.exe". */
export function shellBasename(shell) {
    let text = String(shell ?? "").trim();
    if (!text) return null;

    // Quoted executable: "C:\\Program Files\\...\\pwsh.exe" -NoLogo.
    const quoted = text.match(/^["']([^"']+)["']/);
    let executable;
    if (quoted) {
        executable = quoted[1];
    } else {
        const tokens = text.split(/\s+/);
        executable = tokens[0];
        // The manager labels an argv array with plain spaces, so an unquoted
        // path with spaces splits into several tokens: rejoin up to the first
        // token that ends in a Windows executable extension.
        if (
            (executable.includes("\\") || executable.includes("/")) &&
            !/\.(exe|cmd|bat|com)$/i.test(executable)
        ) {
            for (let index = 1; index < tokens.length; index += 1) {
                if (/\.(exe|cmd|bat|com)$/i.test(tokens[index])) {
                    executable = tokens.slice(0, index + 1).join(" ");
                    break;
                }
            }
        }
    }
    executable = executable.replace(/^["']+|["']+$/g, "");
    const name = executable.split(/[\\/]/).pop();
    return name || null;
}

/** Project name from the live context, else the shell's executable name. */
export function terminalTitle(item, context) {
    const project = context && typeof context.project === "string"
        ? context.project.trim()
        : "";
    if (project) return project;
    return shellBasename(item?.shell) ?? "shell";
}

/**
 * Adds `context`, `state` and `title` to every terminal item. `context` is the
 * optional pty-context provider: a failed sample never fails the list, it only
 * leaves a terminal with its existing/null context.
 *
 * @param {Array<object>} items manager list items (mutated and returned)
 * @param {{ get?: (terminals: Array<object>) => Promise<Map<string, object>> } | null} context
 * @param {number} now
 */
export async function decorateTerminals(items, context = null, now = Date.now()) {
    const list = Array.isArray(items) ? items : [];
    let contexts = null;
    if (context && typeof context.get === "function") {
        try {
            contexts = await context.get(list);
        } catch {
            contexts = null;
        }
    }
    for (const item of list) {
        const value = contexts && typeof contexts.get === "function"
            ? contexts.get(item.id)
            : null;
        item.context = value ?? item.context ?? null;
        item.state = terminalState(item, now);
        item.title = terminalTitle(item, item.context);
    }
    return list;
}
