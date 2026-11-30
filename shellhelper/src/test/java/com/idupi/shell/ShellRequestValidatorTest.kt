package com.idupi.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Helper-side allowlist (phone-shell T4). The app and the server validate the
 * same contract; this is the execution boundary that a forged provider call
 * cannot bypass.
 */
class ShellRequestValidatorTest {

    private fun valid(
        action: String,
        packageName: String? = null,
        mode: String? = null,
        topic: String? = null,
        channelId: String? = null,
        importance: Int? = null,
        packages: List<String>? = null,
        bucket: String? = null,
    ): ShellRequest {
        val result = ShellRequestValidator.validate(
            action,
            packageName,
            mode,
            topic,
            channelId,
            importance,
            packages,
            bucket,
        )
        assertTrue("expected valid for $action, got $result", result is ShellValidation.Valid)
        return (result as ShellValidation.Valid).request
    }

    private fun invalid(
        action: String?,
        packageName: String? = null,
        mode: String? = null,
        topic: String? = null,
        channelId: String? = null,
        importance: Int? = null,
        packages: List<String>? = null,
        bucket: String? = null,
    ): String {
        val result = ShellRequestValidator.validate(
            action,
            packageName,
            mode,
            topic,
            channelId,
            importance,
            packages,
            bucket,
        )
        assertTrue("expected invalid for $action, got $result", result is ShellValidation.Invalid)
        return (result as ShellValidation.Invalid).message
    }

    @Test
    fun `accepts every action with exactly its arguments`() {
        assertEquals(ShellRequest(ShellAction.TRIM_CACHES), valid("trim-caches"))
        assertEquals(
            ShellRequest(ShellAction.FORCE_STOP, packageName = "com.example.app"),
            valid("force-stop", "com.example.app"),
        )
        assertEquals(
            ShellRequest(
                ShellAction.BACKGROUND,
                packageName = "com.example.app",
                mode = ShellMode.IGNORE,
            ),
            valid("background", "com.example.app", mode = "ignore"),
        )
        assertEquals(
            ShellRequest(ShellAction.DISABLE, packageName = "com.example.app"),
            valid("disable", "com.example.app"),
        )
        assertEquals(
            ShellRequest(ShellAction.ENABLE, packageName = "com.example.app"),
            valid("enable", "com.example.app"),
        )
        assertEquals(
            ShellRequest(ShellAction.UNINSTALL, packageName = "com.example.app"),
            valid("uninstall", "com.example.app"),
        )
        assertEquals(
            ShellRequest(ShellAction.INFO, topic = ShellTopic.MEMORY),
            valid("info", topic = "memory"),
        )
    }

    @Test
    fun `rejects unknown actions`() {
        assertEquals("acción inválida", invalid("reboot"))
        assertEquals("acción inválida", invalid(null))
        assertEquals("acción inválida", invalid(""))
    }

    @Test
    fun `info requires a known topic and nothing else`() {
        assertEquals("tema inválido", invalid("info", topic = "wifi"))
        assertEquals("tema inválido", invalid("info"))
        assertEquals(
            "argumento no permitido",
            invalid("info", packageName = "com.example.app", topic = "storage"),
        )
        assertEquals("argumento no permitido", invalid("info", mode = "allow", topic = "storage"))
    }

    @Test
    fun `trim-caches takes no other argument`() {
        assertEquals("argumento no permitido", invalid("trim-caches", packageName = "com.example.app"))
        assertEquals("argumento no permitido", invalid("trim-caches", mode = "allow"))
        assertEquals("argumento no permitido", invalid("trim-caches", topic = "storage"))
    }

