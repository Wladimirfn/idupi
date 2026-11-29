package com.idupi.app.data.xiaomi.cloud

import android.util.Log

/**
 * Single log seam for the Xiaomi integration.
 *
 * Callers log counts, regions and outcomes only: never tokens, keys, passwords,
 * their hashes, ssecurity, service tokens, QR URLs or raw response bodies.
 * Tests replace [sink] with a recorder to prove that invariant.
 */
internal object XiaomiLog {

    var sink: ((String, String) -> Unit)? = null

    fun info(tag: String, message: String) {
        val target = sink
        if (target != null) {
            target(tag, message)
        } else {
            Log.i(tag, message)
        }
    }
}
