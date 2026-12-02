package com.idupi.app.data.phone.voice

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import androidx.core.content.ContextCompat
import com.idupi.app.data.car.CarConnectionMonitor
import com.idupi.app.data.car.IdupiCarMediaService
import com.idupi.app.data.phone.bubble.AssistDictationHost
import com.idupi.app.data.phone.bubble.AssistEntryActivity
import com.idupi.app.data.phone.bubble.MicPermission

/**
 * System-bound session factory for IDUPI's [IdupiVoiceInteractionService].
 *
 * Runs in the main app process (protected by `android.permission.BIND_VOICE_INTERACTION`)
 * so [IdupiVoiceInteractionSession] can dispatch straight to [IdupiCarMediaService]
 * while driving or to [AssistDictationHost] on the phone with zero IPC lag.
 */
class IdupiVoiceInteractionSessionService : VoiceInteractionSessionService() {

    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        IdupiVoiceInteractionSession(this)
}

internal class IdupiVoiceInteractionSession(
    private val serviceContext: Context,
) : VoiceInteractionSession(serviceContext) {

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val keyguard = serviceContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val locked = keyguard?.isKeyguardLocked == true
        val inCar = CarConnectionMonitor.isCarConnected.value
        val hasMic = MicPermission.isGranted(serviceContext)
        val bubbleReady = AssistDictationHost.isAttached()

        val route = VoiceInteractionRoutePolicy.decide(
            isCarConnected = inCar,
            isKeyguardLocked = locked,
            isBubbleAttached = bubbleReady,
            hasMicrophonePermission = hasMic,
        )
        Log.i(TAG, "onShow route=$route inCar=$inCar locked=$locked bubble=$bubbleReady mic=$hasMic")

        when (route) {
            VoiceInteractionRoute.CAR_HANDS_FREE_LISTEN -> {
                val started = launchCarHandsFreeListening()
                if (!started) launchAssistFallback()
            }
            VoiceInteractionRoute.BUBBLE_DICTATION -> {
                if (!AssistDictationHost.requestDictation()) {
                    launchAssistFallback()
                }
            }
            VoiceInteractionRoute.ASSIST_ENTRY_FALLBACK -> {
                launchAssistFallback()
            }
        }
        // Never leave an empty system voice-plate window intercepting touches.
        hide()
    }

    private fun launchCarHandsFreeListening(): Boolean = runCatching {
        val intent = Intent(serviceContext, IdupiCarMediaService::class.java).apply {
            action = IdupiCarMediaService.ACTION_START_VOICE_LISTEN
        }
        ContextCompat.startForegroundService(serviceContext, intent)
        true
    }.onFailure { error ->
        Log.w(TAG, "car hands-free launch failed: ${error.javaClass.simpleName}")
    }.getOrDefault(false)

    private fun launchAssistFallback() {
        runCatching {
            val intent = Intent(serviceContext, AssistEntryActivity::class.java).apply {
                action = Intent.ACTION_ASSIST
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            serviceContext.startActivity(intent)
        }.onFailure { error ->
            Log.w(TAG, "assist entry fallback failed: ${error.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "IdupiVoiceSession"
    }
}
