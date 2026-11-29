package com.idupi.app.data.phone.guardian

import com.idupi.app.data.phone.shell.ShellMode
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.StandbyBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure guardian rules (phone-guardian T2): the level -> helper steps, the
 * persisted state codec, the OEM catalog and the helper's process text.
 */
class GuardianTest {

    // --- plan ------------------------------------------------------------

    @Test
    fun `background ignores the background only`() {
        assertEquals(
            listOf(ShellOperation.Background("com.example.app", ShellMode.IGNORE)),
            GuardianPlan.steps(entry(GuardianLevel.BACKGROUND), screenOff = false),
        )
    }

    @Test
    fun `strict adds a restricted standby bucket`() {
        assertEquals(
            listOf(
                ShellOperation.Background("com.example.app", ShellMode.IGNORE),
                ShellOperation.Standby("com.example.app", StandbyBucket.RESTRICTED),
            ),
            GuardianPlan.steps(entry(GuardianLevel.STRICT), screenOff = false),
        )
        assertEquals(
            GuardianPlan.steps(entry(GuardianLevel.STRICT), screenOff = true),
            GuardianPlan.steps(entry(GuardianLevel.STRICT), screenOff = false),
        )
    }

    @Test
    fun `stop only force-stops when the screen is off`() {
        val awake = GuardianPlan.steps(entry(GuardianLevel.STOP), screenOff = false)
        assertFalse(awake.any { it is ShellOperation.ForceStop })

        val off = GuardianPlan.steps(entry(GuardianLevel.STOP), screenOff = true)
        assertEquals(
            listOf(
                ShellOperation.Background("com.example.app", ShellMode.IGNORE),
                ShellOperation.Standby("com.example.app", StandbyBucket.RESTRICTED),
                ShellOperation.ForceStop("com.example.app"),
            ),
            off,
        )
    }

    @Test
    fun `none without an original falls back to allow and active`() {
        val restore = listOf(
            ShellOperation.Background("com.example.app", ShellMode.ALLOW),
            ShellOperation.Standby("com.example.app", StandbyBucket.ACTIVE),
        )
        assertEquals(restore, GuardianPlan.steps(entry(GuardianLevel.NONE), screenOff = false))
        assertEquals(restore, GuardianPlan.restore("com.example.app"))
    }

    @Test
    fun `none writes the recorded original back`() {
        val entry = entry(
            GuardianLevel.NONE,
            original = GuardianOriginal(
                runAnyInBackground = "ignore",
                standby = "frequent",
            ),
        )
        assertEquals(
            listOf(
                ShellOperation.Background("com.example.app", ShellMode.IGNORE),
                ShellOperation.Standby("com.example.app", StandbyBucket.FREQUENT),
            ),
            GuardianPlan.steps(entry, screenOff = false),
        )
        assertEquals(
            GuardianPlan.restore(entry),
            GuardianPlan.steps(entry, screenOff = true),
        )
    }

    @Test
    fun `original default and deny are restored literally`() {
        listOf("allow", "ignore", "default", "deny", "foreground").forEach { mode ->
            val entry = entry(
                GuardianLevel.NONE,
                original = GuardianOriginal(runAnyInBackground = mode, standby = "active"),
            )
            val background = GuardianPlan.restore(entry)
                .filterIsInstance<ShellOperation.Background>()
                .single()
            assertEquals(mode, background.mode.wire)
        }
    }

    @Test
    fun `unsettable standby buckets are left alone`() {
        listOf("exempted", "never").forEach { bucket ->
            val entry = entry(
                GuardianLevel.NONE,
                original = GuardianOriginal(
                    runAnyInBackground = "ignore",
                    standby = bucket,
                ),
            )
            assertEquals(
                listOf(ShellOperation.Background("com.example.app", ShellMode.IGNORE)),
                GuardianPlan.restore(entry),
            )
        }
    }

    @Test
    fun `a partial original restores only the known dimension`() {
        val onlyMode = entry(
            GuardianLevel.NONE,
            original = GuardianOriginal(runAnyInBackground = "deny", standby = ""),
        )
        assertEquals(
            listOf(ShellOperation.Background("com.example.app", ShellMode.DENY)),
            GuardianPlan.restore(onlyMode),
        )
        val onlyBucket = entry(
            GuardianLevel.NONE,
            original = GuardianOriginal(runAnyInBackground = "", standby = "rare"),
        )
        assertEquals(
            listOf(ShellOperation.Standby("com.example.app", StandbyBucket.RARE)),
            GuardianPlan.restore(onlyBucket),
        )
    }

    @Test
    fun `an empty original leaves the package alone`() {
        val entry = entry(GuardianLevel.NONE, original = GuardianOriginal())
        assertTrue(GuardianPlan.restore(entry).isEmpty())
    }

