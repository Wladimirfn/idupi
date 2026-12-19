// The Auto quality ladder (brief §4.4), as a PURE module: presets, the
// good/congested threshold, and the step controller. No sockets, no timers --
// the stream plugs telemetry in and follows the decisions out.

export const QUALITY_LADDER = [
    { name: "baja", scale: 0.4, jpegQuality: 40, maxFps: 10 },
    { name: "media", scale: 0.7, jpegQuality: 55, maxFps: 15 },
    { name: "alta", scale: 1.0, jpegQuality: 75, maxFps: 24 },
    // Owner target: 30fps sustained on a good link. Same viewport as alta --
    // the extra headroom goes to frame RATE, not to more pixels.
    { name: "ultra", scale: 1.0, jpegQuality: 80, maxFps: 30 },
];

/** Auto starts at ALTA: the helper and the link get to prove they cannot keep
 *  up (two congested frames step down), instead of starting at 15fps and
 *  needing eight good frames before ever reaching a smooth rate. */
export const DEFAULT_START_INDEX = 2;

export function createLadderController({ startIndex = DEFAULT_START_INDEX } = {}) {
    let index = Math.min(Math.max(startIndex, 0), QUALITY_LADDER.length - 1);
    let goodStreak = 0;
    let badStreak = 0;

    return {
        /** Render time over which a frame counts as congested. */
        BAD_RENDER_MS: 200,

        /**
         * How old an ack may be (frame sent -> ack received: network round trip
         * plus the phone's render) before the link counts as congested. The
         * stream retires unacked frames at 1s, so this must sit below that.
         */
        BAD_ACK_MS: 800,

        /** Consecutive good frames required before trusting the link again. */
        GOOD_FRAMES_TO_STEP_UP: 8,

        /** Consecutive congested frames required before stepping down. */
        BAD_FRAMES_TO_STEP_DOWN: 2,

        preset() {
            return QUALITY_LADDER[index];
        },

        /**
         * Feeds one ack's telemetry and returns { direction }:
         * "down" after BAD_FRAMES_TO_STEP_DOWN consecutive congested frames
         * (one jitter spike on cellular must not tank the session), "up"
         * only after GOOD_FRAMES_TO_STEP_UP consecutive good ones, else "stay".
         */
        observe({ renderMs, ackMs }) {
            const bad =
                (typeof renderMs === "number" && renderMs > this.BAD_RENDER_MS) ||
                (typeof ackMs === "number" && ackMs > this.BAD_ACK_MS);
            if (bad) {
                goodStreak = 0;
                badStreak += 1;
                if (badStreak < this.BAD_FRAMES_TO_STEP_DOWN) {
                    return { direction: "stay", to: this.preset().name };
                }
                badStreak = 0;
                if (index > 0) {
                    index -= 1;
                    return { direction: "down", to: this.preset().name };
                }
                return { direction: "stay", to: this.preset().name };
            }
            badStreak = 0;
            goodStreak += 1;
            if (
                goodStreak >= this.GOOD_FRAMES_TO_STEP_UP &&
                index < QUALITY_LADDER.length - 1
            ) {
                index += 1;
                goodStreak = 0;
                return { direction: "up", to: this.preset().name };
            }
            return { direction: "stay", to: this.preset().name };
        },
    };
}