    @Test
    fun `package actions require a valid package`() {
        assertEquals("falta el paquete", invalid("force-stop"))
        assertEquals("falta el paquete", invalid("disable"))
        assertEquals("falta el paquete", invalid("enable"))
        assertEquals("falta el paquete", invalid("uninstall"))
        assertEquals("paquete inválido", invalid("force-stop", "whatsapp"))
        assertEquals("paquete inválido", invalid("force-stop", "com..app"))
        assertEquals("paquete inválido", invalid("force-stop", "com.2app"))
        assertEquals("paquete inválido", invalid("disable", "-com.app"))
        assertEquals("paquete inválido", invalid("disable", "com.app/x"))
        assertEquals("paquete inválido", invalid("disable", "com.app\n"))
    }

    @Test
    fun `background accepts every appops mode`() {
        assertEquals("modo inválido", invalid("background", "com.example.app"))
        assertEquals("modo inválido", invalid("background", "com.example.app", mode = "sometimes"))
        listOf("allow", "ignore", "default", "deny", "foreground").forEach { mode ->
            assertEquals(mode, valid("background", "com.example.app", mode = mode).mode?.wire)
        }
        assertEquals(
            ShellRequest(
                ShellAction.BACKGROUND,
                packageName = "com.example.app",
                mode = ShellMode.ALLOW,
            ),
            valid("background", "com.example.app", mode = "allow"),
        )
    }

    @Test
    fun `protected packages are refused for stop, background and disable`() {
        ShellRequestValidator.PROTECTED_PACKAGES.forEach { pkg ->
            assertEquals("paquete protegido", invalid("force-stop", pkg))
            assertEquals("paquete protegido", invalid("background", pkg, mode = "ignore"))
            assertEquals("paquete protegido", invalid("disable", pkg))
            assertEquals("paquete protegido", invalid("uninstall", pkg))
            // enable is the undo and stays allowed for real package ids.
            if (pkg == "android") {
                // One segment: not a valid package id even for enable.
                assertEquals("paquete inválido", invalid("enable", pkg))
            } else {
                assertEquals(pkg, valid("enable", pkg).packageName)
            }
        }
    }

    @Test
    fun `the 200 character package limit is enforced`() {
        val long = "com." + "a".repeat(200)
        assertTrue(long.length > ShellRequestValidator.MAX_PACKAGE_CHARS)
        assertEquals("paquete inválido", invalid("force-stop", long))
        val exactly = "com." + "a".repeat(196)
        assertEquals(200, exactly.length)
        assertEquals(exactly, valid("force-stop", exactly).packageName)
    }

    @Test
    fun `channels lists exactly one package`() {
        assertEquals(
            ShellRequest(ShellAction.CHANNELS, packageName = "com.whatsapp"),
            valid("channels", "com.whatsapp"),
        )
        assertEquals("falta el paquete", invalid("channels"))
        assertEquals("paquete inválido", invalid("channels", "whatsapp"))
        assertEquals("paquete inválido", invalid("channels", "com.app\n"))
        assertEquals("argumento no permitido", invalid("channels", "com.whatsapp", mode = "allow"))
        assertEquals("argumento no permitido", invalid("channels", "com.whatsapp", topic = "memory"))
        assertEquals(
            "argumento no permitido",
            invalid("channels", "com.whatsapp", channelId = "messages"),
        )
        assertEquals("argumento no permitido", invalid("channels", "com.whatsapp", importance = 2))
        // Reading is harmless: protected packages are allowed.
        assertEquals("com.android.systemui", valid("channels", "com.android.systemui").packageName)
    }

    @Test
    fun `channel-importance takes package channel and importance`() {
        assertEquals(
            ShellRequest(
                ShellAction.CHANNEL_IMPORTANCE,
                packageName = "com.whatsapp",
                channelId = "messages",
                importance = ShellRequestValidator.MIN_IMPORTANCE,
            ),
            valid("channel-importance", "com.whatsapp", channelId = "messages", importance = 1),
        )
        assertEquals(
            ShellRequest(
                ShellAction.CHANNEL_IMPORTANCE,
                packageName = "com.whatsapp",
                channelId = "messages",
                importance = ShellRequestValidator.MAX_IMPORTANCE,
            ),
            valid("channel-importance", "com.whatsapp", channelId = "messages", importance = 5),
        )
        assertEquals(
            "falta el paquete",
            invalid("channel-importance", channelId = "messages", importance = 2),
        )
        assertEquals(
            "falta el canal",
            invalid("channel-importance", "com.whatsapp", importance = 2),
        )
        assertEquals(
            "falta la importancia",
            invalid("channel-importance", "com.whatsapp", channelId = "messages"),
        )
        assertEquals(
            "argumento no permitido",
            invalid("channel-importance", "com.whatsapp", mode = "allow", channelId = "messages", importance = 2),
        )
        assertEquals(
            "argumento no permitido",
            invalid("channel-importance", "com.whatsapp", topic = "storage", channelId = "messages", importance = 2),
        )
    }

