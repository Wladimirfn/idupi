package com.idupi.app.data.lan.androidtv

import java.math.BigInteger
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.util.Locale

/** Pairing role from polo.proto. */
enum class PairingRole(val code: Int) {
    UNKNOWN(0),
    INPUT(1),
    OUTPUT(2),
    ;

    companion object {
        fun from(code: Long): PairingRole = entries.firstOrNull { it.code == code.toInt() }
            ?: UNKNOWN
    }
}

/** Pairing encoding from polo.proto. */
enum class PairingEncodingType(val code: Int) {
    UNKNOWN(0),
    ALPHANUMERIC(1),
    NUMERIC(2),
    HEXADECIMAL(3),
    QRCODE(4),
    ;

    companion object {
        fun from(code: Long): PairingEncodingType =
            entries.firstOrNull { it.code == code.toInt() } ?: UNKNOWN
    }
}

data class PairingEncodingSpec(val type: PairingEncodingType, val symbolLength: Int)

data class PairingRequest(val serviceName: String, val clientName: String? = null)

data class PairingRequestAck(val serverName: String? = null)

data class PairingOptions(
    val inputEncodings: List<PairingEncodingSpec> = emptyList(),
    val outputEncodings: List<PairingEncodingSpec> = emptyList(),
    val preferredRole: PairingRole? = null,
)

data class PairingConfiguration(val encoding: PairingEncodingSpec, val clientRole: PairingRole)

/**
 * One `OuterMessage` of the pairing protocol (proto2). All optional message
 * fields are represented as null; nested `Secret`/`SecretAck` bytes are
 * flattened because only the secret payload matters to the client.
 */
data class PairingMessage(
    val protocolVersion: Int = 2,
    val status: Int = STATUS_OK,
    val pairingRequest: PairingRequest? = null,
    val pairingRequestAck: PairingRequestAck? = null,
    val options: PairingOptions? = null,
    val configuration: PairingConfiguration? = null,
    val configurationAck: Boolean = false,
    val secret: ByteArray? = null,
    val secretAck: ByteArray? = null,
) {
    companion object {
        const val STATUS_OK = 200
        const val STATUS_ERROR = 400
        const val STATUS_BAD_CONFIGURATION = 401
        const val STATUS_BAD_SECRET = 402
    }
}

/** Hand-written codec for the pairing OuterMessage (research notes §1). */
object TvPairingCodec {

    fun encode(message: PairingMessage): ByteArray = ProtoWriter().apply {
        varint(1, message.protocolVersion.toLong())
        varint(2, message.status.toLong())
        message.pairingRequest?.let { request ->
            message(10) {
                string(1, request.serviceName)
                request.clientName?.takeIf { it.isNotBlank() }?.let { string(2, it) }
            }
        }
        message.pairingRequestAck?.let { ack ->
            message(11) {
                ack.serverName?.takeIf { it.isNotBlank() }?.let { string(1, it) }
            }
        }
        message.options?.let { options ->
            message(20) {
                options.inputEncodings.forEach { encoding ->
                    message(1) { encodingField(encoding) }
                }
                options.outputEncodings.forEach { encoding ->
                    message(2) { encodingField(encoding) }
                }
                options.preferredRole?.let { enum(3, it.code) }
            }
        }
        message.configuration?.let { configuration ->
            message(30) {
                message(1) { encodingField(configuration.encoding) }
                enum(2, configuration.clientRole.code)
            }
        }
        if (message.configurationAck) message(31) {}
        message.secret?.let { secret -> message(40) { bytes(1, secret) } }
        message.secretAck?.let { secretAck -> message(41) { bytes(1, secretAck) } }
    }.toByteArray()

