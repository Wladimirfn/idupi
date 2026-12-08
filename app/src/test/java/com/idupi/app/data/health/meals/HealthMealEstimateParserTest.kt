package com.idupi.app.data.health.meals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Meal estimate parser (task D2): strict JSON with a plain-text fallback. */
class HealthMealEstimateParserTest {

    @Test
    fun `a valid json object becomes a structured estimate`() {
        val estimate = HealthMealEstimateParser.parse(
            """{"kcal_min":900,"kcal_max":1200,"protein":"medio","carbs":"alto","fat":"alto","suggestion":"Agrega una ensalada."}""",
        )
        requireNotNull(estimate)
        assertFalse(estimate.plain)
        assertEquals(900, estimate.kcalMin)
        assertEquals(1200, estimate.kcalMax)
        assertEquals("medio", estimate.protein)
        assertEquals("alto", estimate.carbs)
        assertEquals("alto", estimate.fat)
        assertEquals("Agrega una ensalada.", estimate.suggestion)
        assertEquals("900-1200 kcal aprox.", estimate.rangeLabel())
    }

    @Test
    fun `numeric strings and fenced json are accepted`() {
        val estimate = HealthMealEstimateParser.parse(
            "```json\n{\"kcal_min\":\"800\",\"kcal_max\":\"1000\"}\n```",
        )
        requireNotNull(estimate)
        assertEquals(800, estimate.kcalMin)
        assertEquals(1000, estimate.kcalMax)
    }

    @Test
    fun `prose becomes a plain estimate`() {
        val estimate = HealthMealEstimateParser.parse("Unas 600 calorías, bastante proteína.")
        requireNotNull(estimate)
        assertTrue(estimate.plain)
        assertEquals("Unas 600 calorías, bastante proteína.", estimate.suggestion)
        assertNull(estimate.rangeLabel())
    }

    @Test
    fun `an invalid object falls back to plain text`() {
        val estimate = HealthMealEstimateParser.parse("""{"kcal_min": "mucho"}""")
        requireNotNull(estimate)
        assertTrue(estimate.plain)
        assertTrue(estimate.suggestion.contains("kcal_min"))
    }

    @Test
    fun `an inverted range falls back to plain text`() {
        val estimate = HealthMealEstimateParser.parse("""{"kcal_min":1200,"kcal_max":900}""")
        requireNotNull(estimate)
        assertTrue(estimate.plain)
    }

    @Test
    fun `an object without a range keeps its suggestion as plain text`() {
        val estimate = HealthMealEstimateParser.parse("""{"suggestion":"Comida liviana."}""")
        requireNotNull(estimate)
        assertTrue(estimate.plain)
        assertEquals("Comida liviana.", estimate.suggestion)
    }

    @Test
    fun `an empty reply is null`() {
        assertNull(HealthMealEstimateParser.parse(null))
        assertNull(HealthMealEstimateParser.parse("   "))
    }
}
