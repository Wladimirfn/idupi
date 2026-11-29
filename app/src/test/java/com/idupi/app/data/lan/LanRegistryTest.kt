package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Merge and identity rules for the last-known list (lan-devices T1). */
class LanRegistryTest {

    private fun device(
        id: String = "lan-a",
        name: String = "LG webOS TV E533",
        ip: String = "192.168.1.11",
        kind: LanKind = LanKind.TV,
        paired: Boolean = false,
        mac: String? = null,
        uuid: String? = null,
        services: List<String> = emptyList(),
        lastSeen: Long = 1L,
    ) = LanDevice(
        id = id,
        name = name,
        ip = ip,
        kind = kind,
        paired = paired,
        mac = mac,
        uuid = uuid,
        services = services,
        lastSeenMillis = lastSeen,
    )

    @Test
    fun `same ip updates the existing row and keeps its id and pairing`() {
        val existing = device(paired = true)
        val discovered = device(
            id = "other",
            name = "LG TV del salón",
            kind = LanKind.TV,
            services = listOf("_hap._tcp"),
        )
        val merged = LanRegistry.merge(listOf(existing), listOf(discovered), nowMillis = 50L)
        assertEquals(1, merged.size)
        assertEquals("lan-a", merged[0].id)
        assertEquals("LG TV del salón", merged[0].name)
        assertTrue(merged[0].paired)
        assertEquals(50L, merged[0].lastSeenMillis)
    }

    @Test
    fun `uuid and mac match even when the ip changed`() {
        val existing = device(id = "lan-uuid", ip = "192.168.1.20", uuid = "abc-123")
        val discovered = device(id = "", ip = "192.168.1.21", uuid = "abc-123")
        val byUuid = LanRegistry.merge(listOf(existing), listOf(discovered), nowMillis = 5L)
        assertEquals(1, byUuid.size)
        assertEquals("lan-uuid", byUuid[0].id)
        assertEquals("192.168.1.21", byUuid[0].ip)

        val mac = device(id = "lan-mac", ip = "10.0.0.4", mac = "AA:BB:CC:DD:EE:FF")
        val moved = device(id = "", ip = "10.0.0.9", mac = "aabbccddeeff")
        val byMac = LanRegistry.merge(listOf(mac), listOf(moved), nowMillis = 6L)
        assertEquals(1, byMac.size)
        assertEquals("lan-mac", byMac[0].id)
        assertEquals("AA:BB:CC:DD:EE:FF", byMac[0].mac)
    }

    @Test
    fun `unseen devices stay and new ones are appended`() {
        val old = device(id = "lan-old", ip = "192.168.1.30", lastSeen = 1L)
        val new = device(
            id = "",
            name = "Sonos",
            ip = "192.168.1.40",
            kind = LanKind.SPEAKER,
            lastSeen = 0L,
        )
        val merged = LanRegistry.merge(listOf(old), listOf(new), nowMillis = 99L)
        assertEquals(2, merged.size)
        assertEquals("lan-old", merged.first { it.ip.endsWith(".30") }.id)
        assertEquals(99L, merged.first { it.ip.endsWith(".40") }.lastSeenMillis)
    }

    @Test
    fun `merge by ip puts several protocols in one row`() {
        val mdns = device(
            id = "",
            name = "TV",
            services = listOf("_hap._tcp"),
            mac = "AA:BB:CC:DD:EE:FF",
            kind = LanKind.TV,
        )
        val ssdp = device(
            id = "",
            name = "Living Room",
            kind = LanKind.PLAYER,
            services = listOf("upnp:rootdevice"),
        )
        val merged = LanRegistry.mergeByIp(listOf(mdns, ssdp), nowMillis = 10L)
        assertEquals(1, merged.size)
        assertEquals("AA:BB:CC:DD:EE:FF", merged[0].mac)
        assertEquals(2, merged[0].services.size)
        assertEquals(LanKind.TV, merged[0].kind)
    }

    @Test
    fun `stable id is deterministic and mac shaped ids are normalized`() {
        assertEquals(
            LanRegistry.stableId("AA:BB:CC:DD:EE:FF", null, "192.168.1.11"),
            LanRegistry.stableId("aa-bb-cc-dd-ee-ff", null, "other"),
        )
        assertEquals("AA:BB:CC:DD:EE:FF", LanRegistry.macOrNull("aabbccddeeff"))
        assertEquals(null, LanRegistry.macOrNull("not-a-mac"))
        assertEquals("lan-unknown", LanRegistry.stableId(null, null, null))
    }

    @Test
    fun `registry is bounded`() {
        val many = (1..(LanRegistry.MAX_DEVICES + 5)).map { index ->
            device(id = "lan-$index", ip = "10.0.0.$index")
        }
        val merged = LanRegistry.merge(emptyList(), many, nowMillis = 3L)
        assertEquals(LanRegistry.MAX_DEVICES, merged.size)
    }

    @Test
    fun `resolved mDNS service types are normalized`() {
        org.junit.Assert.assertEquals("_androidtvremote2._tcp", LanRegistry.normalizeService("._androidtvremote2._tcp"))
        org.junit.Assert.assertEquals("_googlecast._tcp", LanRegistry.normalizeService("_googlecast._tcp.local."))
        org.junit.Assert.assertEquals("_spotify-connect._tcp", LanRegistry.normalizeService(" ._Spotify-Connect._tcp. "))
    }

    @Test
    fun `a dotted Android TV service is a TV with the android-tv rule`() {
        val kind = KindInference.infer(
            LanEvidence(name = "GoogleTV0657", services = setOf("._androidtvremote2._tcp"), txt = emptyMap(), model = null)
        )
        org.junit.Assert.assertEquals(LanKind.TV, kind)
    }
}
