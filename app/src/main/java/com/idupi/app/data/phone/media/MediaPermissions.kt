package com.idupi.app.data.phone.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Photo access for `media list|pull` (presentations F1).
 *
 * Android 13 split storage access into media types: images need
 * `READ_MEDIA_IMAGES`; older versions use `READ_EXTERNAL_STORAGE`. The
 * permission is optional like contacts: without it the command answers the
 * fixed error the agent relays, and nothing else breaks.
 */
object MediaPermissions {

    /** The runtime permission this Android version asks for. */
    val permission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasRead(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED

    /** The exact line the agent relays when access is missing. */
    const val MISSING_MESSAGE = "Dale a IDUPI permiso de fotos"
}
