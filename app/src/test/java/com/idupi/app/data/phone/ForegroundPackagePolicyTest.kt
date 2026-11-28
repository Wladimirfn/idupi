package com.idupi.app.data.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Foreground source precedence for the status report (agent direct actions
 * T1). The accessibility active window wins; a stale UsageStats value never
 * overrides it, and IDUPI's own package is never reported.
 */
class ForegroundPackagePolicyTest {

    @Test
    fun `the accessibility active window wins over a stale usage value`() {
        assertEquals(
            "com.whatsapp",
            ForegroundPackagePolicy.choose(
                activeWindow = "com.whatsapp",
                tracker = "com.whatsapp",
                usage = "com.twitter.android",
                ownPackage = "com.idupi.app",
            ),
        )
    }

    @Test
    fun `the tracker is the next fallback`() {
        assertEquals(
            "com.whatsapp",
            ForegroundPackagePolicy.choose(
                activeWindow = null,
                tracker = "com.whatsapp",
                usage = "com.twitter.android",
                ownPackage = "com.idupi.app",
            ),
        )
    }

    @Test
    fun `usage is only the last resort`() {
        assertEquals(
            "com.twitter.android",
            ForegroundPackagePolicy.choose(
                activeWindow = null,
                tracker = null,
                usage = "com.twitter.android",
                ownPackage = "com.idupi.app",
            ),
        )
        assertNull(
            ForegroundPackagePolicy.choose(
                activeWindow = null,
                tracker = null,
                usage = null,
                ownPackage = "com.idupi.app",
            ),
        )
    }

    @Test
    fun `the app's own package is skipped at every level`() {
        assertEquals(
            "com.whatsapp",
            ForegroundPackagePolicy.choose(
                activeWindow = "com.idupi.app",
                tracker = "com.idupi.app",
                usage = "com.whatsapp",
                ownPackage = "com.idupi.app",
            ),
        )
        assertNull(
            ForegroundPackagePolicy.choose(
                activeWindow = "com.idupi.app",
                tracker = "com.idupi.app",
                usage = "com.idupi.app",
                ownPackage = "com.idupi.app",
            ),
        )
    }

    @Test
    fun `blank values are ignored`() {
        assertEquals(
            "org.telegram.messenger",
            ForegroundPackagePolicy.choose(
                activeWindow = "   ",
                tracker = "",
                usage = "org.telegram.messenger",
                ownPackage = "com.idupi.app",
            ),
        )
    }
}
