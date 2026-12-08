package com.idupi.app.data.phone.media

/**
 * Pure MediaStore filter builder for `media list` (presentations F1).
 *
 * The WhatsApp media folders are plain directories under `Android/media`, so
 * a `RELATIVE_PATH LIKE '<folder>%'` filter needs no permission beyond
 * `READ_MEDIA_IMAGES` on Android 13+. Folder names are fixed here, never built
 * from chat data: the filesystem does not know who sent an image.
 */
data class PhoneMediaFilter(
    val app: String = PhoneMediaQuery.APP_ALL,
    val sinceMinutes: Int? = null,
    val limit: Int = PhoneMediaQuery.DEFAULT_LIMIT,
)

/** One ready-to-run MediaStore query. */
data class PhoneMediaSelection(
    val selection: String,
    val selectionArgs: List<String>,
    val sortOrder: String,
)

object PhoneMediaQuery {

    const val APP_WHATSAPP = "whatsapp"
    const val APP_CAMERA = "camera"
    const val APP_ALL = "all"

    const val DEFAULT_LIMIT = 30
    const val MAX_LIMIT = 60

    val WHATSAPP_FOLDERS = listOf(
        "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images",
    )

    const val CAMERA_FOLDER = "DCIM/Camera"

    /** Newest first, the same order the PC CLI prints. */
    const val SORT_ORDER = "DATE_ADDED DESC"

    fun foldersFor(app: String): List<String> = when (app) {
        APP_WHATSAPP -> WHATSAPP_FOLDERS
        APP_CAMERA -> listOf(CAMERA_FOLDER)
        else -> WHATSAPP_FOLDERS + CAMERA_FOLDER
    }

    /**
     * Builds the selection for one filter. `sinceMinutes` becomes an absolute
     * `DATE_ADDED` bound computed from [nowMillis] (MediaStore stores seconds);
     * an absent bound keeps every image.
     */
    fun selectionFor(
        app: String,
        sinceMinutes: Int?,
        nowMillis: Long,
    ): PhoneMediaSelection {
        val folders = foldersFor(app)
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        clauses += "(" + folders.joinToString(" OR ") { "RELATIVE_PATH LIKE ?" } + ")"
        for (folder in folders) args += "$folder%"
        if (sinceMinutes != null) {
            val nowSeconds = nowMillis / 1000L
            val sinceSeconds = (nowSeconds - sinceMinutes * 60L).coerceAtLeast(0L)
            clauses += "DATE_ADDED >= ?"
            args += sinceSeconds.toString()
        }
        return PhoneMediaSelection(
            selection = clauses.joinToString(" AND "),
            selectionArgs = args,
            sortOrder = SORT_ORDER,
        )
    }

    /** SQL suffix with the row cap; the provider accepts `LIMIT` here. */
    fun limitedSortOrder(limit: Int): String =
        "$SORT_ORDER LIMIT ${limit.coerceIn(1, MAX_LIMIT)}"
}
