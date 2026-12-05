package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B3/B5 rule matching: VIP > conversation > app > type, normalized keys and
 * the legacy per-conversation silence data read as conversation rules.
 */
class InboxRulesTest {

    private val conversation = "whatsapp|Ana"

    private fun rules(
        silencedApps: Set<String> = emptySet(),
        silencedConversations: Set<String> = emptySet(),
        silencedTypes: Set<String> = emptySet(),
        vipApps: Set<String> = emptySet(),
        vipConversations: Set<String> = emptySet(),
        vipTypes: Set<String> = emptySet(),
    ) = InboxRuleSet(
        silencedApps = silencedApps,
        silencedConversations = silencedConversations,
        silencedTypes = silencedTypes,
        vipApps = vipApps,
        vipConversations = vipConversations,
        vipTypes = vipTypes,
    )

    private fun action(
        rules: InboxRuleSet,
        app: String = "whatsapp",
        packageName: String = "com.whatsapp",
        conversationName: String = "Ana",
        type: String = InboxNotificationType.OTHER,
    ) = InboxRulePolicy.actionFor(rules, app, packageName, conversationName, type)

    @Test
    fun `no matching rule leaves the capture to the default filter`() {
        assertNull(action(rules()))
    }

    @Test
    fun `a conversation silence matches regardless of name case and spacing`() {
        val set = rules(silencedConversations = setOf(" WhatsApp|ANA "))

        assertEquals(InboxRuleAction.SILENCE, action(set))
    }

    @Test
    fun `an app rule matches by preset id`() {
        assertEquals(
            InboxRuleAction.SILENCE,
            action(rules(silencedApps = setOf("whatsapp"))),
        )
    }

    @Test
    fun `an app rule matches by package name for apps without a preset`() {
        assertEquals(
            InboxRuleAction.SILENCE,
            action(
                rules(silencedApps = setOf("com.example.news")),
                app = "com.example.news",
                packageName = "com.example.news",
            ),
        )
    }

    @Test
    fun `a type rule applies to every app and conversation`() {
        assertEquals(
            InboxRuleAction.SILENCE,
            action(rules(silencedTypes = setOf(InboxNotificationType.PROMOTION)), type = "promotion"),
        )
    }

    @Test
    fun `VIP beats a conversation silence`() {
        val set = rules(
            silencedConversations = setOf(conversation),
            vipApps = setOf("whatsapp"),
        )

        assertEquals(InboxRuleAction.VIP, action(set))
    }

    @Test
    fun `a VIP conversation beats an app silence`() {
        val set = rules(
            silencedApps = setOf("whatsapp"),
            vipConversations = setOf(conversation),
        )

        assertEquals(InboxRuleAction.VIP, action(set))
    }

    @Test
    fun `a conversation silence beats an app silence`() {
        val set = rules(
            silencedApps = setOf("whatsapp"),
            silencedConversations = setOf(conversation),
        )

        assertEquals(InboxRuleAction.SILENCE, action(set))
        assertTrue(InboxRulePolicy.isSilenced(set, "whatsapp", "com.whatsapp", "Ana", "other"))
    }

    @Test
    fun `an app silence beats a type silence`() {
        val set = rules(
            silencedApps = setOf("whatsapp"),
            silencedTypes = setOf(InboxNotificationType.OTHER),
        )

        assertEquals(InboxRuleAction.SILENCE, action(set))
    }

    @Test
    fun `a VIP type wins when nothing more specific matches`() {
        assertEquals(
            InboxRuleAction.VIP,
            action(rules(vipTypes = setOf(InboxNotificationType.PROMOTION)), type = "promotion"),
        )
    }

    @Test
    fun `legacy silenced conversations become conversation rules`() {
        val settings = InboxSettings(silencedConversations = setOf(conversation))

        val set = InboxRuleSet.of(settings)

        assertEquals(setOf("whatsapp|ana"), set.silencedConversations)
        assertEquals(
            InboxRuleAction.SILENCE,
            InboxRulePolicy.actionFor(set, "whatsapp", "com.whatsapp", "Ana", "other"),
        )
        assertTrue(set.rules().any { it.scope == InboxRuleScope.CONVERSATION })
    }

    @Test
    fun `type classification uses promotion first then group then other`() {
        assertEquals(
            InboxNotificationType.PROMOTION,
            InboxNotificationType.of(promotion = true, isGroup = true, isMail = false),
        )
        assertEquals(
            InboxNotificationType.SOCIAL_GROUP,
            InboxNotificationType.of(promotion = false, isGroup = true, isMail = false),
        )
        assertEquals(
            InboxNotificationType.OTHER,
            InboxNotificationType.of(promotion = false, isGroup = true, isMail = true),
        )
    }

    @Test
    fun `the management list exposes both actions and every scope`() {
        val listed = rules(
            silencedApps = setOf("whatsapp"),
            silencedTypes = setOf(InboxNotificationType.PROMOTION),
            vipConversations = setOf(conversation),
        ).rules()

        assertTrue(listed.any { it.action == InboxRuleAction.SILENCE && it.scope == InboxRuleScope.APP })
        assertTrue(listed.any { it.action == InboxRuleAction.SILENCE && it.scope == InboxRuleScope.TYPE })
        assertTrue(listed.any { it.action == InboxRuleAction.VIP && it.scope == InboxRuleScope.CONVERSATION })
        // Silences render before VIP rows so the screen lists what stops alerts first.
        assertEquals(InboxRuleAction.SILENCE, listed.first().action)
    }

    @Test
    fun `an unknown stored type normalizes to other`() {
        assertEquals(InboxNotificationType.OTHER, InboxNotificationType.normalize("marketing"))
        assertEquals(InboxNotificationType.PROMOTION, InboxNotificationType.normalize(" PROMOTION "))
        assertFalse(InboxRulePolicy.isSilenced(rules(), "whatsapp", "com.whatsapp", "Ana", "other"))
    }
}
