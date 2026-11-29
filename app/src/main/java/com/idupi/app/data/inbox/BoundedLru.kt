package com.idupi.app.data.inbox

/**
 * Small access-ordered LRU used by the in-memory notification target cache
 * (alert actions T2). Kept generic and free of Android types so the eviction
 * rule is unit-tested; a read refreshes the entry, a write beyond the capacity
 * drops the least recently used one.
 */
internal class BoundedLru<K, V>(private val capacity: Int) {

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val entries = object : LinkedHashMap<K, V>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > capacity
    }

    @Synchronized
    fun put(key: K, value: V) {
        entries[key] = value
    }

    @Synchronized
    fun get(key: K): V? = entries[key]

    @Synchronized
    fun keys(): Set<K> = entries.keys.toSet()

    @Synchronized
    fun remove(key: K) {
        entries.remove(key)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}