    @Test
    fun `levels map to their wire values`() {
        listOf("none", "background", "strict", "stop").forEach { wire ->
            assertEquals(wire, GuardianLevel.fromWire(wire)?.wire)
        }
        assertNull(GuardianLevel.fromWire("extreme"))
        assertNull(GuardianLevel.fromWire(null))
        assertEquals("owner", GuardianSource.fromWire("owner")?.wire)
        assertEquals("suggested", GuardianSource.fromWire("suggested")?.wire)
    }

    // --- codec -----------------------------------------------------------

    @Test
    fun `state round-trips through the codec`() {
        val state = GuardianState(
            enabled = true,
            entries = listOf(
                GuardianEntry(
                    packageName = "com.example.app",
                    level = GuardianLevel.STOP,
                    addedAtMillis = 12L,
                    source = GuardianSource.SUGGESTED,
                    original = GuardianOriginal(
                        runAnyInBackground = "ignore",
                        standby = "restricted",
                    ),
                )
            ),
            lastReport = GuardianReport(
                apps = 1,
                failures = 0,
                ramBeforeMb = 100,
                ramAfterMb = 140,
                atMillis = 99L,
            ),
            lastScreenOffPassAtMillis = 55L,
        )
        assertEquals(
            GuardianOriginal(runAnyInBackground = "ignore", standby = "restricted"),
            state.entries.single().original,
        )
        assertEquals(state, GuardianStateCodec.decode(GuardianStateCodec.encode(state)))
    }

    @Test
    fun `blank corrupt and hand-edited state read as the default`() {
        assertEquals(GuardianState(), GuardianStateCodec.decode(null))
        assertEquals(GuardianState(), GuardianStateCodec.decode(""))
        assertEquals(GuardianState(), GuardianStateCodec.decode("not json"))
        assertEquals(GuardianState(), GuardianStateCodec.decode("""{"enabled":"yes"}"""))
    }

    @Test
    fun `duplicate and blank entries are dropped and unknown keys ignored`() {
        val raw = """
            {
              "enabled": true,
              "unknown": 1,
              "entries": [
                {"packageName":"com.example.a","level":"strict"},
                {"packageName":"com.example.a","level":"stop"},
                {"packageName":"","level":"strict"},
                {"packageName":"com.example.b"}
              ]
            }
        """.trimIndent()
        val state = GuardianStateCodec.decode(raw)
        assertTrue(state.enabled)
        assertEquals(listOf("com.example.a", "com.example.b"), state.entries.map { it.packageName })
        assertEquals(GuardianLevel.STRICT, state.entries[0].level)
        assertEquals(GuardianLevel.STRICT, state.entries[1].level)
        assertEquals(0L, state.entries[1].addedAtMillis)
        assertEquals(GuardianSource.OWNER, state.entries[1].source)
    }

    // --- catalog ---------------------------------------------------------

    private val catalogJson = """
        {
          "samsung": [
            {"package":"com.samsung.one","label":"Samsung One","reason":"Telemetría","level":"strict"}
          ],
          "motorola": [
            {"package":"com.motorola.one","label":"Moto One","reason":"Ads","level":"background"}
          ],
          "xiaomi": [
            {"package":"com.xiaomi.one","label":"Xiaomi One","reason":"Ads","level":"stop"}
          ],
          "honor": [
            {"package":"com.hihonor.one","label":"Honor One","reason":"Ads","level":"strict"}
          ],
          "common": [
            {"package":"com.facebook.appmanager","label":"Facebook App Manager",
             "reason":"Segundo plano","level":"strict"},
            {"package":"com.example.broken","label":"","reason":"","level":"extreme"},
            {"package":"com.example.none","label":"None","reason":"","level":"none"},
            {"package":"","label":"Blank","reason":"","level":"strict"}
          ]
        }
    """.trimIndent()

    @Test
    fun `parses every oem section and skips unusable rows`() {
        val parsed = GuardianCatalog.parse(catalogJson)
        assertEquals(5, parsed.size)
        assertEquals(
            setOf("samsung", "motorola", "xiaomi", "honor", "common"),
            parsed.map { it.oem }.toSet(),
        )
        val facebook = parsed.first { it.packageName == "com.facebook.appmanager" }
        assertEquals("Facebook App Manager", facebook.label)
        assertEquals(GuardianLevel.STRICT, facebook.level)
        assertEquals(GuardianCatalog.COMMON, facebook.oem)
    }

    @Test
    fun `broken or empty catalog text yields no suggestions`() {
        assertTrue(GuardianCatalog.parse(null).isEmpty())
        assertTrue(GuardianCatalog.parse("").isEmpty())
        assertTrue(GuardianCatalog.parse("{").isEmpty())
    }

