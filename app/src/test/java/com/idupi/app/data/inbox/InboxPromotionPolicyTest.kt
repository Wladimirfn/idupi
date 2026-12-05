package com.idupi.app.data.inbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B4: deterministic promotion detection. The owner's insurer example must be
 * a promotion; a friend writing about a meeting must never be one.
 */
class InboxPromotionPolicyTest {

    private fun probe(
        text: String,
        sender: String = "Tienda",
        conversation: String = sender,
        app: String = "whatsapp",
        packageName: String = "com.whatsapp",
        isGroup: Boolean = false,
    ) = PromotionProbe(
        text = text,
        sender = sender,
        conversation = conversation,
        app = app,
        packageName = packageName,
        isGroup = isGroup,
    )

    @Test
    fun `the owner's insurer example is a promotion`() {
        assertTrue(
            InboxPromotionPolicy.isPromotion(
                probe(
                    text = "Consorcio: quedan 48 horas para contratar seguro de auto",
                    sender = "Consorcio",
                    conversation = "Consorcio",
                ),
            ),
        )
    }

    @Test
    fun `a friend writing about a meeting in a personal chat is not a promotion`() {
        assertFalse(
            InboxPromotionPolicy.isPromotion(
                probe(text = "quedan 2 horas para la junta", sender = "Ana", conversation = "Ana"),
            ),
        )
    }

    @Test
    fun `a group message is never a promotion from the deterministic detector`() {
        assertFalse(
            InboxPromotionPolicy.isPromotion(
                probe(
                    text = "aprovecha el descuento, quedan pocos cupos",
                    sender = "Vecinos",
                    conversation = "Vecinos",
                    isGroup = true,
                ),
            ),
        )
    }

    @Test
    fun `commercial vocabulary with urgency from a business sender is a promotion`() {
        for (text in listOf(
            "Últimos días: cotiza tu seguro con 20% de descuento",
            "Renueva tu seguro antes de que venza",
            "Contrata hoy y aprovecha el beneficio exclusivo",
            "Quedan 3 cupos para el taller, reserva ahora",
        )) {
            assertTrue(
                "expected a promotion: $text",
                InboxPromotionPolicy.isPromotion(
                    probe(text = text, sender = "Aseguradora", conversation = "Aseguradora"),
                ),
            )
        }
    }

    @Test
    fun `a strong offer term is enough even without urgency`() {
        assertTrue(
            InboxPromotionPolicy.isPromotion(
                probe(text = "50% dcto en toda la tienda", sender = "Tienda Oficial"),
            ),
        )
        assertTrue(
            InboxPromotionPolicy.isPromotion(
                probe(text = "Suscríbete al newsletter y recibe un cupón", sender = "Market"),
            ),
        )
    }

    @Test
    fun `plain conversational text is not a promotion`() {
        for (text in listOf(
            "Hola, ¿cómo estás?",
            "Nos vemos mañana en la oficina",
            "Te mando el archivo por correo",
            "Quedan 2 horas para la junta",
        )) {
            assertFalse(
                "expected no promotion: $text",
                InboxPromotionPolicy.isPromotion(
                    probe(text = text, sender = "Ana", conversation = "Ana"),
                ),
            )
        }
    }

    @Test
    fun `a phone number sender is treated as a business`() {
        assertFalse(
            InboxPromotionPolicy.senderLooksPersonal(
                probe(text = "hola", sender = "+56 9 1234 5678", conversation = "+56 9 1234 5678"),
            ),
        )
    }

    @Test
    fun `mail from a person with plain urgency stays personal`() {
        assertFalse(
            InboxPromotionPolicy.isPromotion(
                probe(
                    text = "quedan 2 horas para la junta",
                    sender = "Juan Pérez",
                    conversation = "Reunión",
                    app = "gmail",
                    packageName = "com.google.android.gm",
                ),
            ),
        )
    }

    @Test
    fun `mail from a no-reply business address is a promotion`() {
        assertTrue(
            InboxPromotionPolicy.isPromotion(
                probe(
                    text = "Oferta válida hasta el viernes",
                    sender = "no-reply@tienda.cl",
                    conversation = "Novedades",
                    app = "gmail",
                    packageName = "com.google.android.gm",
                ),
            ),
        )
    }

    @Test
    fun `accents and case do not hide a promotion`() {
        assertTrue(
            InboxPromotionPolicy.isPromotion(
                probe(text = "¡OFERTA! ÚLTIMOS DÍAS para renovar tu SEGURO", sender = "Seguros"),
            ),
        )
    }
}
