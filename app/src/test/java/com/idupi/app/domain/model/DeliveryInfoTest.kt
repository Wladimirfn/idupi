package com.idupi.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delivery wire additions for non-APK files (deliveries-everything T2). */
class DeliveryInfoTest {

    @Test
    fun `old entries default to an apk with no mime`() {
        val info = DeliveryInfo(id = "dlv-old", name = "app-release.apk")

        assertEquals(DeliveryInfo.KIND_APK, info.kind)
        assertEquals("", info.mimeType)
        assertTrue(info.isApk)
    }

    @Test
    fun `a file kind with a non-apk name is not an apk`() {
        val info = DeliveryInfo(
            id = "dlv-file",
            name = "informe.pdf",
            kind = DeliveryInfo.KIND_FILE,
            mimeType = "application/pdf",
        )

        assertFalse(info.isApk)
    }

    @Test
    fun `an apk name still installs even when the kind says file`() {
        assertTrue(DeliveryInfo(name = "app.APK", kind = DeliveryInfo.KIND_FILE).isApk)
    }

    @Test
    fun `a file kind without an extension is still a file`() {
        assertFalse(DeliveryInfo(name = "LEEME", kind = DeliveryInfo.KIND_FILE).isApk)
    }
}