    fun decode(data: ByteArray): PairingMessage {
        var result = PairingMessage()
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> result = result.copy(protocolVersion = reader.readVarint().toInt())
                2 -> result = result.copy(status = reader.readVarint().toInt())
                10 -> result = result.copy(pairingRequest = decodeRequest(reader.readBytes()))
                11 -> result = result.copy(pairingRequestAck = decodeRequestAck(reader.readBytes()))
                20 -> result = result.copy(options = decodeOptions(reader.readBytes()))
                30 -> result = result.copy(configuration = decodeConfiguration(reader.readBytes()))
                31 -> {
                    reader.skip(tag and 7)
                    result = result.copy(configurationAck = true)
                }
                40 -> {
                    val nested = ProtoReader(reader.readBytes())
                    result = result.copy(secret = decodeSingleBytes(nested, 1))
                }
                41 -> {
                    val nested = ProtoReader(reader.readBytes())
                    result = result.copy(secretAck = decodeSingleBytes(nested, 1))
                }
                else -> reader.skip(tag and 7)
            }
        }
        return result
    }

    private fun ProtoWriter.encodingField(encoding: PairingEncodingSpec) {
        enum(1, encoding.type.code)
        varint(2, encoding.symbolLength.toLong())
    }

    private fun decodeRequest(data: ByteArray): PairingRequest {
        var service = ""
        var client: String? = null
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> service = reader.readString()
                2 -> client = reader.readString()
                else -> reader.skip(tag and 7)
            }
        }
        return PairingRequest(service, client)
    }

    private fun decodeRequestAck(data: ByteArray): PairingRequestAck {
        var server: String? = null
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> server = reader.readString()
                else -> reader.skip(tag and 7)
            }
        }
        return PairingRequestAck(server)
    }

    private fun decodeOptions(data: ByteArray): PairingOptions {
        val input = mutableListOf<PairingEncodingSpec>()
        val output = mutableListOf<PairingEncodingSpec>()
        var role: PairingRole? = null
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> input += decodeEncoding(reader.readBytes())
                2 -> output += decodeEncoding(reader.readBytes())
                3 -> role = PairingRole.from(reader.readVarint())
                else -> reader.skip(tag and 7)
            }
        }
        return PairingOptions(input, output, role)
    }

    private fun decodeConfiguration(data: ByteArray): PairingConfiguration? {
        var encoding: PairingEncodingSpec? = null
        var role = PairingRole.UNKNOWN
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> encoding = decodeEncoding(reader.readBytes())
                2 -> role = PairingRole.from(reader.readVarint())
                else -> reader.skip(tag and 7)
            }
        }
        return encoding?.let { PairingConfiguration(it, role) }
    }

    private fun decodeEncoding(data: ByteArray): PairingEncodingSpec {
        var type = PairingEncodingType.UNKNOWN
        var length = 0
        val reader = ProtoReader(data)
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            when (tag ushr 3) {
                1 -> type = PairingEncodingType.from(reader.readVarint())
                2 -> length = reader.readVarint().toInt()
                else -> reader.skip(tag and 7)
            }
        }
        return PairingEncodingSpec(type, length)
    }

    private fun decodeSingleBytes(reader: ProtoReader, wantedField: Int): ByteArray? {
        var value: ByteArray? = null
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            if (tag ushr 3 == wantedField) {
                value = reader.readBytes()
            } else {
                reader.skip(tag and 7)
            }
        }
        return value
    }
}

/** PIN digest from the research notes; kept pure for the fixed test vector. */
object TvPairing {

    const val PIN_HEX_CHARS = 6
    private val PIN = Regex("^[0-9a-fA-F]{6}$")

    class BadPinException : Exception("PIN incorrecto")

    fun isValidPin(pin: String): Boolean = PIN.matches(pin)

    /**
     * SHA-256 over the minimal unsigned magnitudes of the client and server
     * RSA keys followed by the 2-byte nonce (pin[2..5]). Does not check the
     * first digest byte; [secretForPin] does.
     */
    fun computeDigest(pin: String, client: RSAPublicKey, server: RSAPublicKey): ByteArray {
        require(isValidPin(pin)) { "PIN inválido" }
        val nonce = byteArrayOf(
            pin.substring(2, 4).toInt(16).toByte(),
            pin.substring(4, 6).toInt(16).toByte(),
        )
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(magnitude(client.modulus))
        digest.update(magnitude(client.publicExponent))
        digest.update(magnitude(server.modulus))
        digest.update(magnitude(server.publicExponent))
        digest.update(nonce)
        return digest.digest()
    }

    /** The 32-byte secret to send, after checking the PIN's first byte locally. */
    fun secretForPin(pin: String, client: RSAPublicKey, server: RSAPublicKey): ByteArray {
        val digest = computeDigest(pin, client, server)
        val first = pin.substring(0, 2).toInt(16)
        if ((digest[0].toInt() and 0xFF) != first) throw BadPinException()
        return digest
    }

    /**
     * Minimal unsigned big-endian magnitude: drops the leading sign byte that
     * BigInteger emits. 65537 becomes `01 00 01`, never DER.
     */
    fun magnitude(value: BigInteger): ByteArray {
        val signed = value.abs().toByteArray()
        var start = 0
        while (start < signed.size - 1 && signed[start] == 0.toByte()) start++
        return signed.copyOfRange(start, signed.size)
    }
}
