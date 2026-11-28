package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * mDNS TXT decoding (lan-devices T1). The LG evidence is `_hap._tcp` with
 * `md=WEBOS`; Chromecast adds `fn`/`id`. Raw bytes are what NsdManager gives.
 */
class MdnsTxtTest {

    private fun bytes(value: String) = value.toByteArray(Charsets.UTF_8)

    @Test
    fun `decodes and lowercases keys`() {
        val txt = MdnsTxt.parse(
            mapOf(
                "MD" to bytes("WEBOS"),
                "fn" to bytes("TV del salón"),
                "id" to bytes("AA:BB:CC:DD:EE:FF"),
            )
        )
        assertEquals("WEBOS", txt["md"])
        assertEquals("TV del salón", txt["fn"])
        assertEquals("AA:BB:CC:DD:EE:FF", txt["id"])
    }

    @Test
    fun `blank keys and values are dropped`() {
        val txt = MdnsTxt.parse(
            mapOf(
                "" to bytes("x"),
                "empty" to ByteArray(0),
                "  " to bytes("y"),
                "ok" to bytes(" value "),
            )
        )
        assertEquals(mapOf("ok" to "value"), txt)
    }

    @Test
    fun `display name prefers friendly name and strips the service suffix`() {
        assertEquals(
            "TV del salón",
            MdnsTxt.displayName("Living Room._hap._tcp.local.", mapOf("fn" to "TV del salón")),
        )
        assertEquals(
            "LG webOS TV E533",
            MdnsTxt.displayName("LG webOS TV E533._hap._tcp.local.", emptyMap()),
        )
        assertEquals("Plain", MdnsTxt.displayName("Plain", emptyMap()))
    }

    @Test
    fun `a tv is detected from the txt record alone`() {
        val evidence = LanEvidence(
            services = setOf("_hap._tcp"),
            txt = MdnsTxt.parse(mapOf("md" to bytes("WEBOS"))),
        )
        assertEquals(LanKind.TV, KindInference.infer(evidence))
    }
}
