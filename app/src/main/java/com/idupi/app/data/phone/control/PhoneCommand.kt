package com.idupi.app.data.phone.control

import com.idupi.app.data.phone.shell.ShellOperation
import java.time.Instant

/**
 * One validated command delivered by `GET /api/v1/phone/commands/next`
 * (phone-agent T3). Shapes mirror `idupi-server/docs/phone.md` and the server's
 * `normalizeCommandArgs`; [CommandParser] is the only place that creates these.
 *
 * @property id `phc-…` identity used to post the result.
 * @property expiresAt ISO-8601 deadline from the server, or null when the wire
 *   omitted it.
 */
sealed interface PhoneCommand {
    val id: String
    val expiresAt: String?

    data class Screen(override val id: String, override val expiresAt: String?) : PhoneCommand

    data class Tap(
        override val id: String,
        override val expiresAt: String?,
        val target: NodeTarget,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    data class LongPress(
        override val id: String,
        override val expiresAt: String?,
        val target: NodeTarget,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    data class TypeText(
        override val id: String,
        override val expiresAt: String?,
        val text: String,
        val submit: Boolean,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * Sends [text] through the notification's own reply action (alert actions
     * T2). [conversationKey] is the server's inbox key; the executor normalizes
     * it to the live registry key. Risk category `message`.
     */
    data class Reply(
        override val id: String,
        override val expiresAt: String?,
        val conversationKey: String,
        val text: String,
        val alertId: String? = null,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * Sends [text] to the person named [to] through the shortest available path
     * (agent direct actions T3). [app] is the fixed wire value
     * `whatsapp|telegram|messenger|instagram|sms`; the phone resolves the name
     * with the contact matcher and never sends to an ambiguous match. Risk
     * category `message`.
     */
    data class Message(
        override val id: String,
        override val expiresAt: String?,
        val app: String,
        val to: String,
        val text: String,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * Read-only contact lookup for disambiguation (agent direct actions T3):
     * lines `name<TAB>score<TAB>sources<TAB>phone(0|1)`, sources `contacts`
     * and/or `chats`.
     */
    data class Contacts(
        override val id: String,
        override val expiresAt: String?,
        val query: String,
        val limit: Int,
    ) : PhoneCommand

    /**
     * Phone guardian (phone-guardian T2): list / add / remove / run the watch
     * list. [level] is one of none|background|strict|stop and is present only
     * for `add`.
     */
    data class Guardian(
        override val id: String,
        override val expiresAt: String?,
        val action: String,
        val packageName: String? = null,
        val level: String? = null,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * LAN devices (lan-devices T1): list/scan the Wi-Fi and pair or control a
     * discovered device. [action] is `list|scan|pair|pin|do`; [deviceId] may be
     * the stable id or a fuzzy name; [pin] is the code an Android TV shows and
     * [doAction]/[doValue] carry the common action vocabulary.
     */
    data class Devices(
        override val id: String,
        override val expiresAt: String?,
        val action: String,
        val deviceId: String? = null,
        val pin: String? = null,
        val doAction: String? = null,
        val doValue: String? = null,
        /** `set`: room label; null means untouched. */
        val room: String? = null,
        /** `set`: nickname; null means untouched. */
        val nickname: String? = null,
        /** `care`: options|info|updates|optimize. */
        val op: String? = null,
        /** `explain`/`apply`/`revert`: catalog key. */
        val careKey: String? = null,
        /** `adb-pair`: optional host override; defaults to the device IP. */
        val host: String? = null,
        /** `adb-pair` pairing port / `adb-connect` connect port. */
        val port: Int? = null,
        /** `adb-pair`: six-digit pairing code. */
        val code: String? = null,
        /** `adb-shell`: one shell command on the TV. */
        val cmd: String? = null,
        /** `get`: sensor key (`temperature`, `humidity`...), null for all. */
        val sensor: String? = null,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * Opens the original message through the cached notification content intent,
     * falling back to the source app's launcher (alert actions T2). Free.
     */
    data class OpenAlert(
        override val id: String,
        override val expiresAt: String?,
        val conversationKey: String? = null,
        val alertId: String? = null,
    ) : PhoneCommand

    data class Scroll(
        override val id: String,
        override val expiresAt: String?,
        val direction: ScrollDirection,
    ) : PhoneCommand

    data class Global(
        override val id: String,
        override val expiresAt: String?,
        val action: GlobalAction,
    ) : PhoneCommand

    data class OpenApp(
        override val id: String,
        override val expiresAt: String?,
        val app: String,
    ) : PhoneCommand

    /**
     * One of the fixed Settings screens (phone-dashboard T7). There is no
     * free-form intent: the PC names a screen key and the phone maps it.
     * [packageName] is set only for [SettingsScreen.APP].
     */
    data class Settings(
        override val id: String,
        override val expiresAt: String?,
        val screen: SettingsScreen,
        val packageName: String? = null,
    ) : PhoneCommand

    /**
     * One typed shell operation (phone-shell T4). The operation is the
     * allowlist; there is no free-form command string on the wire.
     */
    data class Shell(
        override val id: String,
        override val expiresAt: String?,
        val operation: ShellOperation,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * Direct phone system control (native Android APIs + typed shell toggles)
     * so the agent toggles flashlight, volume, media, brightness, Wi-Fi,
     * Bluetooth, DND, alarms, timers, and safe URLs in ONE step instead of
     * tapping through Quick Settings or Settings UI.
     */
    data class SystemControl(        override val id: String,
        override val expiresAt: String?,
        val action: SystemAction,
        val value: String? = null,
        val stream: String? = null,
        val label: String? = null,
        val approval: CommandApproval? = null,
    ) : PhoneCommand

    /**
     * Phone images for presentations (presentations F1). [action] is `list`
     * (recent images from the WhatsApp folders or the camera roll) or `pull`
     * (upload the chosen MediaStore ids to the PC). [app] is
     * `whatsapp|camera|all`; [sinceMinutes] bounds the age and [limit] the
     * count. Ids are the decimal strings the list returned.
     */
    data class Media(
        override val id: String,
        override val expiresAt: String?,
        val action: String,
        val app: String = "all",
        val sinceMinutes: Int? = null,
        val limit: Int = 30,
        val ids: List<String> = emptyList(),
    ) : PhoneCommand

    data class Wait(
        override val id: String,
        override val expiresAt: String?,
        val millis: Int,
    ) : PhoneCommand

    data class ReportStatus(
        override val id: String,
        override val expiresAt: String?,
    ) : PhoneCommand
}

/**
 * Approval carried by a command the server requeued after the owner approved
 * it. The fields are hints only: the executor trusts the LOCAL approval ledger
 * for [approvalId], never this wire data (a PC process with the token could
 * forge it).
 *
 * @property approvedTarget node text the approved action is bound to; null for
 *   `type_submit` and for sensitive-app taps.
 * @property ownerTurnId set only when a bubble turn started ON THIS PHONE
 *   auto-approved the step (`pat-…`). [ApprovalGate] accepts such a grant only
 *   while that turn is still active here (phone-bubble, T18).
 * @property category risk category the server classified (`message` for every
 *   owner-request approval); null on a manual approval.
 * @property expiresAt ISO-8601 approval deadline, or null when the wire omitted
 *   it. A manual grant already carries its own expiry in the ledger.
 */
data class CommandApproval(
    val approvalId: String,
    val approvedTarget: String? = null,
    val reason: String = "",
    val ownerTurnId: String? = null,
    val category: String? = null,
    val expiresAt: String? = null,
)

/** Target of tap / long_press: the server already enforced exactly-one-of. */
sealed interface NodeTarget {
    data class Text(val text: String) : NodeTarget
    data class Id(val id: String) : NodeTarget
    data class Point(val x: Int, val y: Int) : NodeTarget
}

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

/** Fixed allowlist of direct phone system controls (`system <action>`). */
enum class SystemAction(val wire: String) {
    STATE("state"),
    TORCH("torch"),
    VOLUME("volume"),
    RINGER("ringer"),
    MEDIA("media"),
    MEDIA_SEARCH("media-search"),
    OPEN_URL("open-url"),
    ALARM("alarm"),
    TIMER("timer"),
    WIFI("wifi"),
    BLUETOOTH("bluetooth"),
    BRIGHTNESS("brightness"),
    DND("dnd"),
    POWER_SAVER("power-saver"),
    ROTATION("rotation"),
    DARK_MODE("dark-mode"),
    ;

    val isReadOnlyOrNavigation: Boolean
        get() = this == STATE || this == OPEN_URL

    val usesShellBridge: Boolean
        get() = when (this) {
            WIFI, BLUETOOTH, BRIGHTNESS, DND, POWER_SAVER, ROTATION, DARK_MODE -> true
            else -> false
        }

    companion object {
        fun fromWire(value: String?): SystemAction? =
            entries.firstOrNull { it.wire == value }
    }
}

/**
 * Fixed Settings screens `settings` may open (phone-dashboard T7). The wire
 * value mirrors `idupi-server/lib/phone-store.mjs`; the allowlist is the
 * contract, so an unknown key is rejected instead of guessed.
 */
enum class SettingsScreen(val wire: String) {
    DEVICE_CARE("device-care"),
    STORAGE("storage"),
    BATTERY("battery"),
    APPS("apps"),
    APP("app"),
    ;

    companion object {
        fun fromWire(value: String?): SettingsScreen? =
            values().firstOrNull { it.wire == value }
    }
}

/** The package rule the server enforces before queueing `settings app`. */
private val PACKAGE_NAME_PATTERN = Regex("^[a-zA-Z]\\w*(\\.[a-zA-Z_]\\w*)+$")

fun isValidPackageName(value: String?): Boolean =
    value != null && PACKAGE_NAME_PATTERN.matches(value)

/**
 * True when the server deadline already passed, so the command must not run.
 *
 * An absent or unparseable deadline is not treated as expired: the server is
 * the queue and a malformed optional field must not silently drop a command.
 * The poller reports an expired command as a failure instead of executing it,
 * because the PC is waiting for a terminal state.
 */
fun PhoneCommand.isExpired(nowMillis: Long): Boolean {
    val raw = expiresAt ?: return false
    val expiry = runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() ?: return false
    return expiry <= nowMillis
}
