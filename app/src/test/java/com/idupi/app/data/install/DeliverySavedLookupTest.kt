package com.idupi.app.data.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Saved-file resolution (deliveries-everything T2): "Abrir" exists only while
 * the remembered content URI still answers.
 */
class DeliverySavedLookupTest {

    private val uri = "content://media/external/downloads/42"

    @Test
    fun `a saved uri that still resolves is openable`() {
        assertEquals(uri, DeliverySavedLookup.openable(uri) { true })
    }

    @Test
    fun `a deleted file is not openable`() {
        assertNull(DeliverySavedLookup.openable(uri) { false })
    }

    @Test
    fun `missing or blank uris are not openable and are not queried`() {
        assertNull(DeliverySavedLookup.openable(null) { error("must not be queried") })
        assertNull(DeliverySavedLookup.openable("   ") { error("must not be queried") })
    }
}
