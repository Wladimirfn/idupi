// Shared limits for the agent catalog CLI probes.
//
// Probes run in the background behind stale-while-revalidate, so a slow CLI
// only delays the refresh; it never blocks a request. Right after a PC boot
// `opencode auth list` took ~12 s and `opencode models` ~6 s, which a 4-5 s
// limit turned into a failure loop that kept OpenCode on "loading".

/** Upper bound for one catalog probe (auth, models or help). */
export const PROBE_TIMEOUT_MS = 30_000;
