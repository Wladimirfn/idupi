// ============================================================================
// idupi-server/scripts/smoke/opencode-chat-turn.mjs
//
// One real OpenCode chat turn through the production phone runner.
//
// It runs with the installed `opencode` CLI in a throwaway temp directory. It
// does NOT touch the running IDUPI server or port 8788, and it never starts
// the server.
//
// Usage (from the repo root):
//   node idupi-server/scripts/smoke/opencode-chat-turn.mjs
//
// Prints only PASS/FAIL and the duration. The prompt and the model answer are
// never printed: this is a transport check, not a transcript.
// ============================================================================

import { createPhoneAgentRunner } from "../../lib/phone-agent.mjs";
import { resolveOpenCodeExePath } from "../../lib/sessions.mjs";

// The cheap active binding on the owner's own provider. The variant list comes
// from the catalog (reasoning_options[type=effort]) for this model.
const PROVIDER = "opencode-go";
const MODEL = "opencode-go/deepseek-v4.1-flash";
const EFFORTS = ["low", "high", "max"];
const EFFORT = "high";

async function main() {
    const started = Date.now();
    let passed = false;
    try {
        const runner = createPhoneAgentRunner({
            resolveCommand: () => ({ command: resolveOpenCodeExePath(), prefixArgs: [] }),
        });
        const answer = await runner.runPhoneTurn(
            { agent: "opencode", provider: PROVIDER, model: MODEL, effort: EFFORT, efforts: EFFORTS },
            { text: "responde solo OK" },
        );
        // The transport check is "the turn produced an answer"; a chatty model
        // is allowed to say more than the two letters it was asked for.
        passed = answer.trim().length > 0;
    } catch {
        passed = false;
    }
    const duration = Date.now() - started;
    console.log(`${passed ? "PASS" : "FAIL"} ${duration} ms`);
    process.exitCode = passed ? 0 : 1;
}

main();
