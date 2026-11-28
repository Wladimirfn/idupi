package com.idupi.app.data.phone.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dictation-tolerant contact matching (agent direct actions T3). The two real
 * mangled utterances must resolve to the only close contact; two close contacts
 * must stay ambiguous so nothing is ever sent to the wrong person.
 */
class ContactMatcherTest {

    private val canchonini = ContactCandidate(
        name = "Mi Canchonini Amada 🥰❤️",
        sources = setOf(ContactMatcher.SOURCE_CONTACTS),
        phoneNumber = "+56 9 1234 5678",
    )

    @Test
    fun `the two real dictation variants resolve to the only close name`() {
        val byAccent = ContactMatcher.resolve("mi cachonín amada", listOf(canchonini))
        val bySttError = ContactMatcher.resolve("mi cachonin llamada", listOf(canchonini))

        assertNotNull("mi cachonín amada", byAccent.match)
        assertNotNull("mi cachonin llamada", bySttError.match)
        assertEquals(canchonini.name, byAccent.match?.name)
        assertEquals(canchonini.name, bySttError.match?.name)
        assertTrue(byAccent.match!!.score >= ContactMatcher.RESOLVE_THRESHOLD)
        assertTrue(bySttError.match!!.score >= ContactMatcher.RESOLVE_THRESHOLD)
    }

    @Test
    fun `case accents and emoji do not change the name`() {
        val noisy = ContactCandidate(
            name = "MI CANCHONINI AMADA 🥰❤️",
            sources = setOf(ContactMatcher.SOURCE_CONTACTS),
        )

        assertEquals(
            ContactMatcher.normalize("Mi Canchonini Amada"),
            ContactMatcher.normalize(noisy.name),
        )
        assertNotNull(ContactMatcher.resolve("Mi Cachonín Amada", listOf(noisy)).match)
    }

    @Test
    fun `prefix and containment score close to an exact token`() {
        assertEquals(
            canchonini.name,
            ContactMatcher.resolve("mi canchon amada", listOf(canchonini)).match?.name,
        )
        assertEquals(
            canchonini.name,
            ContactMatcher.resolve("mi cachonin llamada", listOf(canchonini)).match?.name,
        )
    }

    @Test
    fun `two close names are ambiguous and resolve nothing`() {
        val twin = ContactCandidate(
            name = "Mi Canchonini Amado",
            sources = setOf(ContactMatcher.SOURCE_CONTACTS),
        )

        val resolution = ContactMatcher.resolve("mi canchonini amada", listOf(canchonini, twin))

        assertNull(resolution.match)
        assertTrue(resolution.ambiguous)
        assertEquals(2, resolution.candidates.size)
        assertTrue(resolution.candidates[0].score - resolution.candidates[1].score < 0.15)
    }

    @Test
    fun `a single strong hit with a far second resolves`() {
        val far = ContactCandidate("Pedro Soto", sources = setOf(ContactMatcher.SOURCE_CONTACTS))

        val resolution = ContactMatcher.resolve("mi canchonin amada", listOf(canchonini, far))

        assertEquals(canchonini.name, resolution.match?.name)
        assertFalse(resolution.ambiguous)
    }

    @Test
    fun `no overlap is not found`() {
        val resolution = ContactMatcher.resolve("zzzz", listOf(canchonini))

        assertNull(resolution.match)
        assertFalse(resolution.ambiguous)
        assertTrue(resolution.candidates.isEmpty())
    }

    @Test
    fun `the same name from contacts and chats merges sources and keeps the phone`() {
        val chat = ContactCandidate(name = canchonini.name, sources = setOf(ContactMatcher.SOURCE_CHATS))
        val contact = canchonini.copy(sources = setOf(ContactMatcher.SOURCE_CONTACTS))

        val resolution = ContactMatcher.resolve("mi cachonin amada", listOf(chat, contact))
        val match = resolution.match ?: error("expected a match")

        assertEquals(setOf("contacts", "chats"), match.sources)
        assertTrue(match.hasPhone)
        assertEquals("+56 9 1234 5678", match.phoneNumber)
    }

    @Test
    fun `rank keeps the best first and drops names with no overlap`() {
        val ranked = ContactMatcher.rank(
            "ana",
            listOf(
                ContactCandidate("Ana María", setOf(ContactMatcher.SOURCE_CHATS)),
                ContactCandidate("Pedro", setOf(ContactMatcher.SOURCE_CHATS)),
                ContactCandidate("Ana", setOf(ContactMatcher.SOURCE_CONTACTS)),
            ),
        )

        assertEquals(listOf("Ana", "Ana María"), ranked.map { it.name })
        assertEquals(1.0, ranked.first().score, 0.0001)
    }

    @Test
    fun `matching is case accent and emoji insensitive`() {
        assertEquals("cachonin", ContactMatcher.normalize("CACHONÍN"))
        assertEquals("mi canchonini amada", ContactMatcher.normalize("Mi Canchonini Amada 🥰❤️"))
        assertEquals(emptyList<String>(), ContactMatcher.tokens("🥰❤️"))
    }
}
