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

    /** Waze's public deep link that searches by text and starts navigating. */
    fun wazeSearchUri(query: String): Uri = Uri.parse(
        "https://waze.com/ul?q=" + Uri.encode(query) + "&navigate=yes",
    )

    /** A maps search URI understood by Waze, Google Maps and similar apps. */
    fun geoSearchUri(query: String): Uri = Uri.parse("geo:0,0?q=" + Uri.encode(query))

    /**
     * R8c: when the own geocoder finds nothing, the destination text goes to
     * the navigation app's own search. Waze first, then any maps app that
     * understands a geo: query. The query is never logged.
     */
    fun searchDestination(context: Context, query: String): Boolean = runCatching {
        val waze = Intent(Intent.ACTION_VIEW, wazeSearchUri(query)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(WAZE_PACKAGE)
        }
        if (runCatching { context.startActivity(waze) }.isSuccess) {
            Log.i(TAG, "searchDestination started via waze-search")
            return@runCatching true
        }
        val fallback = Intent(Intent.ACTION_VIEW, geoSearchUri(query)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
        Log.i(TAG, "searchDestination started via geo-search")
        true
    }.onFailure {
        // Class only: a throwable message can echo the intent URI with the query.
        Log.w(TAG, "could not search a destination in native navigation: ${it.javaClass.simpleName}")
    }.getOrDefault(false)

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
