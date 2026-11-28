package com.idupi.app.data.phone.contacts

import org.junit.Assert.assertEquals
import org.junit.Test

/** Contract format of the `contacts` command result (agent direct actions T3). */
class ContactLinesTest {

    @Test
    fun `one line per match with name score sources and phone`() {
        val lines = ContactLines.render(
            listOf(
                ContactMatch(
                    name = "Mi Canchonini Amada 🥰❤️",
                    score = 0.9333,
                    sources = setOf(ContactMatcher.SOURCE_CONTACTS, ContactMatcher.SOURCE_CHATS),
                    phoneNumber = "+56 9 1234 5678",
                ),
                ContactMatch(
                    name = "Ana",
                    score = 1.0,
                    sources = setOf(ContactMatcher.SOURCE_CHATS),
                ),
            )
        )

        assertEquals(
            "Mi Canchonini Amada 🥰❤️\t0.93\tcontacts,chats\t1\n" +
                "Ana\t1.00\tchats\t0",
            lines,
        )
    }

    @Test
    fun `no matches is an empty result`() {
        assertEquals("", ContactLines.render(emptyList()))
    }
}
