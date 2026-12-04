package com.idupi.app.data.vehicle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R9d: the drive log rotates at exactly 1 MiB and keeps one backup. The
 * decision is pure, so it is tested without storage or a logcat process.
 */
class IduCarDriveLogRotationTest {

    @Test
    fun `rotates only when the incoming line would pass the limit`() {
        val max = IduCarDriveLogRotation.MAX_BYTES
        assertFalse(IduCarDriveLogRotation.shouldRotate(0L, max * 2))
        assertFalse(IduCarDriveLogRotation.shouldRotate(max - 10L, 10L))
        assertTrue(IduCarDriveLogRotation.shouldRotate(max - 10L, 11L))
        assertTrue(IduCarDriveLogRotation.shouldRotate(max, 1L))
    }

    @Test
    fun `an empty file never rotates and a custom limit is honoured`() {
        assertFalse(IduCarDriveLogRotation.shouldRotate(0L, Long.MAX_VALUE))
        assertFalse(IduCarDriveLogRotation.shouldRotate(100L, 100L, maxBytes = 200L))
        assertTrue(IduCarDriveLogRotation.shouldRotate(150L, 51L, maxBytes = 200L))
    }
}