    @Test
    fun `channel-importance refuses NONE and values outside one to five`() {
        listOf(0, -1, 6, Int.MAX_VALUE, Int.MIN_VALUE).forEach { value ->
            assertEquals(
                "importancia inválida",
                invalid("channel-importance", "com.whatsapp", channelId = "messages", importance = value),
            )
        }
    }

    @Test
    fun `channel ids are 1 to 200 characters without control characters`() {
        assertEquals(
            "falta el canal",
            invalid("channel-importance", "com.whatsapp", channelId = "", importance = 2),
        )
        listOf("a\nb", "a\rb", "a\tb", "a\u0000b").forEach { id ->
            assertEquals(
                "canal inválido",
                invalid("channel-importance", "com.whatsapp", channelId = id, importance = 2),
            )
        }
        assertEquals(
            "canal inválido",
            invalid(
                "channel-importance",
                "com.whatsapp",
                channelId = "a".repeat(ShellRequestValidator.MAX_CHANNEL_ID_CHARS + 1),
                importance = 2,
            ),
        )
        val exactly = "a".repeat(ShellRequestValidator.MAX_CHANNEL_ID_CHARS)
        assertEquals(
            exactly,
            valid("channel-importance", "com.whatsapp", channelId = exactly, importance = 2).channelId,
        )
    }

    @Test
    fun `channel-importance refuses protected packages`() {
        ShellRequestValidator.PROTECTED_PACKAGES.forEach { pkg ->
            assertEquals(
                "paquete protegido",
                invalid("channel-importance", pkg, channelId = "messages", importance = 2),
            )
        }
    }

    // --- phone guardian (phone-guardian T2) ------------------------------

    @Test
    fun `info processes is a valid topic`() {
        assertEquals(
            ShellRequest(ShellAction.INFO, topic = ShellTopic.PROCESSES),
            valid("info", topic = "processes"),
        )
    }

    @Test
    fun `free-ram accepts an optional package list`() {
        assertEquals(ShellRequest(ShellAction.FREE_RAM), valid("free-ram"))
        assertEquals(
            ShellRequest(
                ShellAction.FREE_RAM,
                packages = listOf("com.example.one", "com.example.two"),
            ),
            valid("free-ram", packages = listOf("com.example.one", "com.example.two")),
        )
    }

    @Test
    fun `free-ram refuses protected invalid and oversized lists`() {
        assertEquals(
            "paquete protegido",
            invalid("free-ram", packages = listOf("com.android.systemui")),
        )
        assertEquals(
            "paquete inválido",
            invalid("free-ram", packages = listOf("not-a-package")),
        )
        val many = (1..ShellRequestValidator.MAX_FREE_RAM_PACKAGES + 1)
            .map { "com.example.app$it" }
        assertEquals("demasiados paquetes", invalid("free-ram", packages = many))
        assertEquals(
            "argumento no permitido",
            invalid("free-ram", packageName = "com.example.app"),
        )
        assertEquals("argumento no permitido", invalid("free-ram", topic = "memory"))
    }

    @Test
    fun `standby accepts every contract bucket`() {
        listOf("active", "working_set", "frequent", "rare", "restricted").forEach { bucket ->
            assertEquals(
                bucket,
                valid("standby", "com.example.app", bucket = bucket).bucket?.wire,
            )
        }
    }

