package com.idupi.app.data.remote

import com.idupi.app.domain.model.AppAgentBindingPartial
import com.idupi.app.domain.model.AppAgentPartial
import com.idupi.app.domain.model.AppSettingsPartial
import com.idupi.app.domain.model.AppThemeColors
import com.idupi.app.domain.model.AppThemePartial
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.toThemeSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire contract for the shared app settings (desk-phone parity P3).
 *
 * Pins two things the server depends on: the unsigned 32-bit ARGB values the
 * phone must narrow to [Int], and the PUT body shape (partial sections only,
 * never `"theme": null`, custom colours always complete).
 */
class AppSettingsWireTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val fullFrame = """
        {
          "revision": 7,
          "catalogRevision": 4,
          "theme": {
            "mode": "LIGHT",
            "preset": "EMERALD",
            "custom": {
              "accentArgb": 4284704497,
              "backgroundArgb": 4278914841,
              "cardArgb": 4279639598,
              "textArgb": 4294507260
            }
          },
          "agent": {
            "agent": "claude",
            "provider": "anthropic",
            "model": "claude-sonnet-5-5",
            "effort": "medium",
            "terminalAgentId": "claude",
            "bindings": {
              "claude": { "provider": "anthropic", "model": "claude-sonnet-5-5", "effort": "medium" },
              "opencode": { "provider": "openai", "model": "openai/gpt-5.4", "effort": "high" }
            }
          },
          "options": {
            "agents": [
              { "id": "claude", "label": "Claude Code", "turnSupported": true },
              { "id": "opencode", "label": "OpenCode", "turnSupported": false, "turnSupportedBySurface": { "phone": false, "desk": true } }
            ],
            "terminalAgents": [
              { "id": "claude", "label": "Claude Code", "available": true }
            ],
            "providers": { "claude": ["anthropic"] },
            "models": { "claude": ["claude-opus-5-5", "claude-sonnet-5-5"] },
            "agentCatalogs": {
              "opencode": {
                "id": "opencode",
                "label": "OpenCode",
                "status": "ok",
                "providers": [{ "id": "openai", "label": "OpenAI", "keyActive": true }],
                "models": [{ "id": "openai/gpt-5.4", "provider": "openai", "label": "GPT-5.4", "efforts": ["high"] }]
              }
            },
            "efforts": ["low", "medium", "high", "max"],
            "modes": ["DARK", "LIGHT", "CUSTOM"],
            "presets": ["INDIGO", "COBALT", "EMERALD", "AMBER", "CORAL"]
          }
        }
    """.trimIndent()

    @Test
    fun `a settings frame decodes the full body including unsigned ARGB`() {
        val parsed = parseAppSettingsFrame(json, SseFrame("settings", fullFrame))!!

        assertEquals(7, parsed.revision)
        assertEquals("LIGHT", parsed.theme.mode)
        assertEquals("EMERALD", parsed.theme.preset)
        // The wire value is unsigned; the phone narrows it to the Int palette.
        assertEquals(4284704497L, parsed.theme.custom.accentArgb)
        val theme = parsed.theme.toThemeSettings()
        assertEquals(ThemeMode.LIGHT, theme.mode)
        assertEquals(ThemePreset.EMERALD, theme.preset)
        assertEquals(0xFF6366F1.toInt(), theme.custom.accentArgb)
        assertEquals(0xFF0B0F19.toInt(), theme.custom.backgroundArgb)
        assertEquals(0xFF161E2E.toInt(), theme.custom.cardArgb)
        assertEquals(0xFFF8FAFC.toInt(), theme.custom.textArgb)
    }

    @Test
    fun `a settings frame carries the agent options and the compact label`() {
        val parsed = parseAppSettingsFrame(json, SseFrame("settings", fullFrame))!!

        assertTrue(parsed.options.agents.first { it.id == "claude" }.turnSupported)
        assertFalse(parsed.options.agents.first { it.id == "opencode" }.turnSupported)
        assertEquals("claude-sonnet-5-5 · medium · Claude Code", parsed.compactAgentLabel())
        assertEquals("claude", parsed.terminalAgentIdOrNull())
        assertEquals(4, parsed.catalogRevision)
        assertEquals("high", parsed.agent.bindings["opencode"]?.effort)
        assertEquals(false, parsed.options.agents.first { it.id == "opencode" }.turnSupportedBySurface?.phone)
        assertEquals("openai/gpt-5.4", parsed.options.agentCatalogs["opencode"]?.models?.single()?.id)
    }

    @Test
    fun `a binding patch serializes the selected agent and runner mirror fields`() {
        val body = appSettingsPatchJson(
            AppSettingsPartial(
                agent = AppAgentPartial(
                    provider = "anthropic",
                    model = "claude-sonnet-5-5",
                    effort = "high",
                    bindings = mapOf("claude" to AppAgentBindingPartial(effort = "high")),
                ),
            ),
        )

        assertEquals(
            Json.parseToJsonElement(
                """{"agent":{"provider":"anthropic","model":"claude-sonnet-5-5","effort":"high","bindings":{"claude":{"effort":"high"}}}}""",
            ),
            body,
        )
    }

    @Test
    fun `non-settings events and malformed payloads are ignored`() {
        assertNull(parseAppSettingsFrame(json, SseFrame("message", fullFrame)))
        assertNull(parseAppSettingsFrame(json, SseFrame("settings", "{not json")))
        assertNull(parseAppSettingsFrame(json, SseFrame(null, fullFrame)))
    }

    @Test
    fun `a theme-only patch omits every absent section`() {
        val body = appSettingsPatchJson(
            AppSettingsPartial(theme = AppThemePartial(mode = "LIGHT")),
        )

        assertEquals(
            Json.parseToJsonElement("""{"theme":{"mode":"LIGHT"}}"""),
            body,
        )
    }

    @Test
    fun `a custom colour patch always carries all four values`() {
        val colors = AppThemeColors(
            accentArgb = 0xFF6366F1L,
            backgroundArgb = 0xFF0B0F19L,
            cardArgb = 0xFF161E2EL,
            textArgb = 0xFFF8FAFCL,
        )
        val body = appSettingsPatchJson(
            AppSettingsPartial(
                theme = AppThemePartial(custom = colors),
                agent = AppAgentPartial(effort = "high"),
            ),
            baseRevision = 5,
        )

        assertEquals(
            Json.parseToJsonElement(
                """
                {
                  "theme": { "custom": {
                    "accentArgb": 4284704497,
                    "backgroundArgb": 4278914841,
                    "cardArgb": 4279639598,
                    "textArgb": 4294507260
                  } },
                  "agent": { "effort": "high" },
                  "baseRevision": 5
                }
                """.trimIndent(),
            ),
            body,
        )
    }

    @Test
    fun `baseRevision is stamped only when one is provided`() {
        val partial = AppSettingsPartial(agent = AppAgentPartial(model = "claude-opus-5-5"))
        assertEquals(
            Json.parseToJsonElement("""{"agent":{"model":"claude-opus-5-5"}}"""),
            appSettingsPatchJson(partial),
        )
        assertEquals(
            Json.parseToJsonElement(
                """{"agent":{"model":"claude-opus-5-5"},"baseRevision":12}""",
            ),
            appSettingsPatchJson(partial, baseRevision = 12),
        )
    }
}
