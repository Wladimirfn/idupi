package com.idupi.app.domain.model

/** What kind of file a delivery row shows (deliveries-everything T2). */
enum class DeliveryFileCategory(val label: String) {
    DOCUMENT("Documento"),
    IMAGE("Imagen"),
    VIDEO("Video"),
    AUDIO("Audio"),
    ARCHIVE("Archivo comprimido"),
    FILE("Archivo"),
}

/**
 * Mime -> owner-facing file type. Pure so the row labels are pinned by JVM
 * tests; the screen only maps the category to an icon.
 *
 * A missing or generic (`application/octet-stream`) mime falls back to the
 * extension, which is what the PC sends for an unusual type.
 */
object DeliveryFileTypes {

    private const val GENERIC_MIME = "application/octet-stream"

    private val ARCHIVE_MIMES = setOf(
        "application/zip",
        "application/x-zip-compressed",
        "application/x-rar-compressed",
        "application/vnd.rar",
        "application/x-7z-compressed",
        "application/gzip",
        "application/x-gzip",
        "application/x-tar",
        "application/x-bzip2",
        "application/x-compressed",
    )

    private val DOCUMENT_MIMES = setOf(
        "application/pdf",
        "application/msword",
        "application/rtf",
        "application/json",
        "application/xml",
    )

    private val DOCUMENT_PREFIXES = listOf(
        "application/vnd.openxmlformats-officedocument",
        "application/vnd.oasis.opendocument",
    )

    private val ARCHIVE_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz",
    )

    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "txt", "md", "csv", "json", "xml", "doc", "docx", "xls", "xlsx",
        "ppt", "pptx", "odt", "ods", "odp", "rtf",
    )

    private val IMAGE_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "svg",
    )

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp",
    )

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "wav", "ogg", "m4a", "flac", "aac", "opus", "amr",
    )

    fun category(mimeType: String?, name: String = ""): DeliveryFileCategory {
        val mime = mimeType.orEmpty().substringBefore(';').trim().lowercase()
        when {
            mime.startsWith("image/") -> return DeliveryFileCategory.IMAGE
            mime.startsWith("video/") -> return DeliveryFileCategory.VIDEO
            mime.startsWith("audio/") -> return DeliveryFileCategory.AUDIO
            mime.startsWith("text/") -> return DeliveryFileCategory.DOCUMENT
            mime in ARCHIVE_MIMES -> return DeliveryFileCategory.ARCHIVE
            mime in DOCUMENT_MIMES -> return DeliveryFileCategory.DOCUMENT
            DOCUMENT_PREFIXES.any { mime.startsWith(it) } ->
                return DeliveryFileCategory.DOCUMENT
        }
        if (mime.isNotEmpty() && mime != GENERIC_MIME) return DeliveryFileCategory.FILE
        return categoryFromExtension(name)
    }

    fun label(mimeType: String?, name: String = ""): String = category(mimeType, name).label

    private fun categoryFromExtension(name: String): DeliveryFileCategory {
        val extension = name.substringAfterLast('.', "").trim().lowercase()
        if (extension.isEmpty()) return DeliveryFileCategory.FILE
        return when (extension) {
            in DOCUMENT_EXTENSIONS -> DeliveryFileCategory.DOCUMENT
            in IMAGE_EXTENSIONS -> DeliveryFileCategory.IMAGE
            in VIDEO_EXTENSIONS -> DeliveryFileCategory.VIDEO
            in AUDIO_EXTENSIONS -> DeliveryFileCategory.AUDIO
            in ARCHIVE_EXTENSIONS -> DeliveryFileCategory.ARCHIVE
            else -> DeliveryFileCategory.FILE
        }
    }
}