    @Test
    fun `manufacturer resolves to an oem key`() {
        assertEquals("samsung", GuardianCatalog.oemKey("samsung"))
        assertEquals("samsung", GuardianCatalog.oemKey("Samsung Electronics"))
        assertEquals("motorola", GuardianCatalog.oemKey("motorola mobility"))
        assertEquals("xiaomi", GuardianCatalog.oemKey("Xiaomi"))
        assertEquals("honor", GuardianCatalog.oemKey("HONOR"))
        assertNull(GuardianCatalog.oemKey("Google"))
        assertNull(GuardianCatalog.oemKey(""))
        assertNull(GuardianCatalog.oemKey(null))
    }

    @Test
    fun `suggestions are the oem profile plus common installed and unwatched`() {
        val catalog = GuardianCatalog.parse(catalogJson)
        val samsung = GuardianCatalog.suggestions(
            catalog = catalog,
            manufacturer = "samsung",
            installed = setOf(
                "com.samsung.one",
                "com.motorola.one",
                "com.facebook.appmanager",
                "com.example.none",
            ),
            watched = emptySet(),
        )
        assertEquals(
            listOf("com.facebook.appmanager", "com.samsung.one"),
            samsung.map { it.packageName },
        )

        val google = GuardianCatalog.suggestions(
            catalog = catalog,
            manufacturer = "Google",
            installed = setOf("com.samsung.one", "com.facebook.appmanager"),
            watched = emptySet(),
        )
        assertEquals(listOf("com.facebook.appmanager"), google.map { it.packageName })
    }

    @Test
    fun `watched packages are never suggested again`() {
        val catalog = GuardianCatalog.parse(catalogJson)
        val suggestions = GuardianCatalog.suggestions(
            catalog = catalog,
            manufacturer = "samsung",
            installed = setOf("com.samsung.one", "com.facebook.appmanager"),
            watched = setOf("com.samsung.one"),
        )
        assertEquals(listOf("com.facebook.appmanager"), suggestions.map { it.packageName })
    }

    // --- process text -----------------------------------------------------

    @Test
    fun `parses the helper process text`() {
        val text = "mem\t3120\t11898\n" +
            "com.example.one\tApp One\t420\tforeground\n" +
            "com.example.one:remote\tApp One\t80\tservice\n" +
            "broken line\n" +
            "com.example.two\tApp Two\tnot-a-number\tcached\n"
        val report = ProcessInfoReport.parse(text)
        assertEquals(3120L, report.availableMb)
        assertEquals(11898L, report.totalMb)
        assertEquals(2, report.processes.size)
        assertEquals(
            ProcessInfoLine("com.example.one", "App One", 420, "foreground"),
            report.processes[0],
        )
        assertEquals("service", report.processes[1].state)
    }

    @Test
    fun `a missing mem line leaves the ram unknown`() {
        val report = ProcessInfoReport.parse("com.example.one\tApp\t10\tcached")
        assertNull(report.availableMb)
        assertNull(report.totalMb)
        assertEquals(1, report.processes.size)
        assertEquals(0, ProcessInfoReport.parse("").processes.size)
    }

    // --- app-state text ---------------------------------------------------

    @Test
    fun `parses the helper app-state text`() {
        val report = AppStateReport.parse("runAnyInBackground\tignore\nstandby\tfrequent\n")
        assertEquals("ignore", report.runAnyInBackground)
        assertEquals("frequent", report.standby)
        assertEquals(
            GuardianOriginal(runAnyInBackground = "ignore", standby = "frequent"),
            report.original(),
        )
    }

    @Test
    fun `unknown or missing app-state lines restore only what is known`() {
        val partial = AppStateReport.parse("runAnyInBackground\tdeny\nstandby\tunknown\n")
        assertEquals("deny", partial.runAnyInBackground)
        assertNull(partial.standby)
        assertEquals(
            GuardianOriginal(runAnyInBackground = "deny", standby = ""),
            partial.original(),
        )

        val onlyBucket = AppStateReport.parse("standby\trestricted")
        assertNull(onlyBucket.runAnyInBackground)
        assertEquals("restricted", onlyBucket.standby)

        assertNull(AppStateReport.parse("runAnyInBackground\tunknown\nstandby\tunknown").original())
        assertNull(AppStateReport.parse("").original())
    }

    @Test
    fun `app-state text tolerates CRLF and stray lines`() {
        val report = AppStateReport.parse(
            "noise\r\nrunAnyInBackground\tdefault\r\nstandby\texempted\r\n"
        )
        assertEquals("default", report.runAnyInBackground)
        assertEquals("exempted", report.standby)
    }

    private fun entry(
        level: GuardianLevel,
        original: GuardianOriginal? = null,
    ) = GuardianEntry(
        packageName = "com.example.app",
        level = level,
        original = original,
    )
}
