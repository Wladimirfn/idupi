package com.idupi.app.data.install

import android.content.Context
import android.content.Intent
import android.net.Uri

/** How an open/share request ended for the row. */
enum class DeliveryActionOutcome { OPENED, NO_APP }

/**
 * Opens and shares a saved delivery file. The interface keeps
 * [com.idupi.app.viewmodel.DeliveriesViewModel] free of Android intents in
 * JVM tests.
 */
interface DeliveryFileOpener {

    fun open(uri: String, mimeType: String): DeliveryActionOutcome

    fun share(uri: String, mimeType: String, name: String): DeliveryActionOutcome
}

/** Intent shapes shared by the in-app opener and the background save receiver. */
object DeliveryViewIntents {

    fun view(uri: String, mimeType: String): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(uri), mimeType.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun share(uri: String, mimeType: String, name: String): Intent =
        Intent(Intent.ACTION_SEND)
            .setType(mimeType.ifBlank { "*/*" })
            .putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            .putExtra(Intent.EXTRA_TITLE, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

/**
 * [DeliveryFileOpener] over the system intents: direct ACTION_VIEW when a
 * default handler exists, the chooser when several do, and [NO_APP] when the
 * phone has no app for that type (the screen then shows the toast).
 */
class AndroidDeliveryFileOpener(private val context: Context) : DeliveryFileOpener {

    override fun open(uri: String, mimeType: String): DeliveryActionOutcome {
        val view = DeliveryViewIntents.view(uri, mimeType)
        val canResolve = view.resolveActivity(context.packageManager) != null
        val hasTargets = context.packageManager.queryIntentActivities(view, 0).isNotEmpty()
        if (!canResolve && !hasTargets) return DeliveryActionOutcome.NO_APP
        val intent = if (canResolve) {
            view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent.createChooser(view, "Abrir con").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            DeliveryActionOutcome.OPENED
        }.getOrDefault(DeliveryActionOutcome.NO_APP)
    }

    override fun share(uri: String, mimeType: String, name: String): DeliveryActionOutcome {
        val share = DeliveryViewIntents.share(uri, mimeType, name)
        val hasTargets = context.packageManager.queryIntentActivities(share, 0).isNotEmpty()
        if (!hasTargets) return DeliveryActionOutcome.NO_APP
        val chooser = Intent.createChooser(share, "Compartir")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(chooser)
            DeliveryActionOutcome.OPENED
        }.getOrDefault(DeliveryActionOutcome.NO_APP)
    }
}
