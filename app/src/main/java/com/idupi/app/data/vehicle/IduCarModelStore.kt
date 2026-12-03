package com.idupi.app.data.vehicle

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File

sealed interface IduCarModelImportResult {
    data class Success(val bytes: Int, val triangles: Int) : IduCarModelImportResult
    data class Failure(
        val problem: IduCarGlbProblem,
        val triangles: Int? = null,
    ) : IduCarModelImportResult
}

/**
 * Runtime-only storage for the owner's imported car model (A5). The GLB lives
 * in app-private `filesDir/iducar/`, is never put in assets/res, and is
 * validated with [IduCarGlbValidator] before it replaces the previous file.
 */
object IduCarModelStore {

    private const val DIR = "iducar"
    private const val FILE = "car-model.glb"
    private const val TEMP = "car-model.glb.tmp"

    fun file(context: Context): File = File(File(context.filesDir, DIR), FILE)

    fun exists(context: Context): Boolean = file(context).isFile

    fun sizeBytes(context: Context): Long = file(context).length()

    fun remove(context: Context): Boolean {
        val file = file(context)
        return runCatching { file.delete() }.getOrDefault(false)
    }

    fun import(context: Context, uri: Uri): IduCarModelImportResult {
        val bytes = runCatching { readCapped(context, uri) }.getOrNull()
            ?: return IduCarModelImportResult.Failure(IduCarGlbProblem.NOT_GLB)
        val validation = IduCarGlbValidator.inspect(bytes)
        return when (validation) {
            is IduCarGlbValidation.Invalid -> IduCarModelImportResult.Failure(
                validation.problem,
                validation.triangles,
            )
            is IduCarGlbValidation.Valid -> {
                val written = runCatching { writeAtomically(context, bytes) }.isSuccess
                if (!written) {
                    IduCarModelImportResult.Failure(IduCarGlbProblem.TRUNCATED)
                } else {
                    IduCarModelImportResult.Success(validation.bytes, validation.triangles)
                }
            }
        }
    }

    private fun readCapped(context: Context, uri: Uri): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: error("could not open the picked model")
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                val room = IduCarGlbValidator.MAX_BYTES + 1 - total
                if (room <= 0) break
                val take = minOf(read, room)
                total += take
                output.write(buffer, 0, take)
                if (total > IduCarGlbValidator.MAX_BYTES) break
            }
            // The validator turns the MAX+1 sample into TOO_LARGE.
            return output.toByteArray()
        }
    }

    private fun writeAtomically(context: Context, bytes: ByteArray) {
        val directory = File(context.filesDir, DIR).apply { mkdirs() }
        val target = File(directory, FILE)
        val temp = File(directory, TEMP)
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) error("could not store the model")
        }
    }
}
