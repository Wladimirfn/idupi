package com.idupi.app.data.xiaomi.miio

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec download and cache: the released list resolves a model to its URN, both
 * documents are cached for weeks, and an offline phone keeps working from the
 * cache. No network in the test.
 */
class MiotSpecRepositoryTest {

    private val dir: File = Files.createTempDirectory("miot-spec-test").toFile()
    private var now = System.currentTimeMillis()
    private val urn = "urn:miot-spec-v2:device:air-purifier:0000A007:zhimi-mb5:1"
    private val listJson = """
        {"instances":[
          {"model":"zhimi.airp.mb5","version":1,"type":"$urn","ts":1527766827},
          {"model":"cuco.plug.cp1","version":1,
           "type":"urn:miot-spec-v2:device:outlet:0000A002:cuco-cp1:1","ts":1527766827}
        ]}
    """.trimIndent()
    private val instanceJson =
        """{"type":"$urn","description":"Air Purifier","services":[{"iid":2,"type":"""" +
            """urn:miot-spec-v2:service:air-purifier:00007811:zhimi-mb5:1","properties":""" +
            """[{"iid":1,"type":"urn:miot-spec-v2:property:on:00000006:zhimi-mb5:1",""" +
            """"format":"bool","access":["read","write"]}]}]}"""

    private class FakeHttp : MiotHttp {
        val requests = mutableListOf<String>()
        var instances = ""
        var instance: String? = null
        var fail = false

        override suspend fun get(url: String): String? {
            requests += url
            if (fail) return null
            return when {
                url.contains("instances?status=released") -> instances
                url.contains("/instance?type=") -> instance
                else -> null
            }
        }
    }

    private val http = FakeHttp().apply {
        instances = listJson
        instance = instanceJson
    }

    private fun repository() = MiotSpecRepository(
        cacheDir = dir,
        http = http,
        clock = { now },
    )

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    @Test
    fun `resolves a model to its urn and caches both documents`() = runTest {
        val spec = repository()
        assertEquals(urn, spec.urn("zhimi.airp.mb5"))
        val doc = requireNotNull(spec.instance("zhimi.airp.mb5"))
        assertEquals("Air Purifier", doc.description)
        assertEquals(2, http.requests.size)
        assertTrue(http.requests[0].contains("instances?status=released"))
        assertTrue(http.requests[1].contains("/instance?type=$urn"))

        val again = requireNotNull(spec.instance("zhimi.airp.mb5"))
        assertEquals("Air Purifier", again.description)
        assertEquals("the cache must serve the second call", 2, http.requests.size)
    }

    @Test
    fun `an unknown model returns null without asking for an instance`() = runTest {
        val spec = repository()
        assertNull(spec.instance("no.such.model"))
        assertEquals(1, http.requests.size)
    }

    @Test
    fun `force refetches the instance for an unknown iid`() = runTest {
        val spec = repository()
        spec.instance("zhimi.airp.mb5")
        assertEquals(2, http.requests.size)
        spec.instance("zhimi.airp.mb5", force = true)
        assertEquals(3, http.requests.size)
        assertEquals(2, http.requests.count { it.contains("/instance?type=") })
    }

    @Test
    fun `the ttl expires after weeks and refetches the list`() = runTest {
        val spec = repository()
        spec.instance("zhimi.airp.mb5")
        now += MiotSpecRepository.CACHE_TTL_MS + 60_000
        spec.instance("cuco.plug.cp1")
        assertEquals(4, http.requests.size)
    }

    @Test
    fun `offline uses the cache after the ttl`() = runTest {
        repository().instance("zhimi.airp.mb5")
        now += MiotSpecRepository.CACHE_TTL_MS * 3
        http.fail = true
        val doc = requireNotNull(repository().instance("zhimi.airp.mb5"))
        assertEquals("Air Purifier", doc.description)
    }

    @Test
    fun `offline without a cache is null`() = runTest {
        http.fail = true
        assertNull(repository().instance("zhimi.airp.mb5"))
    }

    @Test
    fun `a corrupt cache file is refetched`() = runTest {
        repository().instance("zhimi.airp.mb5")
        dir.listFiles().orEmpty().forEach { it.writeText("{not json") }
        val doc = requireNotNull(repository().instance("zhimi.airp.mb5"))
        assertEquals("Air Purifier", doc.description)
        assertTrue(http.requests.size >= 4)
    }

    @Test
    fun `the cached reader never touches the network`() = runTest {
        repository().instance("zhimi.airp.mb5")
        val before = http.requests.size
        http.fail = true
        assertNotNull(repository().cached("zhimi.airp.mb5"))
        assertEquals(before, http.requests.size)
    }
}
