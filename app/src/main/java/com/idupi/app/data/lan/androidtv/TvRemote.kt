package com.idupi.app.data.lan.androidtv

import java.text.Normalizer
import java.util.Locale

/** Android KeyEvent codes used by the Remote v2 key inject (research notes §2). */
object TvKeys {
    const val POWER = 26
    const val VOLUME_UP = 24
    const val VOLUME_DOWN = 25
    const val MUTE = 164
    const val HOME = 3
    const val BACK = 4
    const val UP = 19
    const val DOWN = 20
    const val LEFT = 21
    const val RIGHT = 22
    const val OK = 23
    const val PLAY_PAUSE = 85
    const val MENU = 82

    /** KEYCODE_SEARCH (C4): opens the TV's search or the voice prompt. */
    const val SEARCH = 84
}

/** Features we implement and advertise (VOICE is intentionally off). */
object TvFeatures {
    const val PING = 1
    const val KEY = 2
    const val IME = 4
    const val VOICE = 8
    const val POWER = 32
    const val VOLUME = 64
    const val APP_LINK = 512

    /**
     * C4 adds IME: the owner cannot type on the TV with the D-pad, so the phone
     * keyboard sends text through `remote_ime_batch_edit`. Advertised only when
     * the TV's own mask offers it (see [negotiate]).
     */
    const val SUPPORTED = PING or KEY or IME or POWER or VOLUME or APP_LINK

    fun negotiate(tvMask: Int): Int = tvMask and SUPPORTED
}

/** Deep links the Remote v2 app-link request can open (research notes §2). */
object TvRemoteApps {

    private val LINKS = linkedMapOf(
        "youtube" to "https://www.youtube.com",
        "netflix" to "https://www.netflix.com/title",
        "disney" to "https://www.disneyplus.com",
        "disney plus" to "https://www.disneyplus.com",
        "disney+" to "https://www.disneyplus.com",
        "prime" to "https://app.primevideo.com",
        "prime video" to "https://app.primevideo.com",
        "amazon" to "https://app.primevideo.com",
        "spotify" to "https://open.spotify.com",
    )

    val supportedNames: List<String> = listOf(
        "YouTube",
        "Netflix",
        "Disney+",
        "Prime Video",
        "Spotify",
    )

    /** App link for a known name or for an explicit http(s) URL; null otherwise. */
    fun linkFor(query: String): String? {
        val raw = query.trim()
        if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        ) {
            return raw
        }
        return LINKS[key(raw)]
    }

    private fun key(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9+]+")
    private val WHITESPACE = Regex("\\s+")
}

data class RemoteDeviceInfo(
    val model: String = "",
    val vendor: String = "",
    val unknown1: Int = 1,
    val unknown2: String = "1",
    val packageName: String = "com.idupi.app",
    val appVersion: String = "1.0.0",
)

data class RemoteConfigure(val code1: Int, val deviceInfo: RemoteDeviceInfo? = null)

data class RemoteSetActive(val active: Int)

data class RemotePingRequest(val val1: Int, val val2: Int)

data class RemotePingResponse(val val1: Int)

data class RemoteKeyInject(val keyCode: Int, val direction: Int)

/** `remote_set_volume_level` state the TV pushes on connect and on every change. */
data class RemoteSetVolumeLevel(val level: Int, val max: Int, val muted: Boolean)

data class RemoteStart(val started: Boolean)

/** The RemoteMessage fields the client reacts to; unknown fields are skipped. */
data class RemoteFrame(
    val configure: RemoteConfigure? = null,
    val setActive: RemoteSetActive? = null,
    val pingRequest: RemotePingRequest? = null,
    val pingResponse: RemotePingResponse? = null,
    val keyInject: RemoteKeyInject? = null,
    val start: RemoteStart? = null,
    val appLink: String? = null,
    val setVolumeLevel: RemoteSetVolumeLevel? = null,
)

/** Hand-written codec for RemoteMessage (proto3, research notes §2). */
object TvRemoteCodec {

    const val DIRECTION_START_LONG = 1
    const val DIRECTION_END_LONG = 2
    const val DIRECTION_SHORT = 3

    fun encodeConfigure(negotiatedFeatures: Int, info: RemoteDeviceInfo): ByteArray =
        ProtoWriter().apply {
            message(1) {
                int32(1, negotiatedFeatures)
                message(2) {
                    string(1, info.model)
                    string(2, info.vendor)
                    int32(3, info.unknown1)
                    string(4, info.unknown2)
                    string(5, info.packageName)
                    string(6, info.appVersion)
                }
            }
        }.toByteArray()

    fun encodeSetActive(active: Int): ByteArray = ProtoWriter().apply {
        message(2) { int32(1, active) }
    }.toByteArray()

    fun encodePingResponse(val1: Int): ByteArray = ProtoWriter().apply {
        message(9) { int32(1, val1) }
    }.toByteArray()

