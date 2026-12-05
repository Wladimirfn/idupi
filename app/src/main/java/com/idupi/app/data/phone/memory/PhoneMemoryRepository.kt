package com.idupi.app.data.phone.memory

import android.content.Context
import android.util.Log
import com.idupi.app.IduPiApp
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Atomic on-device persistence for the owner's active bubble conversation
 * (with rolling compaction) and Engram-style long-term personal memory.
 *
 * Stored privately under `filesDir/bubble-memory/state.json` so memories and
 * chat history survive app restarts and reboots without needing internet or PC.
 */
class PhoneMemoryRepository(
    private val storageFile: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString().replace("-", "").take(12) },
    /** R10c: current vehicle summary; null/blank means the prompt gets none. */
    private val vehicleContextProvider: () -> String? = {
        com.idupi.app.data.vehicle.VehicleAgentContextProvider.currentOrNull()
    },
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    @Volatile
    private var cached: PhoneMemorySnapshot? = null

    fun snapshot(): PhoneMemorySnapshot = synchronized(lock) { loadLocked() }

    fun conversationId(): String = synchronized(lock) { loadLocked().conversation.conversationId }

    fun recordTurn(
        user: String,
        assistant: String,
        source: String,
        expectedConversationId: String? = null,
    ): ConversationState = synchronized(lock) {
        val current = loadLocked()
        if (expectedConversationId != null &&
            current.conversation.conversationId != expectedConversationId
        ) {
            return@synchronized current.conversation
        }
        val now = nowMillis()
        val nextConversation = PhoneMemoryPolicy.appendTurnAndCompact(
            state = current.conversation,
            user = user,
            assistant = assistant,
            source = source,
            nowMillis = now,
        )
        val implicitSave = PhoneMemoryPolicy.extractImplicitMemory(
            rawPrompt = user,
            previousTurns = current.conversation.turns,
        )
        val nextMemories = if (implicitSave != null) {
            PhoneMemoryPolicy.upsertMemory(
                memories = current.memories,
                topicKey = implicitSave.topicKey,
                content = implicitSave.content,
                category = implicitSave.category,
                pinned = implicitSave.pinned,
                nowMillis = now,
                newId = { "mem-${idGenerator()}" },
            )
        } else {
            current.memories
        }
        val next = current.copy(conversation = nextConversation, memories = nextMemories)
        persistLocked(next)
        if (implicitSave != null) {
            Log.i(TAG, "captured implicit phone memory (total=${nextMemories.size})")
        }
        nextConversation
    }

    fun compactConversationNow(): ConversationState = synchronized(lock) {
        val current = loadLocked()
        val compacted = PhoneMemoryPolicy.compactIfNeeded(
            state = current.conversation,
            force = true,
            nowMillis = nowMillis(),
        )
        val next = current.copy(conversation = compacted)
        persistLocked(next)
        compacted
    }

    fun startNewConversation(): ConversationState = synchronized(lock) {
        val current = loadLocked()
        val fresh = PhoneMemoryPolicy.startNewConversation(
            conversationId = "conv-${idGenerator()}",
            nowMillis = nowMillis(),
        )
        val next = current.copy(conversation = fresh)
        persistLocked(next)
        fresh
    }

    fun saveMemory(
        content: String,
        topicKey: String,
        category: String = PhoneMemoryEntry.CATEGORY_NOTE,
        pinned: Boolean = true,
    ): List<PhoneMemoryEntry> = synchronized(lock) {
        val current = loadLocked()
        val updated = PhoneMemoryPolicy.upsertMemory(
            memories = current.memories,
            topicKey = topicKey,
            content = content,
            category = category,
            pinned = pinned,
            nowMillis = nowMillis(),
            newId = { "mem-${idGenerator()}" },
        )
        persistLocked(current.copy(memories = updated))
        Log.i(TAG, "saved phone memory (total=${updated.size})")
        updated
    }

    /** Atomically upserts multiple assistant-extracted durable memories in one disk write. */
    fun saveMemories(items: List<MemoryCommand.Save>): List<PhoneMemoryEntry> = synchronized(lock) {
        val current = loadLocked()
        if (items.isEmpty()) return@synchronized current.memories
        val now = nowMillis()
        var updated = current.memories
        for (item in items.take(PhoneMemoryPolicy.MAX_MODEL_MEMORIES_PER_TURN)) {
            updated = PhoneMemoryPolicy.upsertMemory(
                memories = updated,
                topicKey = item.topicKey,
                content = item.content,
                category = item.category,
                pinned = item.pinned,
                nowMillis = now,
                newId = { "mem-${idGenerator()}" },
            )
        }
        persistLocked(current.copy(memories = updated))
        Log.i(TAG, "saved model-extracted phone memories (+${items.size}, total=${updated.size})")
        updated
    }

    fun recallMemories(query: String?): List<PhoneMemoryEntry> = synchronized(lock) {
        val all = loadLocked().memories
        if (query.isNullOrBlank()) {
            all.sortedByDescending { it.updatedAtMillis }.take(12)
        } else {
            PhoneMemoryPolicy.selectRelevantMemories(
                query = query,
                memories = all,
                maxItems = 8,
                maxChars = 1_600,
                requireMatch = true,
            )
        }
    }

    fun forgetMemories(query: String): Int = synchronized(lock) {
        val current = loadLocked()
        val (remaining, removed) = PhoneMemoryPolicy.deleteMatchingMemories(current.memories, query)
        if (removed > 0) {
            persistLocked(current.copy(memories = remaining))
        }
        removed
    }

    fun clearAllMemories(): Int = synchronized(lock) {
        val current = loadLocked()
        val count = current.memories.size
        if (count > 0) {
            persistLocked(current.copy(memories = emptyList()))
        }
        count
    }

    fun buildPromptContext(query: String): PromptMemoryContext = synchronized(lock) {
        val current = loadLocked()
        val relevant = PhoneMemoryPolicy.selectRelevantMemories(
            query = query,
            memories = current.memories,
        )
        PromptMemoryContext(
            conversationId = current.conversation.conversationId,
            compactedSummary = current.conversation.compactedSummary,
            recentTurns = current.conversation.turns.takeLast(PhoneMemoryPolicy.KEEP_RECENT_TURNS),
            relevantMemoriesText = PhoneMemoryPolicy.formatMemoriesForPrompt(relevant),
            vehicleContext = runCatching { vehicleContextProvider() }
                .getOrNull()
                ?.trim()
                .orEmpty(),
        )
    }

    private fun loadLocked(): PhoneMemorySnapshot {
        cached?.let { return it }
        var decodeFailed = false
        val loaded = runCatching {
            if (!storageFile.isFile) null
            else json.decodeFromString<PhoneMemorySnapshot>(storageFile.readText(Charsets.UTF_8))
        }.onFailure { error ->
            decodeFailed = true
            Log.w(TAG, "failed to load phone memory store: ${error.javaClass.simpleName}")
        }.getOrNull()

        if (decodeFailed && storageFile.isFile && storageFile.length() > 0L) {
            runCatching {
                val backup = File(storageFile.parentFile, "${storageFile.name}.corrupt")
                Files.copy(storageFile.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }

        val normalized = if (loaded != null && loaded.conversation.conversationId.isNotBlank()) {
            loaded
        } else {
            PhoneMemorySnapshot(
                conversation = PhoneMemoryPolicy.startNewConversation(
                    conversationId = "conv-${idGenerator()}",
                    nowMillis = nowMillis(),
                ),
                memories = loaded?.memories.orEmpty(),
            )
        }
        cached = normalized
        return normalized
    }

    private fun persistLocked(snapshot: PhoneMemorySnapshot) {
        val temp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        val persisted = runCatching {
            storageFile.parentFile?.mkdirs()
            val payload = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
            FileOutputStream(temp).use { out ->
                out.write(payload)
                out.flush()
                runCatching { out.fd.sync() }
            }
            try {
                Files.move(
                    temp.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            true
        }.onFailure { error ->
            runCatching { temp.delete() }
            Log.w(TAG, "failed to persist phone memory store: ${error.javaClass.simpleName}")
        }.getOrDefault(false)
        if (persisted) {
            cached = snapshot
        }
    }

    companion object {
        private const val TAG = "IdupiPhoneMemory"

        fun defaultFile(context: Context): File =
            File(File(context.applicationContext.filesDir, "bubble-memory"), "state.json")
    }
}

/** Process-wide holder for phone conversation + Engram-style persistent memory. */
object PhoneMemoryProvider {
    private val repository by lazy {
        PhoneMemoryRepository(PhoneMemoryRepository.defaultFile(IduPiApp.instance))
    }

    /** Returns null on plain JVM unit tests where [IduPiApp] has not started. */
    fun getOrNull(): PhoneMemoryRepository? = try {
        IduPiApp.instance
        repository
    } catch (_: UninitializedPropertyAccessException) {
        null
    }
}
