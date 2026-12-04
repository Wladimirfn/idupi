package com.idupi.app.data.vehicle

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.util.Locale

/**
 * Best-effort handoff from the in-car web map to the native Android Auto
 * navigation app. Every launch is guarded so a missing app or odd intent
 * resolver never crashes the car UI.
 */
object IduCarNativeNavigation {

    private const val TAG = "IduCarNav"
    private const val MAPS_PACKAGE = "com.google.android.apps.maps"
    private const val WAZE_PACKAGE = "com.waze"

    fun open(context: Context, target: IduCarNativeNavTarget): Boolean = runCatching {
        val packageName = when (target) {
            IduCarNativeNavTarget.GOOGLE_MAPS -> MAPS_PACKAGE
            IduCarNativeNavTarget.WAZE -> WAZE_PACKAGE
        }
        context.packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            return true
        }
        val fallback = when (target) {
            IduCarNativeNavTarget.GOOGLE_MAPS -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))
            IduCarNativeNavTarget.WAZE -> Intent(Intent.ACTION_VIEW, Uri.parse("waze://"))
        }
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(fallback)
        true
    }.onFailure {
        Log.w(TAG, "could not open native navigation for $target", it)
    }.getOrDefault(false)

    /**
     * Opens Waze already navigating to one destination through its public deep
     * link. Tries the Waze package first, then lets any app that understands
     * the link answer, exactly like [open] never crashes on a missing app.
     */
    /** Waze's public deep link that starts navigating to a point. */
    fun wazeUri(latitude: Double, longitude: Double): Uri = Uri.parse(
        "https://waze.com/ul?ll=" +
            String.format(Locale.US, "%.6f", latitude) + "," +
            String.format(Locale.US, "%.6f", longitude) +
            "&navigate=yes",
    )

    fun navigateTo(context: Context, latitude: Double, longitude: Double): Boolean = runCatching {
        val uri = wazeUri(latitude, longitude)
        val direct = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(WAZE_PACKAGE)
        }
        val launchedDirectly = runCatching { context.startActivity(direct) }.isSuccess
        if (launchedDirectly) return@runCatching true
        val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
        true
    }.onFailure {
        Log.w(TAG, "could not open Waze navigation", it)
    }.getOrDefault(false)
}
