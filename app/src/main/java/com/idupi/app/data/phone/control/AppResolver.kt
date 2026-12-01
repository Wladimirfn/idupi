package com.idupi.app.data.phone.control

import java.text.Normalizer
import java.util.Locale

/** One installed, launchable app as the accessibility service sees it. */
data class LaunchableApp(
    val packageName: String,
    val label: String,
)

/**
 * Pure half of the `open` command (phone-agent T3): the Android side enumerates
 * installed launcher activities and this decides which one the owner/PC meant.
 *
 * Resolution is case- and diacritic-insensitive and ordered:
 * 1. exact package name (`com.whatsapp`),
 * 2. exact visible label (`WhatsApp`, `Cámara` == `camara`),
 * 3. exactly one app whose label or package contains the query (`whats`),
 * 4. when step 3 matched zero apps, a unique common Spanish/English synonym
 *    (e.g., `camara` -> `Camera`, `ajustes` -> `com.android.settings`).
 * Ambiguous partial matches always return null rather than opening the wrong app.
 */
object AppResolver {

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")

    private val SPANISH_SYNONYMS: Map<String, List<String>> = mapOf(
        "ajustes" to listOf("com.android.settings", "settings", "configuracion"),
        "configuracion" to listOf("com.android.settings", "ajustes", "settings"),
        "camara" to listOf("camera", "camara"),
        "galeria" to listOf("gallery", "galeria", "photos", "fotos"),
        "reloj" to listOf("clock", "reloj", "alarm"),
        "cronometro" to listOf("clock", "reloj", "alarm"),
        "calculadora" to listOf("calculator", "calculadora"),
        "calendario" to listOf("calendar", "calendario"),
        "contactos" to listOf("contacts", "contactos"),
        "telefono" to listOf("dialer", "phone", "telefono"),
        "llamadas" to listOf("dialer", "phone", "telefono"),
        "mensajes" to listOf("messaging", "messages", "mensajes"),
        "notas" to listOf("samsung notes", "notes", "notas", "keep"),
        "bloc de notas" to listOf("samsung notes", "notes", "notas", "keep"),
        "block de notas" to listOf("samsung notes", "notes", "notas", "keep"),
        "grabador" to listOf("voice recorder", "grabadora", "recorder"),
        "grabadora" to listOf("voice recorder", "grabadora", "recorder"),
        "correo" to listOf("gmail", "outlook", "email", "mail"),
        "mail" to listOf("gmail", "outlook", "email"),
        "navegador" to listOf("chrome", "samsung internet", "sbrowser", "firefox", "edge"),
        "musica" to listOf("spotify", "youtube music", "samsung music", "music"),
        "mapas" to listOf("maps", "waze"),
        "mapa" to listOf("maps", "waze"),
        "google maps" to listOf("com.google.android.apps.maps", "maps"),
        "archivos" to listOf("mis archivos", "my files", "files"),
    )

    fun resolve(query: String, apps: List<LaunchableApp>): LaunchableApp? {
        val wanted = query.trim()
        if (wanted.isEmpty()) return null
        val normWanted = normalize(wanted)

        apps.firstOrNull { it.packageName.equals(wanted, ignoreCase = true) }?.let { return it }
        apps.firstOrNull { it.label.equals(wanted, ignoreCase = true) }?.let { return it }
        apps.firstOrNull { normalize(it.label) == normWanted }?.let { return it }

        val partial = apps.filter {
            it.label.contains(wanted, ignoreCase = true) ||
                normalize(it.label).contains(normWanted) ||
                it.packageName.contains(wanted, ignoreCase = true)
        }
        if (partial.isNotEmpty()) {
            return partial.singleOrNull()
        }

        val aliases = SPANISH_SYNONYMS[normWanted] ?: return null
        for (alias in aliases) {
            val normAlias = normalize(alias)
            apps.firstOrNull { it.packageName.equals(alias, ignoreCase = true) }?.let { return it }
            apps.firstOrNull { normalize(it.label) == normAlias }?.let { return it }
        }
        for (alias in aliases) {
            val normAlias = normalize(alias)
            val aliasMatches = apps.filter {
                normalize(it.label).contains(normAlias) ||
                    it.packageName.lowercase(Locale.ROOT).contains(normAlias)
            }
            if (aliasMatches.size == 1) return aliasMatches.first()
        }
        return null
    }

    private fun normalize(raw: String): String =
        DIACRITICS.replace(Normalizer.normalize(raw.trim(), Normalizer.Form.NFD), "")
            .lowercase(Locale.ROOT)
}
