package com.idupi.app.data.phone.voice

import android.service.voice.VoiceInteractionService
import android.util.Log

/**
 * Native Android [VoiceInteractionService] for IDUPI.
 *
 * Registering this service (alongside [IdupiVoiceInteractionSessionService] and
 * `res/xml/idupi_voice_interaction_service.xml`) populates Android's
 * `voice_interaction_service` secure setting when the owner picks IDUPI under
 * "Aplicación de asistente digital". On Samsung One UI 7–9 (`long_press_ai_agent_app`),
 * this stops the physical Side Button from falling back to Gemini when the
 * `voice_interaction_service` slot is empty.
 */
class IdupiVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        Log.i(TAG, "IDUPI VoiceInteractionService ready")
    }

    override fun onShutdown() {
        Log.i(TAG, "IDUPI VoiceInteractionService shutdown")
        super.onShutdown()
    }

    companion object {
        private const val TAG = "IdupiVoiceService"
    }
}