    fun encodeKeyInject(keyCode: Int, direction: Int = DIRECTION_SHORT): ByteArray =
        ProtoWriter().apply {
            message(10) {
                int32(1, keyCode)
                int32(2, direction)
            }
        }.toByteArray()

    fun encodeAppLink(appLink: String): ByteArray = ProtoWriter().apply {
        message(90) { string(1, appLink) }
    }.toByteArray()

    /**
     * `remote_ime_batch_edit` (field 21) inserting [text] at the remote cursor:
     * one `edit_info` with `insert=1` whose text-field status carries the whole
     * value, so the TV leaves the caret after the inserted text. Counters come
     * from the last IME status the TV sent; zero is accepted when it never did.
     */
    fun encodeImeText(
        text: String,
        imeCounter: Int = 0,
        fieldCounter: Int = 0,
    ): ByteArray = ProtoWriter().apply {
        message(21) {
            int32(1, imeCounter)
            int32(2, fieldCounter)
            message(3) {
                int32(1, 1)
                message(2) {
                    int32(1, text.length)
                    int32(2, text.length)
                    string(3, text)
                }
            }
        }
    }.toByteArray()

    fun decode(data: ByteArray): RemoteFrame {
        var configure: RemoteConfigure? = null
        var setActive: RemoteSetActive? = null
        var pingRequest: RemotePingRequest? = null
        var pingResponse: RemotePingResponse? = null
        var keyInject: RemoteKeyInject? = null
        var start: RemoteStart? = null
        var appLink: String? = null
        var volume: RemoteSetVolumeLevel? = null
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> configure = decodeConfigure(reader.readBytes())
                2 -> setActive = RemoteSetActive(decodeSingleInt(reader.readBytes(), 1))
                8 -> pingRequest = decodePingRequest(reader.readBytes())
                9 -> pingResponse = RemotePingResponse(decodeSingleInt(reader.readBytes(), 1))
                10 -> keyInject = decodeKeyInject(reader.readBytes())
                40 -> start = RemoteStart(decodeSingleInt(reader.readBytes(), 1) != 0)
                50 -> volume = decodeSetVolumeLevel(reader.readBytes())
                90 -> appLink = decodeSingleString(reader.readBytes(), 1)
                else -> reader.skip(tag and 7)
            }
        }
        return RemoteFrame(
            configure,
            setActive,
            pingRequest,
            pingResponse,
            keyInject,
            start,
            appLink,
            volume,
        )
    }

    private fun decodeConfigure(data: ByteArray): RemoteConfigure {
        var code1 = 0
        var info: RemoteDeviceInfo? = null
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> code1 = reader.readVarint().toInt()
                2 -> info = decodeDeviceInfo(reader.readBytes())
                else -> reader.skip(tag and 7)
            }
        }
        return RemoteConfigure(code1, info)
    }

    private fun decodeDeviceInfo(data: ByteArray): RemoteDeviceInfo {
        var model = ""
        var vendor = ""
        var unknown1 = 0
        var unknown2 = ""
        var packageName = ""
        var appVersion = ""
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> model = reader.readString()
                2 -> vendor = reader.readString()
                3 -> unknown1 = reader.readVarint().toInt()
                4 -> unknown2 = reader.readString()
                5 -> packageName = reader.readString()
                6 -> appVersion = reader.readString()
                else -> reader.skip(tag and 7)
            }
        }
        return RemoteDeviceInfo(model, vendor, unknown1, unknown2, packageName, appVersion)
    }

    private fun decodePingRequest(data: ByteArray): RemotePingRequest {
        var val1 = 0
        var val2 = 0
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> val1 = reader.readVarint().toInt()
                2 -> val2 = reader.readVarint().toInt()
                else -> reader.skip(tag and 7)
            }
        }
        return RemotePingRequest(val1, val2)
    }

    private fun decodeKeyInject(data: ByteArray): RemoteKeyInject {
        var keyCode = 0
        var direction = 0
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> keyCode = reader.readVarint().toInt()
                2 -> direction = reader.readVarint().toInt()
                else -> reader.skip(tag and 7)
            }
        }
        return RemoteKeyInject(keyCode, direction)
    }

    private fun decodeSetVolumeLevel(data: ByteArray): RemoteSetVolumeLevel {
        var level = 0
        var max = 0
        var muted = false
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                6 -> max = reader.readVarint().toInt()
                7 -> level = reader.readVarint().toInt()
                8 -> muted = reader.readVarint() != 0L
                else -> reader.skip(tag and 7)
            }
        }
        return RemoteSetVolumeLevel(level, max, muted)
    }

    private fun decodeSingleString(data: ByteArray, field: Int): String? {
        var value: String? = null
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            if (tag ushr 3 == field) value = reader.readString() else reader.skip(tag and 7)
        }
        return value
    }

    private fun decodeSingleInt(data: ByteArray, field: Int): Int {
        var value = 0
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            if (tag ushr 3 == field) value = reader.readVarint().toInt() else reader.skip(tag and 7)
        }
        return value
    }
}
