package com.idupi.app.data.health.meals

import android.content.Context
import com.idupi.app.IduPiApp
import com.idupi.app.data.car.CarAssistantCoordinator
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Android facade of the food log (task D2): local persistence plus the optional
 * PC estimate through the app's existing one-shot agent turn
 * ([CarAssistantCoordinator.askResearchText]). No new server route.
 *
 * The existing one-shot path carries text only, so a photo is stored locally
 * and never sent. Nothing about the meal reaches a log line.
 */
object HealthMealCenter {

    /** Enough for the agent to answer, short enough not to look stuck. */
    private const val ESTIMATE_BUDGET_MS = 45_000L

    fun load(): List<HealthMealEntry> = HealthMealStore(IduPiApp.instance).load()

    fun photoStore(context: Context = IduPiApp.instance): HealthMealPhotoStore =
        HealthMealPhotoStore(context)

    fun add(
        text: String,
        photoPath: String?,
        atMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): HealthMealEntry? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val hour = Instant.ofEpochMilli(atMillis).atZone(zone).hour
        val entry = HealthMealEntry(
            id = UUID.randomUUID().toString(),
            atMillis = atMillis,
            mealType = MealType.infer(hour).token,
            text = clean.take(MAX_TEXT),
            photoPath = photoPath,
        )
        HealthMealStore(IduPiApp.instance).add(entry)
        return entry
    }

    fun remove(entry: HealthMealEntry) {
        HealthMealStore(IduPiApp.instance).remove(entry.id)
        photoStore().delete(entry.photoPath)
    }

    /**
     * Asks the PC for an approximate estimate and stores it on the entry. Null
     * when the PC is unreachable or the reply is empty: the entry is kept and
     * the UI offers "Estimar luego".
     */
    suspend fun estimate(entry: HealthMealEntry): HealthMealEstimate? {
        val context = IduPiApp.instance
        val hour = Instant.ofEpochMilli(entry.atMillis).atZone(ZoneId.systemDefault()).hour
        val prompt = buildPrompt(entry.text, MealType.fromToken(entry.mealType, hour), entry.atMillis)
        val reply = CarAssistantCoordinator.askResearchText(context, prompt, ESTIMATE_BUDGET_MS)
        val estimate = HealthMealEstimateParser.parse(reply) ?: return null
        HealthMealStore(context).update(entry.copy(estimate = estimate))
        return estimate
    }

    private fun buildPrompt(text: String, type: MealType, atMillis: Long): String {
        val time = Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault())
        val clock = String.format(java.util.Locale.US, "%02d:%02d", time.hour, time.minute)
        return buildString {
            appendLine("Estimate one meal for a personal food log. Reply ONLY with one compact JSON object, without markdown.")
            appendLine("The reply must be in neutral Spanish (tú, never voseo).")
            appendLine("Meal: \"$text\"")
            appendLine("Meal type: ${type.label} · local time $clock")
            appendLine(
                "JSON shape: {\"kcal_min\": <int>, \"kcal_max\": <int>, " +
                    "\"protein\": \"alto|medio|bajo\", \"carbs\": \"alto|medio|bajo\", " +
                    "\"fat\": \"alto|medio|bajo\", \"suggestion\": \"<one short sentence>\"}."
            )
            append("The kcal range is approximate; never give medical advice.")
        }
    }

    private const val MAX_TEXT = 500
}