    @Test
    fun `standby refuses protected targets and invalid buckets`() {
        assertEquals(
            "paquete protegido",
            invalid("standby", "com.android.phone", bucket = "active"),
        )
        assertEquals("falta el paquete", invalid("standby", bucket = "active"))
        assertEquals("bucket inválido", invalid("standby", "com.example.app"))
        assertEquals(
            "bucket inválido",
            invalid("standby", "com.example.app", bucket = "never"),
        )
        assertEquals(
            "argumento no permitido",
            invalid("standby", "com.example.app", mode = "allow", bucket = "active"),
        )
    }

    @Test
    fun `app-state reads one package`() {
        assertEquals(
            ShellRequest(ShellAction.APP_STATE, packageName = "com.example.app"),
            valid("app-state", "com.example.app"),
        )
        assertEquals("falta el paquete", invalid("app-state"))
        assertEquals("paquete inválido", invalid("app-state", "not-a-package"))
        assertEquals(
            "argumento no permitido",
            invalid("app-state", "com.example.app", mode = "allow"),
        )
        assertEquals(
            "argumento no permitido",
            invalid("app-state", "com.example.app", bucket = "active"),
        )
    }

    @Test
    fun `old actions reject the guardian extras`() {
        assertEquals(
            "argumento no permitido",
            invalid("force-stop", "com.example.app", bucket = "active"),
        )
        assertEquals(
            "argumento no permitido",
            invalid("trim-caches", packages = listOf("com.example.app")),
        )
        assertEquals(
            "argumento no permitido",
            invalid("info", topic = "memory", bucket = "active"),
        )
    }

    @Test
    fun `system-state and system-set validate fixed targets and bounded values`() {
        assertEquals(
            ShellValidation.Valid(ShellRequest(ShellAction.SYSTEM_STATE)),
            ShellRequestValidator.validate("system-state", null, null, null),
        )
        assertEquals(
            ShellValidation.Invalid("argumento no permitido"),
            ShellRequestValidator.validate("system-state", "com.whatsapp", null, null),
        )
        assertEquals(
            ShellValidation.Valid(
                ShellRequest(ShellAction.SYSTEM_SET, systemTarget = ShellSystemTarget.WIFI, systemValue = "on"),
            ),
            ShellRequestValidator.validate("system-set", null, null, null, systemTarget = "wifi", systemValue = "on"),
        )
        assertEquals(
            ShellValidation.Valid(
                ShellRequest(ShellAction.SYSTEM_SET, systemTarget = ShellSystemTarget.BRIGHTNESS, systemValue = "75"),
            ),
            ShellRequestValidator.validate("system-set", null, null, null, systemTarget = "brightness", systemValue = "75"),
        )
        assertEquals(
            ShellValidation.Valid(
                ShellRequest(ShellAction.SYSTEM_SET, systemTarget = ShellSystemTarget.BRIGHTNESS, systemValue = "auto"),
            ),
            ShellRequestValidator.validate("system-set", null, null, null, systemTarget = "brightness", systemValue = "auto"),
        )
        assertEquals(
            ShellValidation.Invalid("ajuste del sistema inválido"),
            ShellRequestValidator.validate("system-set", null, null, null, systemTarget = "reboot", systemValue = "on"),
        )
        assertEquals(
            ShellValidation.Invalid("valor del ajuste inválido"),
            ShellRequestValidator.validate("system-set", null, null, null, systemTarget = "brightness", systemValue = "150"),
        )
        assertEquals(
            ShellValidation.Invalid("valor del ajuste inválido"),
            ShellRequestValidator.validate("system-set", null, null, null, systemTarget = "wifi", systemValue = "on; rm -rf /"),
        )
        assertEquals(
            ShellValidation.Invalid("argumento no permitido"),
            ShellRequestValidator.validate("trim-caches", null, null, null, systemTarget = "wifi", systemValue = "on"),
        )
    }
}
