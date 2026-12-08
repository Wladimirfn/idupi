// Shared, lazily-started idupi-screen helper for desk computer use (G5a).
//
// The remote-screen routes own their own helper instances with their own
// cadence; computer use needs one long-lived instance with a longer request
// timeout (a PNG screenshot is not a video frame) and must rebuild the binary
// when its Go sources changed. Both ride the same `ensureHelperBuilt` so they
// never ship a stale helper.

import { ScreenHelper, ensureHelperBuilt } from "./screen-helper.mjs";

let helper = null;

/** Returns the process (spawning it on first use); call after ensureReady. */
export function getDeskComputerHelper() {
    if (!helper) {
        helper = new ScreenHelper({ requestTimeoutMs: 20_000 });
    }
    return helper;
}

/** Builds/refreshes the Go helper and returns the live instance. */
export async function ensureDeskComputerReady() {
    await ensureHelperBuilt();
    return getDeskComputerHelper();
}
