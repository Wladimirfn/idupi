package com.idupi.app.ui.iducar

import android.content.Context
import android.content.Intent
import android.provider.Settings

/** Opens the standard Android / head-unit Settings from inside IDUCar. */
internal fun openCarAndroidSettings(context: Context): Boolean = runCatching {
    context.startActivity(
        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    true
}.getOrDefault(false)
