package com.idupi.app.data.health.meals

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Food log models and codec (task D2): inference, totals and legacy loads. */
class HealthMealModelsTest {

    private val zone = ZoneId.of("America/Santiago")

    private fun atMillis(hour: Int, minute: Int = 30): Long =
        ZonedDateTime.of(2026, 12, 5, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `meal type is inferred from the local hour`() {
        assertEquals(MealType.BREAKFAST, MealType.infer(8))
        assertEquals(MealType.LUNCH, MealType.infer(13))
        assertEquals(MealType.ONCE, MealType.infer(17))
        assertEquals(MealType.DINNER, MealType.infer(20))
        assertEquals(MealType.SNACK, MealType.infer(3))
        assertEquals(MealType.BREAKFAST, MealType.infer(5))
        assertEquals(MealType.DINNER, MealType.infer(21))
        assertEquals(MealType.SNACK, MealType.infer(22))
    }

    @Test
    fun `a missing meal type token is inferred from the entry time`() {
        val entry = HealthMealEntry(id = "m1", atMillis = atMillis(13), text = "almuerzo")
        assertEquals(MealType.LUNCH, entry.type(zone))
    }

    @Test
    fun `codec round trip keeps entries and estimates`() {
        val entry = HealthMealEntry(
            id = "m1",
            atMillis = atMillis(13),
            mealType = MealType.LUNCH.token,
            text = "2 completos y una bebida",
            photoPath = "/data/app/meals/x.jpg",
            estimate = HealthMealEstimate(
                kcalMin = 900,
                kcalMax = 1200,
                protein = "medio",
                carbs = "alto",
                fat = "alto",
                suggestion = "Agrega una ensalada.",
                plain = false,
            ),
        )
        val decoded = HealthMealCodec.decode(HealthMealCodec.encode(listOf(entry)))
        assertEquals(listOf(entry), decoded)
    }

    @Test
    fun `legacy entries without meal type or estimate still load`() {
        val legacy = HealthMealCodec.decode(
            """[{"id":"old","atMillis":${atMillis(13)},"text":"solo texto","unknown":true}]""",
        )
        assertEquals(1, legacy.size)
        assertEquals("solo texto", legacy.first().text)
        assertEquals(MealType.LUNCH, legacy.first().type(zone))
        assertNull(legacy.first().estimate)
    }

    @Test
    fun `blank or corrupt blobs load as an empty log`() {
        assertTrue(HealthMealCodec.decode(null).isEmpty())
        assertTrue(HealthMealCodec.decode("").isEmpty())
        assertTrue(HealthMealCodec.decode("[not json").isEmpty())
    }

    @Test
    fun `day summary counts today's meals and sums the estimated range`() {
        val entries = listOf(
            HealthMealEntry(
                id = "1",
                atMillis = atMillis(9),
                text = "café",
                estimate = HealthMealEstimate(kcalMin = 100, kcalMax = 200),
            ),
            HealthMealEntry(
                id = "2",
                atMillis = atMillis(13),
                text = "almuerzo",
                estimate = HealthMealEstimate(kcalMin = 700, kcalMax = 900),
            ),
            HealthMealEntry(
                id = "3",
                atMillis = ZonedDateTime.of(2026, 12, 4, 13, 0, 0, 0, zone)
                    .toInstant().toEpochMilli(),
                text = "ayer",
                estimate = HealthMealEstimate(kcalMin = 500, kcalMax = 600),
            ),
        )
        val summary = HealthMeals.daySummary(entries, "2026-12-05", zone)
        assertEquals(2, summary.count)
        assertEquals(800, summary.kcalMin)
        assertEquals(1100, summary.kcalMax)
        assertEquals("2 comidas · 800-1100 kcal aprox.", summary.line())
        assertNotNull(summary.line())
        assertFalse(HealthMeals.daySummary(entries, "2026-12-06", zone).hasEstimate)
    }
}
