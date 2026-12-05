package com.idupi.app.data.phone.control

import com.idupi.app.data.phone.guardian.GuardianLevel
import com.idupi.app.data.phone.shell.PackageNames
import com.idupi.app.data.phone.shell.ShellCommandRules
import com.idupi.app.data.phone.shell.ShellMode
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.ShellTopic
import com.idupi.app.data.phone.shell.StandbyBucket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

sealed interface CommandParseResult {
    data class Valid(val command: PhoneCommand) : CommandParseResult

    /**
     * The command could not be turned into a [PhoneCommand]. [commandId] is
     * present whenever the wire id was readable, so the poller can still post a
     * failure and the PC does not wait 30 s for nothing.
     */
    data class Invalid(
        val commandId: String?,
        val type: String?,
        val error: String,
    ) : CommandParseResult
}

/**
 * Parses and validates one command JSON object (phone-agent T3).
 *
 * Validation mirrors the server (`idupi-server/lib/phone-store.mjs`,
 * `normalizeCommandArgs`) so the phone rejects exactly what the server would:
 * unknown types, unknown argument keys, wrong target combinations, non-string
 * text, out-of-range coordinates and waits. Extra top-level fields are ignored
 * because the server adds state/timestamps around the same object.
 */
object CommandParser {

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String): CommandParseResult {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return CommandParseResult.Invalid(null, null, "comando inválido")

        val id = root.string("id")?.takeIf { it.isNotBlank() }
        val type = root.string("type")
        if (id == null) return CommandParseResult.Invalid(null, type, "falta el id del comando")

        val argsElement = root["args"]
        if (argsElement != null && argsElement !is JsonObject) {
            return CommandParseResult.Invalid(id, type, "args inválidos")
        }
        val args = argsElement as? JsonObject ?: JsonObject(emptyMap())
        val expiresAt = root.string("expiresAt")?.takeIf { it.isNotBlank() }
        // The server adds the approval both inside args and at the top level.
        // These are hints for the executor; the local ledger is the authority.
        val approval = approvalOf(root, args)

        return when (type) {
            "screen" -> {
                unknownArg(args, emptySet())?.let { return invalid(id, type, it) }
                CommandParseResult.Valid(PhoneCommand.Screen(id, expiresAt))
            }
            "status" -> {
                unknownArg(args, emptySet())?.let { return invalid(id, type, it) }
                CommandParseResult.Valid(PhoneCommand.ReportStatus(id, expiresAt))
            }
            "tap" -> target("tap", args, id, expiresAt, approval) { target ->
                PhoneCommand.Tap(id, expiresAt, target, approval)
            }
            "long_press" ->
                target("long_press", args, id, expiresAt, approval) { target ->
                    PhoneCommand.LongPress(id, expiresAt, target, approval)
                }
            "type" -> {
                unknownArg(args, setOf("text", "submit") + APPROVAL_ARG_KEYS)
                    ?.let { return invalid(id, type, it) }
                val text = args.string("text")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "text inválido")
                if (text.length > MAX_TEXT_CHARS) return invalid(id, type, "text demasiado largo")
                val submitPrimitive = args["submit"]
                if (submitPrimitive != null && !submitPrimitive.isBoolean()) {
                    return invalid(id, type, "submit inválido")
                }
                val submit = (submitPrimitive as? JsonPrimitive)?.content == "true"
                CommandParseResult.Valid(
                    PhoneCommand.TypeText(id, expiresAt, text, submit, approval)
                )
            }
            "scroll" -> {
                unknownArg(args, setOf("direction"))?.let { return invalid(id, type, it) }
                val direction = when (args.string("direction")) {
                    "up" -> ScrollDirection.UP
                    "down" -> ScrollDirection.DOWN
                    "left" -> ScrollDirection.LEFT
                    "right" -> ScrollDirection.RIGHT
                    else -> return invalid(id, type, "dirección inválida")
                }
                CommandParseResult.Valid(PhoneCommand.Scroll(id, expiresAt, direction))
            }
            "reply" -> {
                unknownArg(args, setOf("conversationKey", "text", "alertId") + APPROVAL_ARG_KEYS)
                    ?.let { return invalid(id, type, it) }
                val conversationKey = args.string("conversationKey")?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return invalid(id, type, "falta conversationKey")
                if (conversationKey.length > MAX_CONVERSATION_KEY_CHARS) {
                    return invalid(id, type, "conversationKey demasiado larga")
                }
                val text = args.string("text")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "text inválido")
                if (text.length > MAX_TEXT_CHARS) {
                    return invalid(id, type, "text demasiado largo")
                }
                val alertId = args.string("alertId")?.trim()?.takeIf { it.isNotEmpty() }
                if (alertId != null && alertId.length > MAX_ALERT_ID_CHARS) {
                    return invalid(id, type, "alertId demasiado largo")
                }
                CommandParseResult.Valid(
                    PhoneCommand.Reply(id, expiresAt, conversationKey, text, alertId, approval)
                )
            }
            "message" -> {
                // agent direct actions T3: fixed app set, one recipient and one
                // text; the phone resolves the name and picks the path.
                unknownArg(args, setOf("app", "to", "text") + APPROVAL_ARG_KEYS)
                    ?.let { return invalid(id, type, it) }
                val app = args.string("app")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "falta la app")
                if (app !in MESSAGE_APPS) return invalid(id, type, "app inválida")
                val to = args.string("to")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return invalid(id, type, "falta el destinatario")
                if (to.length > MAX_RECIPIENT_CHARS) {
                    return invalid(id, type, "destinatario demasiado largo")
                }
                val text = args.string("text")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return invalid(id, type, "text inválido")
                if (text.length > MAX_TEXT_CHARS) {
                    return invalid(id, type, "text demasiado largo")
                }
                CommandParseResult.Valid(
                    PhoneCommand.Message(
                        id = id,
                        expiresAt = expiresAt,
                        app = app,
                        to = to,
                        text = text,
                        approval = approval,
                    )
                )
            }
            "contacts" -> {
                // Read-only: no approval hints are accepted.
                unknownArg(args, setOf("query", "limit"))
                    ?.let { return invalid(id, type, it) }
                val query = args.string("query")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return invalid(id, type, "falta la búsqueda")
                if (query.length > MAX_RECIPIENT_CHARS) {
                    return invalid(id, type, "búsqueda demasiado larga")
                }
                val limit = when (val raw = args["limit"]) {
                    null -> DEFAULT_CONTACTS_LIMIT
                    else -> args.int("limit")
                        ?: return invalid(id, type, "limit inválido")
                }
                if (limit !in 1..MAX_CONTACTS_LIMIT) {
                    return invalid(id, type, "limit inválido")
                }
                CommandParseResult.Valid(
                    PhoneCommand.Contacts(
                        id = id,
                        expiresAt = expiresAt,
                        query = query,
                        limit = limit,
                    )
                )
            }
            "open-alert" -> {
                unknownArg(args, setOf("conversationKey", "alertId"))
                    ?.let { return invalid(id, type, it) }
                val conversationKey = args.string("conversationKey")?.trim()
                    ?.takeIf { it.isNotEmpty() }
                val alertId = args.string("alertId")?.trim()?.takeIf { it.isNotEmpty() }
                if (conversationKey == null && alertId == null) {
                    return invalid(id, type, "falta conversationKey o alertId")
                }
                if (conversationKey != null && conversationKey.length > MAX_CONVERSATION_KEY_CHARS) {
                    return invalid(id, type, "conversationKey demasiado larga")
                }
                if (alertId != null && alertId.length > MAX_ALERT_ID_CHARS) {
                    return invalid(id, type, "alertId demasiado largo")
                }
                CommandParseResult.Valid(
                    PhoneCommand.OpenAlert(id, expiresAt, conversationKey, alertId)
                )
            }
            "global" -> {
                unknownArg(args, setOf("action"))?.let { return invalid(id, type, it) }
                val action = when (args.string("action")) {
                    "back" -> GlobalAction.BACK
                    "home" -> GlobalAction.HOME
                    "recents" -> GlobalAction.RECENTS
                    "notifications" -> GlobalAction.NOTIFICATIONS
                    "quick_settings" -> GlobalAction.QUICK_SETTINGS
                    else -> return invalid(id, type, "acción inválida")
                }
                CommandParseResult.Valid(PhoneCommand.Global(id, expiresAt, action))
            }
            "open" -> {
                unknownArg(args, setOf("app"))?.let { return invalid(id, type, it) }
                val app = args.string("app")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "app inválida")
                if (app.length > MAX_APP_CHARS) return invalid(id, type, "app demasiado larga")
                CommandParseResult.Valid(PhoneCommand.OpenApp(id, expiresAt, app))
            }
            "settings" -> {
                // phone-dashboard T7: fixed allowlist, never a free-form intent.
                unknownArg(args, setOf("screen", "package"))
                    ?.let { return invalid(id, type, it) }
                val screen = SettingsScreen.fromWire(args.string("screen"))
                    ?: return invalid(id, type, "screen inválido")
                if (screen != SettingsScreen.APP) {
                    // Only the app screen takes a package; anything else with
                    // one is extra input from the PC.
                    if (args["package"] != null) {
                        return invalid(id, type, "package no se permite con esta pantalla")
                    }
                    return CommandParseResult.Valid(
                        PhoneCommand.Settings(id, expiresAt, screen)
                    )
                }
                val packageName = args.string("package")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "package inválido")
                if (!isValidPackageName(packageName)) {
                    return invalid(id, type, "package inválido")
                }
                if (packageName.length > MAX_APP_CHARS) {
                    return invalid(id, type, "package demasiado largo")
                }
                return CommandParseResult.Valid(
                    PhoneCommand.Settings(id, expiresAt, screen, packageName)
                )
            }
            "shell" -> shellCommand(id, expiresAt, args, approval)
            "system" -> systemCommand(id, expiresAt, args, approval)
            "guardian" -> {
                // phone-guardian T2: the app owns the watch list and the pass.
                unknownArg(args, setOf("action", "package", "level") + APPROVAL_ARG_KEYS)
                    ?.let { return invalid(id, type, it) }
                val action = args.string("action")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "falta la acción")
                val packageName = args.string("package")?.takeIf { it.isNotBlank() }
                val rawLevel = args.string("level")?.takeIf { it.isNotBlank() }
                val level = rawLevel?.let(GuardianLevel::fromWire)
                return when (action) {
                    "list", "run" -> {
                        if (packageName != null || rawLevel != null) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Guardian(
                                id,
                                expiresAt,
                                action,
                                approval = approval,
                            )
                        )
                    }
                    "add" -> {
                        val pkg = packageName
                            ?: return invalid(id, type, "falta el paquete")
                        if (!isValidPackageName(pkg) || pkg.length > MAX_APP_CHARS) {
                            return invalid(id, type, "paquete inválido")
                        }
                        val requestedLevel = level
                            ?: return invalid(id, type, "nivel inválido")
                        CommandParseResult.Valid(
                            PhoneCommand.Guardian(
                                id,
                                expiresAt,
                                action = "add",
                                packageName = pkg,
                                level = requestedLevel.wire,
                                approval = approval,
                            )
                        )
                    }
                    "remove" -> {
                        val pkg = packageName
                            ?: return invalid(id, type, "falta el paquete")
                        if (!isValidPackageName(pkg) || pkg.length > MAX_APP_CHARS) {
                            return invalid(id, type, "paquete inválido")
                        }
                        if (rawLevel != null) return invalid(id, type, "argumento no permitido")
                        CommandParseResult.Valid(
                            PhoneCommand.Guardian(
                                id,
                                expiresAt,
                                action = "remove",
                                packageName = pkg,
                                approval = approval,
                            )
                        )
                    }
                    else -> invalid(id, type, "acción inválida")
                }
            }
            "devices" -> {
                // lan-devices T1: the phone owns discovery, the registry and the
                // drivers. `id` is the stable id or a fuzzy device name.
                unknownArg(
                    args,
                    setOf(
                        "action", "id", "pin", "do", "room", "nickname",
                        "op", "key", "host", "port", "code", "cmd", "sensor",
                    ) + APPROVAL_ARG_KEYS,
                )?.let { return invalid(id, type, it) }
                val action = args.string("action")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "falta la acción")
                val deviceId = args.string("id")?.trim()?.takeIf { it.isNotEmpty() }
                val pin = args.string("pin")?.trim()?.takeIf { it.isNotEmpty() }
                val doElement = args["do"]
                val room = args.string("room")?.trim()?.takeIf { it.isNotEmpty() }
                val nickname = args.string("nickname")?.trim()?.takeIf { it.isNotEmpty() }
                val op = args.string("op")?.trim()?.takeIf { it.isNotEmpty() }
                val careKey = args.string("key")?.trim()?.takeIf { it.isNotEmpty() }
                val host = args.string("host")?.trim()?.takeIf { it.isNotEmpty() }
                val port = args.int("port") ?: args.string("port")?.toIntOrNull()
                val code = args.string("code")?.trim()?.takeIf { it.isNotEmpty() }
                val cmd = args.string("cmd")?.trim()?.takeIf { it.isNotEmpty() }
                val sensor = args.string("sensor")?.trim()?.takeIf { it.isNotEmpty() }
                if (sensor != null && !SENSOR_PATTERN.matches(sensor)) {
                    return invalid(id, type, "sensor inválido")
                }
                if (action != "get" && sensor != null) {
                    return invalid(id, type, "argumento no permitido")
                }
                val careAction = action in setOf(
                    "care", "explain", "apply", "revert",
                    "adb-pair", "adb-connect", "adb-shell",
                )
                val careExtra = op != null || careKey != null || host != null ||
                    port != null || code != null || cmd != null
                if (!careAction && careExtra) {
                    return invalid(id, type, "argumento no permitido")
                }
                when (action) {
                    "care" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        val careOp = op ?: return invalid(id, type, "falta la operación")
                        if (careOp !in setOf("options", "info", "updates", "optimize")) {
                            return invalid(id, type, "operación inválida")
                        }
                        if (careKey != null || host != null || port != null ||
                            code != null || cmd != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        if (pin != null || doElement != null || room != null ||
                            nickname != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                op = careOp,
                                approval = approval,
                            )
                        )
                    }
                    "explain", "apply", "revert" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        val key = careKey ?: return invalid(id, type, "falta la clave")
                        if (!CARE_KEY_PATTERN.matches(key)) {
                            return invalid(id, type, "clave inválida")
                        }
                        if (op != null || host != null || port != null ||
                            code != null || cmd != null || pin != null ||
                            doElement != null || room != null || nickname != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                careKey = key,
                                approval = approval,
                            )
                        )
                    }
                    "adb-pair" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        val pairPort = port ?: return invalid(id, type, "falta el puerto")
                        if (pairPort !in 1..65535) {
                            return invalid(id, type, "puerto inválido")
                        }
                        val pairingCode = code ?: return invalid(id, type, "falta el código")
                        if (!ADB_CODE_PATTERN.matches(pairingCode)) {
                            return invalid(id, type, "código inválido")
                        }
                        if (host != null &&
                            (host.length > MAX_ADB_HOST_CHARS || host.any { it.isISOControl() })
                        ) {
                            return invalid(id, type, "host inválido")
                        }
                        if (op != null || careKey != null || cmd != null || pin != null ||
                            doElement != null || room != null || nickname != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                host = host,
                                port = pairPort,
                                code = pairingCode,
                                approval = approval,
                            )
                        )
                    }
                    "adb-connect" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        if (port != null && port !in 1..65535) {
                            return invalid(id, type, "puerto inválido")
                        }
                        if (op != null || careKey != null || host != null || code != null ||
                            cmd != null || pin != null || doElement != null ||
                            room != null || nickname != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                port = port,
                                approval = approval,
                            )
                        )
                    }
                    "adb-shell" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        val command = cmd ?: return invalid(id, type, "falta el comando")
                        if (command.length > MAX_ADB_CMD_CHARS) {
                            return invalid(id, type, "comando demasiado largo")
                        }
                        if (op != null || careKey != null || host != null || port != null ||
                            code != null || pin != null || doElement != null ||
                            room != null || nickname != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                cmd = command,
                                approval = approval,
                            )
                        )
                    }
                    "get" -> {
                        // Xiaomi sensors (T2): one device and an optional sensor key.
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        if (target.length > MAX_DEVICE_ID_CHARS) {
                            return invalid(id, type, "id demasiado largo")
                        }
                        if (pin != null || doElement != null || room != null ||
                            nickname != null || op != null || careKey != null ||
                            host != null || port != null || code != null || cmd != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                sensor = sensor,
                                approval = approval,
                            )
                        )
                    }
                    "list", "scan" -> {
                        if (deviceId != null || pin != null || doElement != null ||
                            room != null || nickname != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(id, expiresAt, action, approval = approval)
                        )
                    }
                    "set" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        if (target.length > MAX_DEVICE_ID_CHARS) {
                            return invalid(id, type, "id demasiado largo")
                        }
                        if (pin != null || doElement != null) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        if (room == null && nickname == null) {
                            return invalid(id, type, "falta la habitación o el apodo")
                        }
                        if (room != null && !isValidDeviceLabel(room)) {
                            return invalid(id, type, "habitación inválida")
                        }
                        if (nickname != null && !isValidDeviceLabel(nickname)) {
                            return invalid(id, type, "apodo inválido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                room = room,
                                nickname = nickname,
                                approval = approval,
                            )
                        )
                    }
                    "pair" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        if (target.length > MAX_DEVICE_ID_CHARS) {
                            return invalid(id, type, "id demasiado largo")
                        }
                        if (pin != null || doElement != null || room != null || nickname != null) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                approval = approval,
                            )
                        )
                    }
                    "pin" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        if (target.length > MAX_DEVICE_ID_CHARS) {
                            return invalid(id, type, "id demasiado largo")
                        }
                        val code = pin ?: return invalid(id, type, "falta el PIN")
                        if (!PIN_PATTERN.matches(code)) return invalid(id, type, "PIN inválido")
                        if (doElement != null || room != null || nickname != null) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                pin = code,
                                approval = approval,
                            )
                        )
                    }
                    "do" -> {
                        val target = deviceId ?: return invalid(id, type, "falta el id")
                        if (target.length > MAX_DEVICE_ID_CHARS) {
                            return invalid(id, type, "id demasiado largo")
                        }
                        if (pin != null || room != null || nickname != null) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        val doObject = doElement as? JsonObject
                            ?: return invalid(id, type, "do inválido")
                        doObject.keys.firstOrNull { it !in setOf("action", "value") }
                            ?.let { return invalid(id, type, "do: argumento desconocido: $it") }
                        val doAction = doObject.string("action")?.takeIf { it.isNotBlank() }
                            ?: return invalid(id, type, "do: falta la acción")
                        if (doAction.length > MAX_DO_ACTION_CHARS) {
                            return invalid(id, type, "do: acción demasiado larga")
                        }
                        val doValue = when (val raw = doObject["value"]) {
                            null -> null
                            is JsonPrimitive -> when {
                                raw.isString -> raw.content
                                raw.content.toDoubleOrNull() != null -> raw.content
                                else -> return invalid(id, type, "do: valor inválido")
                            }
                            else -> return invalid(id, type, "do: valor inválido")
                        }
                        if (doValue != null && doValue.length > MAX_DO_VALUE_CHARS) {
                            return invalid(id, type, "do: valor demasiado largo")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Devices(
                                id,
                                expiresAt,
                                action,
                                deviceId = target,
                                doAction = doAction,
                                doValue = doValue,
                                approval = approval,
                            )
                        )
                    }
                    else -> invalid(id, type, "acción inválida")
                }
            }
            "media" -> {
                // Presentations F1: list reads the phone's images and pull
                // uploads the chosen ids. Mirrors phone-store.mjs.
                unknownArg(args, setOf("action", "app", "since", "limit", "ids"))
                    ?.let { return invalid(id, type, it) }
                val action = args.string("action")?.takeIf { it.isNotBlank() }
                    ?: return invalid(id, type, "falta la acción")
                when (action) {
                    "list" -> {
                        val app = args.string("app")?.takeIf { it.isNotBlank() } ?: "all"
                        if (app !in MEDIA_APPS) return invalid(id, type, "app inválida")
                        val since = if (args["since"] == null) {
                            null
                        } else {
                            args.int("since") ?: return invalid(id, type, "since inválido")
                        }
                        if (since != null && since !in 1..MAX_MEDIA_SINCE_MINUTES) {
                            return invalid(id, type, "since inválido")
                        }
                        val limit = if (args["limit"] == null) {
                            DEFAULT_MEDIA_LIMIT
                        } else {
                            args.int("limit") ?: return invalid(id, type, "limit inválido")
                        }
                        if (limit !in 1..MAX_MEDIA_LIMIT) {
                            return invalid(id, type, "limit inválido")
                        }
                        if (args["ids"] != null) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Media(
                                id = id,
                                expiresAt = expiresAt,
                                action = "list",
                                app = app,
                                sinceMinutes = since,
                                limit = limit,
                            )
                        )
                    }
                    "pull" -> {
                        if (args["app"] != null || args["since"] != null ||
                            args["limit"] != null
                        ) {
                            return invalid(id, type, "argumento no permitido")
                        }
                        val rawIds = args["ids"] as? JsonArray
                            ?: return invalid(id, type, "ids inválidos")
                        if (rawIds.size !in 1..MAX_MEDIA_PULL_IDS) {
                            return invalid(
                                id,
                                type,
                                "ids debe tener entre 1 y $MAX_MEDIA_PULL_IDS",
                            )
                        }
                        val ids = mutableListOf<String>()
                        for (element in rawIds) {
                            val primitive = element as? JsonPrimitive
                                ?: return invalid(id, type, "ids inválidos")
                            if (!primitive.isString) {
                                return invalid(id, type, "ids inválidos")
                            }
                            val value = primitive.content
                            if (!MEDIA_ID_PATTERN.matches(value)) {
                                return invalid(id, type, "ids inválidos")
                            }
                            if (!ids.contains(value)) ids += value
                        }
                        CommandParseResult.Valid(
                            PhoneCommand.Media(
                                id = id,
                                expiresAt = expiresAt,
                                action = "pull",
                                ids = ids,
                            )
                        )
                    }
                    else -> invalid(id, type, "acción inválida")
                }
            }
            "wait" -> {
                unknownArg(args, setOf("ms"))?.let { return invalid(id, type, it) }
                val millis = args.int("ms")?.takeIf { it in 0..MAX_WAIT_MS }
                    ?: return invalid(id, type, "ms inválido")
                CommandParseResult.Valid(PhoneCommand.Wait(id, expiresAt, millis))
            }            null -> invalid(id, type, "falta el tipo de comando")
            else -> invalid(id, type, "tipo desconocido")
        }
    }

    private fun systemCommand(
        id: String,
        expiresAt: String?,
        args: JsonObject,
        approval: CommandApproval?,
    ): CommandParseResult {
        unknownArg(args, setOf("action", "value", "stream", "label") + APPROVAL_ARG_KEYS)
            ?.let { return invalid(id, "system", it) }
        val actionWire = args.string("action")?.takeIf { it.isNotBlank() }
            ?: return invalid(id, "system", "falta la acción")
        val action = SystemAction.fromWire(actionWire)
            ?: return invalid(id, "system", "acción del sistema inválida")
        val value = args.string("value")?.takeIf { it.isNotBlank() }
        val stream = args.string("stream")?.takeIf { it.isNotBlank() }
        val label = args.string("label")?.takeIf { it.isNotBlank() }
        PhoneSystemRules.validate(action, value, stream, label)
            ?.let { return invalid(id, "system", it) }
        return CommandParseResult.Valid(
            PhoneCommand.SystemControl(
                id = id,
                expiresAt = expiresAt,
                action = action,
                value = value,
                stream = stream,
                label = label,
                approval = approval,
            )
        )
    }

    /**
     * Typed `shell` command (phone-shell T4/T4b contract).
     *
     * Single actions take exactly their arguments. `scan` runs in the app and
     * takes none. `batch` takes 1-30 steps, each one a single non-free action
     * with its normal arguments; info/scan/batch inside a plan and duplicate
     * steps are refused. Unknown keys/actions and irrelevant arguments are
     * rejected, never guessed.
     */
    private fun shellCommand(
        id: String,
        expiresAt: String?,
        args: JsonObject,
        approval: CommandApproval?,
    ): CommandParseResult {
        val action = args.string("action")?.takeIf { it.isNotBlank() }
            ?: return invalid(id, "shell", "falta la acción")
        if (action == "batch") return batchCommand(id, expiresAt, args, approval)
        if (action == "scan") {
            unknownArg(args, setOf("action") + APPROVAL_ARG_KEYS)
                ?.let { return invalid(id, "shell", it) }
            return CommandParseResult.Valid(
                PhoneCommand.Shell(id, expiresAt, ShellOperation.Scan, approval)
            )
        }

        unknownArg(args, SHELL_ARG_KEYS)?.let { return invalid(id, "shell", it) }
        val packageName = args.string("package")?.takeIf { it.isNotBlank() }
        val mode = args.string("mode")?.takeIf { it.isNotBlank() }
        val topic = args.string("topic")?.takeIf { it.isNotBlank() }
        val bucket = args.string("bucket")?.takeIf { it.isNotBlank() }
        val rawPackages = args["packages"]
        val packages = if (rawPackages == null) {
            null
        } else {
            stringList(rawPackages)
                ?: return invalid(id, "shell", "packages inválidos")
        }
        return when (
            val parsed = parseShellStep(action, packageName, mode, topic, packages, bucket)
        ) {
            is ShellStepParse.Ok -> CommandParseResult.Valid(
                PhoneCommand.Shell(id, expiresAt, parsed.operation, approval)
            )
            is ShellStepParse.Error -> invalid(id, "shell", parsed.message)
        }
    }

    private fun batchCommand(
        id: String,
        expiresAt: String?,
        args: JsonObject,
        approval: CommandApproval?,
    ): CommandParseResult {
        unknownArg(args, setOf("action", "steps") + APPROVAL_ARG_KEYS)
            ?.let { return invalid(id, "shell", it) }
        val rawSteps = args["steps"] as? JsonArray
            ?: return invalid(id, "shell", "steps inválidos")
        if (rawSteps.size !in 1..MAX_BATCH_STEPS) {
            return invalid(
                id,
                "shell",
                "el plan debe tener entre 1 y $MAX_BATCH_STEPS pasos",
            )
        }
        val steps = mutableListOf<ShellOperation>()
        val seen = mutableSetOf<String>()
        rawSteps.forEachIndexed { index, element ->
            val step = element as? JsonObject
                ?: return invalid(id, "shell", "paso ${index + 1} inválido")
            val stepAction = step.string("action")?.takeIf { it.isNotBlank() }
                ?: return invalid(id, "shell", "paso ${index + 1}: falta la acción")
            if (stepAction in NON_BATCH_ACTIONS) {
                return invalid(
                    id,
                    "shell",
                    "paso ${index + 1}: acción no permitida en un plan",
                )
            }
            val allowed = when (stepAction) {
                "trim-caches" -> setOf("action")
                "force-stop", "disable", "enable", "uninstall" ->
                    setOf("action", "package")
                "background" -> setOf("action", "package", "mode")
                "free-ram" -> setOf("action", "packages")
                "standby" -> setOf("action", "package", "bucket")
                else -> return invalid(id, "shell", "paso ${index + 1}: acción inválida")
            }
            unknownArg(step, allowed)
                ?.let { return invalid(id, "shell", "paso ${index + 1}: $it") }
            val rawStepPackages = step["packages"]
            val stepPackages = if (rawStepPackages == null) {
                null
            } else {
                stringList(rawStepPackages)
                    ?: return invalid(id, "shell", "paso ${index + 1}: packages inválidos")
            }
            when (
                val parsed = parseShellStep(
                    action = stepAction,
                    packageName = step.string("package")?.takeIf { it.isNotBlank() },
                    mode = step.string("mode")?.takeIf { it.isNotBlank() },
                    topic = null,
                    packages = stepPackages,
                    bucket = step.string("bucket")?.takeIf { it.isNotBlank() },
                )
            ) {
                is ShellStepParse.Error -> return invalid(
                    id,
                    "shell",
                    "paso ${index + 1}: ${parsed.message}",
                )
                is ShellStepParse.Ok -> {
                    if (!seen.add(parsed.operation.duplicateKey())) {
                        return invalid(id, "shell", "paso ${index + 1}: paso repetido")
                    }
                    steps += parsed.operation
                }
            }
        }
        return CommandParseResult.Valid(
            PhoneCommand.Shell(id, expiresAt, ShellOperation.Batch(steps), approval)
        )
    }

    private fun parseShellStep(
        action: String,
        packageName: String?,
        mode: String?,
        topic: String?,
        packages: List<String>?,
        bucket: String?,
    ): ShellStepParse {
        return when (action) {
            "info" -> {
                if (packageName != null || mode != null ||
                    packages != null || bucket != null
                ) {
                    return ShellStepParse.Error("argumento no permitido")
                }
                val requestedTopic = ShellTopic.fromWire(topic)
                    ?: return ShellStepParse.Error("tema inválido")
                ShellStepParse.Ok(ShellOperation.Info(requestedTopic))
            }
            "trim-caches" -> {
                if (packageName != null || mode != null || topic != null ||
                    packages != null || bucket != null
                ) {
                    ShellStepParse.Error("argumento no permitido")
                } else {
                    ShellStepParse.Ok(ShellOperation.TrimCaches)
                }
            }
            "force-stop", "disable", "enable", "uninstall" -> {
                if (mode != null || topic != null || packages != null || bucket != null) {
                    return ShellStepParse.Error("argumento no permitido")
                }
                val pkg = packageName ?: return ShellStepParse.Error("falta el paquete")
                if (action != "enable" && ShellCommandRules.isProtected(pkg)) {
                    return ShellStepParse.Error("paquete protegido")
                }
                if (!isShellPackage(pkg)) return ShellStepParse.Error("paquete inválido")
                ShellStepParse.Ok(
                    when (action) {
                        "force-stop" -> ShellOperation.ForceStop(pkg)
                        "disable" -> ShellOperation.Disable(pkg)
                        "uninstall" -> ShellOperation.Uninstall(pkg)
                        else -> ShellOperation.Enable(pkg)
                    }
                )
            }
            "background" -> {
                if (topic != null || packages != null || bucket != null) {
                    return ShellStepParse.Error("argumento no permitido")
                }
                val pkg = packageName ?: return ShellStepParse.Error("falta el paquete")
                if (ShellCommandRules.isProtected(pkg)) {
                    return ShellStepParse.Error("paquete protegido")
                }
                if (!isShellPackage(pkg)) return ShellStepParse.Error("paquete inválido")
                // The public contract stays `allow|ignore`; the extra AppOps
                // modes only exist for the guardian's exact restore.
                val requestedMode = ShellMode.fromWire(mode)
                    ?.takeIf { it == ShellMode.ALLOW || it == ShellMode.IGNORE }
                    ?: return ShellStepParse.Error("modo inválido")
                ShellStepParse.Ok(ShellOperation.Background(pkg, requestedMode))
            }
            "free-ram" -> {
                if (packageName != null || mode != null || topic != null || bucket != null) {
                    return ShellStepParse.Error("argumento no permitido")
                }
                val list = packages.orEmpty()
                if (list.size > MAX_FREE_RAM_PACKAGES) {
                    return ShellStepParse.Error("demasiados paquetes")
                }
                val clean = mutableListOf<String>()
                for (pkg in list) {
                    if (ShellCommandRules.isProtected(pkg)) {
                        return ShellStepParse.Error("paquete protegido")
                    }
                    if (!isShellPackage(pkg)) {
                        return ShellStepParse.Error("paquete inválido")
                    }
                    clean += pkg
                }
                ShellStepParse.Ok(ShellOperation.FreeRam(clean.distinct()))
            }
            "standby" -> {
                if (topic != null || packages != null || mode != null) {
                    return ShellStepParse.Error("argumento no permitido")
                }
                val pkg = packageName ?: return ShellStepParse.Error("falta el paquete")
                if (ShellCommandRules.isProtected(pkg)) {
                    return ShellStepParse.Error("paquete protegido")
                }
                if (!isShellPackage(pkg)) return ShellStepParse.Error("paquete inválido")
                val requestedBucket = StandbyBucket.fromWire(bucket)
                    ?: return ShellStepParse.Error("bucket inválido")
                ShellStepParse.Ok(ShellOperation.Standby(pkg, requestedBucket))
            }
            else -> ShellStepParse.Error("acción inválida")
        }
    }

    /** Identity used to refuse a duplicated step inside one plan. */
    private fun ShellOperation.duplicateKey(): String = when (this) {
        is ShellOperation.TrimCaches -> "trim-caches"
        is ShellOperation.ForceStop -> "force-stop|$packageName"
        is ShellOperation.Background -> "background|$packageName|${mode.wire}"
        is ShellOperation.Disable -> "disable|$packageName"
        is ShellOperation.Enable -> "enable|$packageName"
        is ShellOperation.Uninstall -> "uninstall|$packageName"
        is ShellOperation.Info -> "info|${topic.wire}"
        is ShellOperation.FreeRam -> "free-ram|" + packages.sorted().joinToString(",")
        is ShellOperation.Standby -> "standby|$packageName|${bucket.wire}"
        is ShellOperation.AppState -> "app-state|$packageName"
        is ShellOperation.Scan -> "scan"
        is ShellOperation.Batch -> "batch"
    }

    private sealed interface ShellStepParse {
        data class Ok(val operation: ShellOperation) : ShellStepParse
        data class Error(val message: String) : ShellStepParse
    }

    private fun isShellPackage(value: String): Boolean =
        value.length <= ShellCommandRules.MAX_PACKAGE_CHARS && PackageNames.isValid(value)

    /** Room/nickname shape from the server: 1..40 printable characters. */
    private fun isValidDeviceLabel(value: String): Boolean =
        value.isNotBlank() &&
            value.length <= MAX_DEVICE_LABEL_CHARS &&
            value.none { it.isISOControl() }

    private fun target(
        type: String,
        args: JsonObject,
        id: String,
        expiresAt: String?,
        approval: CommandApproval?,
        build: (NodeTarget) -> PhoneCommand,
    ): CommandParseResult {
        unknownArg(args, setOf("text", "id", "x", "y") + APPROVAL_ARG_KEYS)
            ?.let { return invalid(id, type, it) }

        val text = args.string("text")
        val viewId = args.string("id")
        val x = args.int("x")
        val y = args.int("y")
        val forms = listOf(text != null, viewId != null, x != null || y != null).count { it }
        if (forms != 1) return invalid(id, type, "se requiere text, id o x/y")

        val target = when {
            text != null -> {
                if (text.isBlank()) return invalid(id, type, "text inválido")
                if (text.length > MAX_TARGET_TEXT_CHARS) {
                    return invalid(id, type, "text demasiado largo")
                }
                NodeTarget.Text(text)
            }
            viewId != null -> {
                if (viewId.isBlank()) return invalid(id, type, "id inválido")
                if (viewId.length > MAX_TARGET_ID_CHARS) {
                    return invalid(id, type, "id demasiado largo")
                }
                NodeTarget.Id(viewId)
            }
            else -> {
                if (x == null || y == null) return invalid(id, type, "x e y deben ir juntos")
                if (x !in 0..MAX_COORDINATE || y !in 0..MAX_COORDINATE) {
                    return invalid(id, type, "coordenadas inválidas")
                }
                NodeTarget.Point(x, y)
            }
        }
        return CommandParseResult.Valid(build(target))
    }

    /**
     * Reads the approval hint the server attaches to a requeued command. It is
     * tolerated but never trusted: [ApprovalGate] still checks the local ledger.
     */
    private fun approvalOf(root: JsonObject, args: JsonObject): CommandApproval? {
        val approvalId = (args.string("approvalId") ?: root.string("approvalId"))
            ?.takeIf { it.isNotBlank() && it.length <= MAX_APPROVAL_ID_CHARS }
            ?: return null
        val approvedTarget = (args.string("approvedTarget") ?: root.string("approvalTarget"))
            ?.takeIf { it.isNotBlank() }
        val reason = (args.string("approvalReason") ?: root.string("approvalReason"))
            ?.takeIf { it.isNotBlank() }
            .orEmpty()
        // Owner-request fields (phone-bubble, T18). A manual approval omits them
        // and every default stays null; a free command has no approval at all.
        val ownerTurnId = (args.string("ownerTurnId") ?: root.string("ownerTurnId"))
            ?.takeIf { it.isNotBlank() }
        val category = (args.string("approvalCategory") ?: root.string("approvalCategory"))
            ?.takeIf { it.isNotBlank() }
        val expiresAt =
            (args.string("approvalExpiresAt") ?: root.string("approvalExpiresAt"))
                ?.takeIf { it.isNotBlank() }
        return CommandApproval(
            approvalId = approvalId,
            approvedTarget = approvedTarget,
            reason = reason,
            ownerTurnId = ownerTurnId,
            category = category,
            expiresAt = expiresAt,
        )
    }

    private fun invalid(commandId: String, type: String?, error: String) =
        CommandParseResult.Invalid(commandId, type, error)

    private fun unknownArg(args: JsonObject, allowed: Set<String>): String? =
        args.keys.firstOrNull { it !in allowed }?.let { "argumento desconocido: $it" }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()

    /** A JSON array of non-empty strings, or null when any item is not one. */
    private fun stringList(element: JsonElement): List<String>? {
        val array = element as? JsonArray ?: return null
        val values = mutableListOf<String>()
        for (item in array) {
            val primitive = item as? JsonPrimitive
            if (primitive == null || !primitive.isString) return null
            if (primitive.content.isEmpty()) return null
            values += primitive.content
        }
        return values
    }

    private fun kotlinx.serialization.json.JsonElement.isBoolean(): Boolean =
        (this as? JsonPrimitive)?.let { !it.isString && (it.content == "true" || it.content == "false") }
            ?: false

    private const val MAX_TEXT_CHARS = 4_000
    private const val MAX_TARGET_TEXT_CHARS = 500
    private const val MAX_TARGET_ID_CHARS = 200
    private const val MAX_APP_CHARS = 200
    private const val MAX_COORDINATE = 100_000
    private const val MAX_WAIT_MS = 10_000
    private const val MAX_APPROVAL_ID_CHARS = 80
    private const val MAX_FREE_RAM_PACKAGES = 20
    private const val MAX_DEVICE_ID_CHARS = 120
    private const val MAX_DO_ACTION_CHARS = 200
    private const val MAX_DO_VALUE_CHARS = 300
    private const val MAX_DEVICE_LABEL_CHARS = 40
    private const val MAX_ADB_HOST_CHARS = 200
    private const val MAX_ADB_CMD_CHARS = 2_000
    private val MEDIA_APPS = setOf("whatsapp", "camera", "all")
    private val MEDIA_ID_PATTERN = Regex("^\\d{1,20}$")
    private const val MAX_MEDIA_PULL_IDS = 30
    private const val DEFAULT_MEDIA_LIMIT = 30
    private const val MAX_MEDIA_LIMIT = 60
    private const val MAX_MEDIA_SINCE_MINUTES = 60 * 24 * 30
    private val PIN_PATTERN = Regex("^[0-9A-Fa-f]{4,8}$")
    private val ADB_CODE_PATTERN = Regex("^[0-9]{6}$")
    private val CARE_KEY_PATTERN = Regex("^[A-Za-z0-9._-]{1,80}$")
    private val SENSOR_PATTERN = Regex("^[A-Za-z0-9._-]{2,40}$")
    private const val MAX_CONVERSATION_KEY_CHARS = 400
    private const val MAX_ALERT_ID_CHARS = 400
    private const val MAX_RECIPIENT_CHARS = 200
    private const val DEFAULT_CONTACTS_LIMIT = 5
    private const val MAX_CONTACTS_LIMIT = 20

    /** The fixed `message` app set from the agent direct actions contract. */
    private val MESSAGE_APPS = setOf("whatsapp", "telegram", "messenger", "instagram", "sms")

    private val APPROVAL_ARG_KEYS = setOf(
        "approvalId",
        "approvedTarget",
        "approvalReason",
        "ownerTurnId",
        "approvalCategory",
        "approvalExpiresAt",
    )

    /** `shell` keys plus the common approval hints; each action rejects the rest. */
    private val SHELL_ARG_KEYS =
        setOf("action", "package", "mode", "topic", "packages", "bucket") + APPROVAL_ARG_KEYS

    private const val MAX_BATCH_STEPS = 30
    private val NON_BATCH_ACTIONS = setOf("info", "scan", "batch")
}
