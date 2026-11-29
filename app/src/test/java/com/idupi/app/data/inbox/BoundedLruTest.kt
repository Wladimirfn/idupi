package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Bounded LRU used by the notification content-intent cache (alert actions T2). */
class BoundedLruTest {

    @Test
    fun `a write beyond the capacity evicts the least recently used`() {
        val lru = BoundedLru<String, Int>(2)
        lru.put("a", 1)
        lru.put("b", 2)
        lru.put("c", 3)

        assertNull(lru.get("a"))
        assertEquals(2, lru.get("b"))
        assertEquals(3, lru.get("c"))
        assertEquals(2, lru.size())
    }

    @Test
    fun `a read refreshes the entry`() {
        val lru = BoundedLru<String, Int>(2)
        lru.put("a", 1)
        lru.put("b", 2)

        assertEquals(1, lru.get("a"))
        lru.put("c", 3)

        assertNull(lru.get("b"))
        assertEquals(1, lru.get("a"))
        assertEquals(3, lru.get("c"))
    }

    @Test
    fun `keys exposes a snapshot in access order`() {
        val lru = BoundedLru<String, Int>(3)
        lru.put("a", 1)
        lru.put("b", 2)
        lru.put("c", 3)
        lru.get("a")

        assertEquals(listOf("b", "c", "a"), lru.keys().toList())
    }

    @Test
    fun `remove and clear drop the cached entries`() {
        val lru = BoundedLru<String, Int>(2)
        lru.put("a", 1)
        lru.put("b", 2)

        lru.remove("a")
        assertNull(lru.get("a"))
        assertEquals(1, lru.size())

        lru.clear()
        assertEquals(0, lru.size())
    }
}
