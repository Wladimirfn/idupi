package com.idupi.app.ui.iducar.model

import com.idupi.app.ui.iducar.model.IduCarDriveScene.Mode

/**
 * R8 frame pacing for the cockpit 3D surface.
 *
 * The Choreographer callback stays registered because it is the cheapest way to
 * notice the next vsync, but most vsyncs are skipped: parked and idle the scene
 * only gets a 1 fps safety heartbeat, and both parked interaction and driving
 * are capped at 30 fps. Skipping is what saves the Filament render and, in
 * projection, the TextureView composite that every rendered frame forces.
 *
 * Pure Kotlin on purpose: every rule is covered by JVM tests.
 */
internal object IduCarFramePacer {

    /** 30 fps: at most one rendered frame every 33 ms while something moves. */
    const val ACTIVE_INTERVAL_NANOS = 33_333_333L

    /**
     * 1 fps safety heartbeat while parked and idle. It catches a state change
     * the dirty flag missed (for example an external surface event) without
     * paying for a render on every vsync.
     */
    const val IDLE_HEARTBEAT_NANOS = 1_000_000_000L

    /** Everything the pacer needs to decide one vsync. */
    data class Input(
        val mode: Mode,
        val dragging: Boolean,
        val blending: Boolean,
        val loading: Boolean,
        val dirty: Boolean,
        val sinceLastFrameNanos: Long,
    )

    /** Shortest interval allowed between two rendered frames for [input]. */
    fun intervalNanos(input: Input): Long = when {
        input.mode == Mode.MOVING ||
            input.dragging ||
            input.blending ||
            input.loading -> ACTIVE_INTERVAL_NANOS
        else -> IDLE_HEARTBEAT_NANOS
    }

    /**
     * True when this vsync must render. A dirty flag always wins: a state
     * change has to show up on the next vsync, not after the heartbeat. The
     * caller clears the flag once it has rendered.
     */
    fun shouldRender(input: Input): Boolean {
        if (input.dirty) return true
        return input.sinceLastFrameNanos >= intervalNanos(input)
    }
}
