package com.idupi.app.data.routines

import java.util.Locale

/**
 * App category a routine is learned on (task H1). Coarse on purpose: the phone
 * only needs enough to say "juegos", "redes" or "comida" and to open the most
 * used app of the category.
 */
enum class RoutineCategory(val token: String) {
    GAMES("games"),
    SOCIAL("social"),
    VIDEO("video"),
    MUSIC("music"),
    PRODUCTIVITY("productivity"),
    FOOD("food"),
    OTHER("other");

    companion object {
        fun fromToken(token: String?): RoutineCategory? =
            entries.firstOrNull { it.token == token }
    }
}

/**
 * `ApplicationInfo.category` values copied here so the learner and its JVM tests
 * never import the Android framework. They are stable public constants.
 */
object RoutineAppCategories {
    const val UNDEFINED = -1
    const val GAME = 0
    const val AUDIO = 1
    const val VIDEO = 2
    const val IMAGE = 3
    const val SOCIAL = 4
    const val NEWS = 5
    const val MAPS = 6
    const val PRODUCTIVITY = 7
}

/**
 * Maps (package, `ApplicationInfo.category`) to a [RoutineCategory].
 *
 * `ApplicationInfo.category` is the primary signal; the small allowlist covers
 * apps that leave it undefined or mislabel it (games, food delivery, music),
 * matched by package prefix. Pure, so the mapping is pinned by a JVM test.
 */
object RoutineCategoryClassifier {

    private val ALLOWLIST: List<Pair<RoutineCategory, List<String>>> = listOf(
        RoutineCategory.FOOD to listOf(
            "com.rappi", "com.ubercab.eats", "com.pedidosya", "com.glovo",
            "com.justeat", "com.doordash", "com.grubhub", "com.deliveroo",
            "com.ubereats", "com.ifood",
        ),
        RoutineCategory.MUSIC to listOf(
            "com.spotify", "com.deezer", "com.soundcloud", "com.apple.android.music",
            "com.google.android.apps.youtube.music", "com.sec.android.app.music",
            "com.amazon.mp3", "com.shazam",
        ),
        RoutineCategory.VIDEO to listOf(
            "com.google.android.youtube", "com.netflix", "com.twitch",
            "com.amazon.avod", "com.disney", "com.hbo", "com.google.android.videos",
        ),
        RoutineCategory.SOCIAL to listOf(
            "com.whatsapp", "com.instagram", "com.facebook", "com.zhiliaoapp",
            "com.twitter", "com.x.", "org.telegram", "com.snapchat", "com.discord",
            "com.linkedin",
        ),
        RoutineCategory.GAMES to listOf(
            "com.supercell", "com.king.", "com.roblox", "com.mojang",
            "com.innersloth", "com.riotgames", "com.epicgames", "com.mihoyo",
            "com.ea.game", "com.gameloft", "com.mattel",
        ),
    )

    fun classify(packageName: String, appCategory: Int): RoutineCategory {
        val pkg = packageName.lowercase(Locale.ROOT)
        if (pkg.isNotEmpty()) {
            ALLOWLIST.firstOrNull { (_, prefixes) -> prefixes.any { pkg.startsWith(it) } }
                ?.let { return it.first }
        }
        return when (appCategory) {
            RoutineAppCategories.GAME -> RoutineCategory.GAMES
            RoutineAppCategories.AUDIO -> RoutineCategory.MUSIC
            RoutineAppCategories.VIDEO -> RoutineCategory.VIDEO
            RoutineAppCategories.SOCIAL -> RoutineCategory.SOCIAL
            RoutineAppCategories.PRODUCTIVITY -> RoutineCategory.PRODUCTIVITY
            else -> RoutineCategory.OTHER
        }
    }
}
