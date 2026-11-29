// Windows-safe rename for the atomic temp-file writes used by every JSON store.
//
// On Windows a rename onto a file that another process holds open for a
// moment (antivirus scan, the search indexer, a backup tool, an editor)
// fails with EPERM/EBUSY/EACCES even though it would succeed a few
// milliseconds later. A phone turn failed live that way on 2026-11-28
// ("EPERM: operation not permitted, rename ...phone-agent-turns.json.tmp"),
// so the stores retry a few times with a short synchronous back-off before
// giving up. Other errors are thrown at once.

import { renameSync } from "node:fs";

const TRANSIENT_CODES = new Set(["EPERM", "EBUSY", "EACCES"]);
const DELAYS_MS = [15, 30, 60, 120, 240];
const sleeper = new Int32Array(new SharedArrayBuffer(4));

function sleepSync(ms) {
    Atomics.wait(sleeper, 0, 0, ms);
}

/**
 * `renameSync` that retries transient Windows sharing violations.
 * @param {string} from
 * @param {string} to
 * @param {{ rename?: (from: string, to: string) => void, sleep?: (ms: number) => void }} [deps]
 */
export function renameWithRetry(from, to, deps = {}) {
    const rename = deps.rename ?? renameSync;
    const sleep = deps.sleep ?? sleepSync;
    for (let attempt = 0; ; attempt += 1) {
        try {
            rename(from, to);
            return;
        } catch (err) {
            if (!TRANSIENT_CODES.has(err?.code) || attempt >= DELAYS_MS.length) throw err;
            sleep(DELAYS_MS[attempt]);
        }
    }
}
