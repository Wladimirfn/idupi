package com.idupi.app.ui.iducar

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.idupi.app.R

/**
 * R10d: plays the water-drop chime once before IDUCar speaks an alert.
 *
 * The sound uses the navigation-guidance usage so the car mixer treats it like
 * a spoken alert, and it never plays while the owner switch is off
 * ([com.idupi.app.data.vehicle.IduCarConfig.waterDropSoundEnabled]).
 */
internal class IduCarAlertChime(
    context: Context,
    private val isEnabled: () -> Boolean,
) {
    private val soundPool: SoundPool? = runCatching {
        SoundPool.Builder()
            .setMaxStreams(1)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
    }.getOrNull()

    private var sampleId = 0
    private var loaded = false
    private var pendingPlay = false

    @Volatile
    private var released = false

    init {
        val pool = soundPool
        if (pool != null) {
            pool.setOnLoadCompleteListener { _, sample, status ->
                if (released) return@setOnLoadCompleteListener
                loaded = status == 0
                if (loaded) {
                    sampleId = sample
                    if (pendingPlay) {
                        pendingPlay = false
                        playNow()
                    }
                }
            }
            sampleId = pool.load(context.applicationContext, R.raw.idupi_water_drop, 1)
        }
    }

    fun play() {
        if (released || !isEnabled()) return
        if (!loaded) {
            pendingPlay = true
            return
        }
        playNow()
    }

    fun release() {
        released = true
        pendingPlay = false
        runCatching { soundPool?.release() }
    }

    private fun playNow() {
        val pool = soundPool ?: return
        if (sampleId == 0) return
        runCatching { pool.play(sampleId, 1f, 1f, 1, 0, 1f) }
    }
}
