package com.idupi.app.data.vehicle.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObdRetryPolicyTest {

    @Test
    fun `first five retries wait eight seconds`() {
        for (attempt in 1..5) {
            assertEquals(8_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.CONNECTION_LOST, attempt))
        }
    }

    @Test
    fun `then fifteen thirty and sixty capped`() {
        assertEquals(15_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.CAR_SILENT, 6))
        assertEquals(30_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.ADAPTER_SILENT, 7))
        assertEquals(60_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.CONNECTION_LOST, 8))
        assertEquals(60_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.CONNECTION_LOST, 99))
    }

    @Test
    fun `non retryable kinds stop`() {
        assertNull(ObdRetryPolicy.retryDelayMs(ObdErrorKind.NO_PERMISSION, 1))
        assertNull(ObdRetryPolicy.retryDelayMs(ObdErrorKind.NOT_PAIRED, 3))
    }

    @Test
    fun `attempts below one behave like the first`() {
        assertEquals(8_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.BLUETOOTH_OFF, 0))
        assertEquals(8_000L, ObdRetryPolicy.retryDelayMs(ObdErrorKind.BLUETOOTH_OFF, -2))
    }
}
