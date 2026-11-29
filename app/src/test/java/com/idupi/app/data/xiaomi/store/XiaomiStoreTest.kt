package com.idupi.app.data.xiaomi.store

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Store behavior on a plain in-memory blob: serialization, per-did upserts,
 * per-MAC keys, the default key fallback and the S200 legacy-key migration.
 * The Android Keystore envelope itself follows ScaleBindkeyStore and is not
 * exercised on the JVM.
 */
class XiaomiStoreTest {

    @Test
    fun `device store round trips and upserts by did`() {
        val storage = MemoryStorage()
        val store = XiaomiDeviceStore(storage)

        assertTrue(store.upsert(listOf(device("did-1", "Purifier"), device("did-2", "Scale"))))
        assertEquals(listOf("did-1", "did-2"), store.load().map { it.did })

        assertTrue(store.upsert(listOf(device("did-1", "Purifier 2"))))
        val devices = store.load()
        assertEquals(2, devices.size)
        assertEquals("Purifier 2", devices.first { it.did == "did-1" }.name)

        assertTrue(store.remove("did-2"))
        assertEquals(listOf("did-1"), store.load().map { it.did })
    }

    @Test
    fun `device store survives corrupt bytes`() {
        val storage = MemoryStorage()
        storage.bytes = "not json".toByteArray()
        val store = XiaomiDeviceStore(storage)

        assertEquals(emptyList<Any>(), store.load())
    }

    @Test
    fun `ble key store saves per mac and falls back to the default key`() {
        val storage = MemoryStorage()
        var legacyCleared = false
        val store = XiaomiBleKeyStore(
            storage = storage,
            loadLegacyKey = { null },
            clearLegacyKey = { legacyCleared = true },
        )
        val macKey = ByteArray(16) { 0x11 }
        val defaultKey = ByteArray(16) { 0x22 }

        assertTrue(store.saveForMac("AA:BB:CC:DD:EE:01", macKey))
        assertTrue(store.saveForMac(null, defaultKey))

        assertArrayEquals(macKey, store.keyForMac("aa:bb:cc:dd:ee:01"))
        assertArrayEquals(macKey, store.keyForMac("AA-BB-CC-DD-EE-01"))
        assertArrayEquals(defaultKey, store.keyForMac("AA:BB:CC:DD:EE:99"))
        assertArrayEquals(defaultKey, store.keyForMac(null))
        assertFalse(legacyCleared)
    }

    @Test
    fun `ble key store rejects malformed keys and macs`() {
        val store = XiaomiBleKeyStore(MemoryStorage(), { null }, {})
        assertFalse(store.saveForMac("AA:BB:CC:DD:EE:01", ByteArray(15)))
        assertFalse(store.saveForMac("not-a-mac", ByteArray(16)))
        assertNull(store.keyForMac("not-a-mac"))
    }

    @Test
    fun `legacy s200 key migrates to the default key and clears the old store`() {
        val legacyKey = ByteArray(16) { it.toByte() }
        val storage = MemoryStorage()
        var legacyCleared = false
        val store = XiaomiBleKeyStore(storage, { legacyKey }, { legacyCleared = true })

        val keys = store.loadAll()

        assertArrayEquals(legacyKey, keys.defaultKey)
        assertTrue(legacyCleared)
        assertArrayEquals(legacyKey, store.keyForMac(null))
    }

    @Test
    fun `legacy key is not cleared when the migration write fails`() {
        val legacyKey = ByteArray(16) { it.toByte() }
        val storage = MemoryStorage().apply { failWrite = true }
        var legacyCleared = false
        val store = XiaomiBleKeyStore(storage, { legacyKey }, { legacyCleared = true })

        assertArrayEquals(legacyKey, store.keyForMac(null))
        assertFalse(legacyCleared)
        assertNull(storage.bytes)
    }

    @Test
    fun `stored payload wins over the legacy key`() {
        val storage = MemoryStorage()
        val migratedKey = ByteArray(16) { 0x33 }
        val first = XiaomiBleKeyStore(storage, { null }, {})
        assertTrue(first.saveForMac(null, migratedKey))

        var legacyCleared = false
        val reopened = XiaomiBleKeyStore(
            storage,
            loadLegacyKey = { ByteArray(16) { 0x44 } },
            clearLegacyKey = { legacyCleared = true },
        )

        assertArrayEquals(migratedKey, reopened.keyForMac(null))
        assertFalse(legacyCleared)
    }

    @Test
    fun `removing a key or the default key persists`() {
        val storage = MemoryStorage()
        val store = XiaomiBleKeyStore(storage, { null }, {})
        val key = ByteArray(16) { 0x55 }
        assertTrue(store.saveForMac("AA:BB:CC:DD:EE:01", key))
        assertTrue(store.saveForMac(null, key))

        assertTrue(store.remove("AA:BB:CC:DD:EE:01"))
        assertTrue(store.remove(null))

        assertNull(store.keyForMac("AA:BB:CC:DD:EE:01"))
        assertNull(store.keyForMac(null))
    }

    private fun device(did: String, name: String) = XiaomiStoredDevice(
        did = did,
        name = name,
        model = "model-$did",
        mac = "AA:BB:CC:DD:EE:01",
        ip = "192.168.1.10",
        token = "00112233445566778899aabbccddee01",
        home = "Casa",
        room = null,
    )

    private class MemoryStorage : XiaomiBlobStorage {
        var bytes: ByteArray? = null
        var failWrite = false

        override fun read(): ByteArray? = bytes

        override fun write(bytes: ByteArray): Boolean {
            if (failWrite) return false
            this.bytes = bytes
            return true
        }

        override fun clear() {
            bytes = null
        }
    }
}
