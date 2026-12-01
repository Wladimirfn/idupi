package com.idupi.app.data.phone.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSystemCommandTest {

    private fun valid(raw: String): PhoneCommand.SystemControl {
        val result = CommandParser.parse(raw)
        assertTrue("expected valid, got $result", result is CommandParseResult.Valid)
        return (result as CommandParseResult.Valid).command as PhoneCommand.SystemControl
    }

    private fun invalid(raw: String): CommandParseResult.Invalid {
        val result = CommandParser.parse(raw)
        assertTrue("expected invalid, got $result", result is CommandParseResult.Invalid)
        return result as CommandParseResult.Invalid
    }

    @Test
    fun `parses valid native and shell system controls`() {
        assertEquals(
            PhoneCommand.SystemControl("phc-1", null, SystemAction.STATE),
            valid("""{"id":"phc-1","type":"system","args":{"action":"state"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-2", null, SystemAction.TORCH, value = "on"),
            valid("""{"id":"phc-2","type":"system","args":{"action":"torch","value":"on"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-3", null, SystemAction.VOLUME, value = "65", stream = "media"),
            valid("""{"id":"phc-3","type":"system","args":{"action":"volume","stream":"media","value":"65"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-4", null, SystemAction.BRIGHTNESS, value = "auto"),
            valid("""{"id":"phc-4","type":"system","args":{"action":"brightness","value":"auto"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-5", null, SystemAction.ALARM, value = "07:30", label = "Despertar"),
            valid("""{"id":"phc-5","type":"system","args":{"action":"alarm","value":"07:30","label":"Despertar"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-6", null, SystemAction.TIMER, value = "300", label = "Pasta"),
            valid("""{"id":"phc-6","type":"system","args":{"action":"timer","value":"300","label":"Pasta"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-7", null, SystemAction.OPEN_URL, value = "https://maps.google.com/?q=Santiago"),
            valid("""{"id":"phc-7","type":"system","args":{"action":"open-url","value":"https://maps.google.com/?q=Santiago"}}"""),
        )
        assertEquals(
            PhoneCommand.SystemControl("phc-8", null, SystemAction.DND, value = "priority"),
            valid("""{"id":"phc-8","type":"system","args":{"action":"dnd","value":"priority"}}"""),
        )
    }

    @Test
    fun `rejects unsafe url schemes, out-of-range values, and stray arguments`() {
        invalid("""{"id":"phc-1","type":"system","args":{"action":"open-url","value":"file:///etc/passwd"}}""")
        invalid("""{"id":"phc-2","type":"system","args":{"action":"open-url","value":"javascript:alert(1)"}}""")
        invalid("""{"id":"phc-3","type":"system","args":{"action":"open-url","value":"content://settings/secure"}}""")
        invalid("""{"id":"phc-4","type":"system","args":{"action":"brightness","value":"120"}}""")
        invalid("""{"id":"phc-5","type":"system","args":{"action":"volume","stream":"media","value":"105"}}""")
        invalid("""{"id":"phc-6","type":"system","args":{"action":"volume","stream":"unknown","value":"50"}}""")
        invalid("""{"id":"phc-7","type":"system","args":{"action":"alarm","value":"25:00"}}""")
        invalid("""{"id":"phc-8","type":"system","args":{"action":"timer","value":"0"}}""")
        invalid("""{"id":"phc-9","type":"system","args":{"action":"state","value":"on"}}""")
        invalid("""{"id":"phc-10","type":"system","args":{"action":"wifi","value":"on","label":"nope"}}""")
        invalid("""{"id":"phc-11","type":"system","args":{"action":"reboot","value":"now"}}""")
    }

    @Test
    fun `system action classifications and pure parsers stay exact`() {
        assertTrue(SystemAction.STATE.isReadOnlyOrNavigation)
        assertTrue(SystemAction.OPEN_URL.isReadOnlyOrNavigation)
        assertFalse(SystemAction.TORCH.isReadOnlyOrNavigation)
        assertFalse(SystemAction.WIFI.isReadOnlyOrNavigation)
        assertTrue(SystemAction.WIFI.usesShellBridge)
        assertTrue(SystemAction.BRIGHTNESS.usesShellBridge)
        assertFalse(SystemAction.TORCH.usesShellBridge)

        assertEquals(7 to 5, PhoneSystemRules.parseAlarmTime("7:05"))
        assertEquals(23 to 59, PhoneSystemRules.parseAlarmTime("23:59"))
        assertNull(PhoneSystemRules.parseAlarmTime("24:00"))
        assertTrue(PhoneSystemRules.isSafeOpenUrl("geo:0,0?q=cafeteria"))
        assertFalse(PhoneSystemRules.isSafeOpenUrl("https://example.com/a b"))
    }
}
