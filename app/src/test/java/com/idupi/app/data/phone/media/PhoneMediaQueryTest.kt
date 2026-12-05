package com.idupi.app.data.phone.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure MediaStore filter builder (presentations F1): the WhatsApp folders, the
 * camera roll, the optional age bound and the row cap.
 */
class PhoneMediaQueryTest {

    private val nowMillis = 1_700_000_000_000L
    private val nowSeconds = nowMillis / 1000L

    @Test
    fun `whatsapp filter covers both WhatsApp packages`() {
        val query = PhoneMediaQuery.selectionFor("whatsapp", null, nowMillis)
        assertTrue(query.selection.contains("RELATIVE_PATH LIKE ?"))
        assertTrue(query.selection.contains(" OR "))
        assertEquals(2, query.selectionArgs.size)
        assertEquals(
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images%",
            query.selectionArgs[0],
        )
        assertEquals(
            "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images%",
            query.selectionArgs[1],
        )
        assertEquals("DATE_ADDED DESC", query.sortOrder)
    }

    @Test
    fun `camera filter covers the camera roll only`() {
        val query = PhoneMediaQuery.selectionFor("camera", null, nowMillis)
        assertEquals(listOf("DCIM/Camera%"), query.selectionArgs)
        assertTrue(!query.selection.contains("whatsapp"))
    }

    @Test
    fun `all filter covers WhatsApp plus the camera roll`() {
        val query = PhoneMediaQuery.selectionFor("all", null, nowMillis)
        assertEquals(3, query.selectionArgs.size)
        assertTrue(query.selectionArgs.last().startsWith("DCIM/Camera"))
    }

    @Test
    fun `since minutes becomes an absolute DATE_ADDED bound`() {
        val query = PhoneMediaQuery.selectionFor("whatsapp", 240, nowMillis)
        assertTrue(query.selection.contains("DATE_ADDED >= ?"))
        assertEquals((nowSeconds - 240 * 60L).toString(), query.selectionArgs.last())
    }

    @Test
    fun `a since older than the epoch clamps to zero`() {
        val query = PhoneMediaQuery.selectionFor("camera", 600_000, 1_000L)
        assertEquals("0", query.selectionArgs.last())
    }

    @Test
    fun `the row cap is applied to the sort order and bounded`() {
        assertEquals("DATE_ADDED DESC LIMIT 12", PhoneMediaQuery.limitedSortOrder(12))
        assertEquals("DATE_ADDED DESC LIMIT 60", PhoneMediaQuery.limitedSortOrder(999))
        assertEquals("DATE_ADDED DESC LIMIT 1", PhoneMediaQuery.limitedSortOrder(0))
    }
}
