package com.idupi.app.data.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.RemoteInput
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handles Android Auto voice replies ([CarMessagingBridge.ACTION_CAR_REPLY])
 * and mark-as-read actions ([CarMessagingBridge.ACTION_CAR_MARK_READ]) coming
 * from IDUPI's car [androidx.core.app.NotificationCompat.MessagingStyle] cards.
 *
 * Unexported in the manifest: only IDUPI's explicit PendingIntents can trigger it.
 * Never holds [goAsync] past the broadcast ANR window: slow PC/LLM turns finish
 * asynchronously on the process scope after immediately clearing the RemoteInput spinner.
 */
class CarMessagingReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appContext = context.applicationContext
        val targetKind = intent.getStringExtra(CarMessagingBridge.EXTRA_TARGET_KIND).orEmpty()
        val conversationKey = intent.getStringExtra(CarMessagingBridge.EXTRA_CONVERSATION_KEY).orEmpty()
        val notificationId = intent.getIntExtra(
            CarMessagingBridge.EXTRA_NOTIFICATION_ID,
            CarMessagingBridge.ASSISTANT_NOTIFICATION_ID,
        )

        when (action) {
            CarMessagingBridge.ACTION_CAR_MARK_READ -> {
                CarMessagingBridge.cancelNotification(appContext, notificationId)
                if (targetKind == CarMessagingBridge.KIND_ALERT && conversationKey.isNotBlank()) {
                    val pending = goAsync()
                    scope.launch {
                        try {
                            withTimeoutOrNull(FAST_BROADCAST_BUDGET_MS) {
                                val notices = InboxLocalNoticesProvider.getOrNull()
                                val items = notices?.conversationItems(conversationKey).orEmpty()
                                if (items.isNotEmpty()) notices?.dismiss(items)
                            }
                        } catch (error: Throwable) {
                            Log.w(TAG, "car mark-read dismiss failed: ${error.javaClass.simpleName}")
                        } finally {
                            pending.finish()
                        }
                    }
                }
            }

            CarMessagingBridge.ACTION_CAR_REPLY -> {
                val spokenText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(CarMessagingBridge.EXTRA_VOICE_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (spokenText.isEmpty()) {
                    // Always clear Android Auto's RemoteInput spinner on empty voice input.
                    if (targetKind == CarMessagingBridge.KIND_ASSISTANT) {
                        CarMessagingBridge.postAssistantCard(
                            context = appContext,
                            messageText = CarMessagingBridge.DEFAULT_ASSISTANT_PROMPT,
                            alertUser = false,
                        )
                    } else {
                        CarMessagingBridge.cancelNotification(appContext, notificationId)
                    }
                    return
                }

                val pending = goAsync()
                when (targetKind) {
                    CarMessagingBridge.KIND_ALERT -> {
                        scope.launch {
                            try {
                                withTimeoutOrNull(FAST_BROADCAST_BUDGET_MS) {
                                    val outcome = CarAssistantCoordinator.replyToAlert(
                                        context = appContext,
                                        conversationKey = conversationKey,
                                        replyText = spokenText,
                                    )
                                    Log.i(TAG, "car alert reply processed (sent=${outcome.sent})")
                                    if (outcome.sent) {
                                        CarMessagingBridge.cancelNotification(appContext, notificationId)
                                        val notices = InboxLocalNoticesProvider.getOrNull()
                                        val items = notices?.conversationItems(conversationKey).orEmpty()
                                        if (items.isNotEmpty()) notices?.dismiss(items)
                                    } else {
                                        // Never discard an unanswered alert; clear spinner and report failure.
                                        CarMessagingBridge.cancelNotification(appContext, notificationId)
                                        CarMessagingBridge.postAssistantCard(
                                            context = appContext,
                                            messageText = outcome.message,
                                            alertUser = true,
                                        )
                                    }
                                }
                            } catch (error: Throwable) {
                                Log.w(TAG, "car alert reply failed: ${error.javaClass.simpleName}")
                                CarMessagingBridge.cancelNotification(appContext, notificationId)
                            } finally {
                                pending.finish()
                            }
                        }
                    }

                    CarMessagingBridge.KIND_ASSISTANT -> {
                        // Immediately replace the RemoteInput spinner while computing the answer.
                        CarMessagingBridge.postAssistantCard(
                            context = appContext,
                            messageText = "Procesando consulta…",
                            alertUser = false,
                        )
                        val workJob = scope.launch {
                            try {
                                Log.i(TAG, "car assistant voice turn started (chars=${spokenText.length})")
                                val answer = CarAssistantCoordinator.handlePrompt(appContext, spokenText)
                                CarMessagingBridge.postAssistantCard(
                                    context = appContext,
                                    messageText = answer,
                                    alertUser = true,
                                )
                                Log.i(TAG, "car assistant voice turn answered (chars=${answer.length})")
                            } catch (error: Throwable) {
                                Log.w(TAG, "car assistant reply failed: ${error.javaClass.simpleName}")
                                CarMessagingBridge.postAssistantCard(
                                    context = appContext,
                                    messageText = "No se pudo procesar tu consulta. Inténtalo de nuevo.",
                                    alertUser = true,
                                )
                            }
                        }
                        // Finish the broadcast well before Android's ~10s ANR limit while allowing
                        // workJob to continue running on the process scope if LLM/PC takes longer.
                        scope.launch {
                            try {
                                withTimeoutOrNull(FAST_BROADCAST_BUDGET_MS) { workJob.join() }
                            } finally {
                                pending.finish()
                            }
                        }
                    }

                    else -> pending.finish()
                }
            }
        }
    }

    companion object {
        private const val TAG = "IdupiCarReceiver"
        private const val FAST_BROADCAST_BUDGET_MS = 4_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
