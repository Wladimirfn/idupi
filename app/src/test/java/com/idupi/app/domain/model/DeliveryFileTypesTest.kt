package com.idupi.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mime -> owner-facing file type (deliveries-everything T2). */
class DeliveryFileTypesTest {

    @Test
    fun `documents`() {
        assertEquals("Documento", DeliveryFileTypes.label("application/pdf", "x.pdf"))
        assertEquals("Documento", DeliveryFileTypes.label("text/plain", "notas.txt"))
        assertEquals(
            "Documento",
            DeliveryFileTypes.label(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "carta.docx",
            ),
        )
        assertEquals("Documento", DeliveryFileTypes.label("text/csv; charset=utf-8", "datos.csv"))
    }

    @Test
    fun `images video and audio`() {
        assertEquals("Imagen", DeliveryFileTypes.label("image/jpeg", "foto.jpg"))
        assertEquals("Imagen", DeliveryFileTypes.label("IMAGE/PNG", "x.png"))
        assertEquals("Video", DeliveryFileTypes.label("video/mp4", "clip.mp4"))
        assertEquals("Audio", DeliveryFileTypes.label("audio/mpeg", "voz.mp3"))
    }

    @Test
    fun `archives`() {
        assertEquals("Archivo comprimido", DeliveryFileTypes.label("application/zip", "x.zip"))
        assertEquals(
            "Archivo comprimido",
            DeliveryFileTypes.label("application/x-7z-compressed", "x.7z"),
        )
        assertEquals(
            "Archivo comprimido",
            DeliveryFileTypes.label("application/vnd.rar", "x.rar"),
        )
    }

    @Test
    fun `unknown types are a plain file`() {
        assertEquals("Archivo", DeliveryFileTypes.label("application/octet-stream", "x.bin"))
        assertEquals("Archivo", DeliveryFileTypes.label("", "x.bin"))
        assertEquals("Archivo", DeliveryFileTypes.label(null, "x"))
    }

    @Test
    fun `a missing or generic mime falls back to the extension`() {
        assertEquals("Documento", DeliveryFileTypes.label("", "notas.pdf"))
        assertEquals("Imagen", DeliveryFileTypes.label(null, "foto.png"))
        assertEquals("Video", DeliveryFileTypes.label("application/octet-stream", "clip.mp4"))
        assertEquals("Audio", DeliveryFileTypes.label("", "voz.wav"))
        assertEquals("Archivo comprimido", DeliveryFileTypes.label("", "paquete.zip"))
    }
}
