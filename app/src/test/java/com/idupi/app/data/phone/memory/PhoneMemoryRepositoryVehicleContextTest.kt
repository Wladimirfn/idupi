package com.idupi.app.data.phone.memory

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PhoneMemoryRepositoryVehicleContextTest {

    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("phone-memory-vehicle").toFile()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun `buildPromptContext injects the current vehicle summary`() {
        val repository = PhoneMemoryRepository(
            storageFile = File(directory, "state.json"),
            vehicleContextProvider = { "Auto: Mi Celerio. Odómetro: 24.532 km." },
        )

        val context = repository.buildPromptContext("¿cuántos km tiene mi auto?")

        assertEquals("Auto: Mi Celerio. Odómetro: 24.532 km.", context.vehicleContext)
        assertTrue(context.agentContextText.contains("Contexto del vehículo"))
        assertTrue(context.agentContextText.contains("Odómetro: 24.532 km."))
    }

    @Test
    fun `blank vehicle provider adds no context`() {
        val repository = PhoneMemoryRepository(
            storageFile = File(directory, "state.json"),
            vehicleContextProvider = { "  " },
        )

        val context = repository.buildPromptContext("hola")

        assertEquals("", context.vehicleContext)
        assertFalse(context.agentContextText.contains("Contexto del vehículo"))
    }

    @Test
    fun `vehicle context is placed before personal memories`() {
        val context = PromptMemoryContext(
            conversationId = "conv-1",
            compactedSummary = "",
            recentTurns = emptyList(),
            relevantMemoriesText = "Memoria personal del dueño.",
            vehicleContext = "Auto: Mi Celerio.",
        )

        val indexVehicle = context.agentContextText.indexOf("Auto: Mi Celerio.")
        val indexMemory = context.agentContextText.indexOf("Memoria personal del dueño.")
        assertTrue(indexVehicle >= 0)
        assertTrue(indexMemory > indexVehicle)
    }
}
