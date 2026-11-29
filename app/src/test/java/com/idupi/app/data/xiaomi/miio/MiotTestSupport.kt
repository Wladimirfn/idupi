package com.idupi.app.data.xiaomi.miio

import java.io.File
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Serves the bundled spec fixtures for a model, with an offline switch. */
internal class FakeMiotHttp(
    private val urnByModel: Map<String, String>,
    fixturesByUrn: Map<String, String>,
) : MiotHttp {

    private val list = """
        {"instances":[${urnByModel.entries.joinToString(",") { (model, urn) ->
            """{"model":"$model","version":1,"type":"$urn","ts":1527766827}"""
        }}]}
    """.trimIndent()

    private val fixtures = fixturesByUrn.mapValues { (_, name) -> fixtureText(name) }

    val requests = mutableListOf<String>()
    var fail = false

    override suspend fun get(url: String): String? {
        requests += url
        if (fail) return null
        return when {
            url.contains("instances?status=released") -> list
            url.contains("/instance?type=") -> fixtures[url.substringAfter("/instance?type=")]
            else -> null
        }
    }

    companion object {
        fun fixtureText(name: String): String =
            requireNotNull(FakeMiotHttp::class.java.getResourceAsStream("/miot/$name.json")) {
                "missing fixture $name"
            }.readBytes().decodeToString()
    }
}

/** Scripted [MiioControl]; every write and action is recorded. */
internal class FakeMiioControl(
    var helloResult: MiioResult<MiioHello> = MiioResult.Ok(MiioHello(0x12345678L, 0x1000L)),
    val values: MutableMap<String, JsonElement> = mutableMapOf(),
    var readError: MiioResult<*>? = null,
    var writeError: MiioResult<*>? = null,
    var actionError: MiioResult<*>? = null,
) : MiioControl {

    val writes = mutableListOf<MiioPropertyWrite>()
    val actions = mutableListOf<MiioActionCall>()
    val reads = mutableListOf<List<MiioPropertyKey>>()
    var hellos = 0

    override suspend fun hello(): MiioResult<MiioHello> {
        hellos++
        return helloResult
    }

    override suspend fun info(): MiioResult<MiioDeviceInfo> =
        MiioResult.Ok(MiioDeviceInfo(model = "zhimi.airp.mb5"))

    @Suppress("UNCHECKED_CAST")
    override suspend fun getProperties(
        keys: List<MiioPropertyKey>,
    ): MiioResult<List<MiioPropertyValue>> {
        reads += keys
        readError?.let { return it as MiioResult<List<MiioPropertyValue>> }
        return MiioResult.Ok(
            keys.map { key ->
                MiioPropertyValue(
                    siid = key.siid,
                    piid = key.piid,
                    code = 0,
                    value = values["${key.siid}.${key.piid}"],
                )
            },
        )
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun setProperties(
        writes: List<MiioPropertyWrite>,
    ): MiioResult<List<MiioPropertyValue>> {
        writeError?.let { return it as MiioResult<List<MiioPropertyValue>> }
        this.writes += writes
        for (write in writes) values["${write.siid}.${write.piid}"] = write.value
        return MiioResult.Ok(
            writes.map {
                MiioPropertyValue(it.siid, it.piid, 0, it.value)
            },
        )
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun action(call: MiioActionCall): MiioResult<Unit> {
        actionError?.let { return it as MiioResult<Unit> }
        actions += call
        return MiioResult.Ok(Unit)
    }
}

internal fun tempCacheDir(prefix: String = "miot"): File =
    java.nio.file.Files.createTempDirectory(prefix).toFile()

internal fun bool(value: Boolean): JsonElement = JsonPrimitive(value)

internal fun number(value: Number): JsonElement = JsonPrimitive(value)
