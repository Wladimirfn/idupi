package com.idupi.app.data.startup

import com.idupi.app.data.vehicle.IduCarBridgeRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupServicePolicyTest {

    @Test
    fun `the car bridge restarts only for the phone host role`() {
        assertTrue(StartupServicePolicy.shouldRestartBridge(IduCarBridgeRole.PHONE_HOST))
        assertFalse(StartupServicePolicy.shouldRestartBridge(IduCarBridgeRole.CAR_CLIENT))
        assertFalse(StartupServicePolicy.shouldRestartBridge(IduCarBridgeRole.STANDALONE))
    }

    @Test
    fun `the accessibility rebind runs when control or bubble is enabled`() {
        assertTrue(StartupServicePolicy.shouldRebindAccessibility(phoneControlEnabled = true, phoneBubbleEnabled = false))
        assertTrue(StartupServicePolicy.shouldRebindAccessibility(phoneControlEnabled = false, phoneBubbleEnabled = true))
        assertTrue(StartupServicePolicy.shouldRebindAccessibility(phoneControlEnabled = true, phoneBubbleEnabled = true))
        assertFalse(StartupServicePolicy.shouldRebindAccessibility(phoneControlEnabled = false, phoneBubbleEnabled = false))
    }
}
