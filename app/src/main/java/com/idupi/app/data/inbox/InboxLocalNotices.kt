package com.idupi.app.data.inbox

import android.util.AtomicFile
import com.idupi.app.IduPiApp
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import com.idupi.app.domain.model.InboxItemStatus
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val LOCAL_PREFIX = "local:"
internal const val LOCAL_AI_CATEGORY = "on_device"
private const val MAX_NOTICES = 500
private const val MAX_DISMISSED = 4096
private const val MAX_CAPTURE_KEY = 400
private const val MAX_CAPTURE_TEXT = 4000

internal fun InboxItem.isLocalNotice(): Boolean = id.startsWith(LOCAL_PREFIX)

/** Android can update the same key with different text. Match the server's dedupe pair. */
internal fun InboxItem.noticeIdentity(): String {
    if (isLocalNotice()) return id
    if (notificationKey.isBlank() || text.isBlank()) return id
    return captureIdentity(notificationKey, text)
}

internal fun CapturedMessage.noticeIdentity(): String = captureIdentity(notificationKey, text)

private fun captureIdentity(notificationKey: String, text: String): String {
    val key = notificationKey.take(MAX_CAPTURE_KEY)
    val bytes = "${key.length}:$key${text.trim().take(MAX_CAPTURE_TEXT)}".toByteArray()
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
    return buildString(LOCAL_PREFIX.length + hash.size * 2) {
        append(LOCAL_PREFIX)
        for (byte in hash) {
            val value = byte.toInt() and 255
            append("0123456789abcdef"[value shr 4])
            append("0123456789abcdef"[value and 15])
        }
    }
}

@Serializable
data class InboxLocalNoticeState(
    val items: List<InboxItem> = emptyList(),
    val dismissed: Set<String> = emptySet(),
    val revision: Long = 0,
) {
    fun isDismissed(item: InboxItem): Boolean =
        item.id in dismissed || item.noticeIdentity() in dismissed

    fun isDismissed(capture: CapturedMessage): Boolean = capture.noticeIdentity() in dismissed

    fun isDismissed(upload: PendingInboxUpload): Boolean =
        captureIdentity(upload.notificationKey, upload.text) in dismissed

    fun merge(remote: List<InboxItem>): List<InboxItem> =
        (remote + items).distinctBy { it.noticeIdentity() }.map { merged ->
            // B4: the phone may have flagged this capture as a promotion before
            // the PC agreed; the local flag survives the merge.
            val localPromotion = items.firstOrNull {
                it.noticeIdentity() == merged.noticeIdentity()
            }?.promotion == true
            if (localPromotion) merged.copy(promotion = true) else merged
        }.filter {
            it.state == InboxItemState.OPEN && !isDismissed(it)
        }
}

interface InboxLocalNoticeStorage {
    suspend fun read(): InboxLocalNoticeState
    suspend fun write(state: InboxLocalNoticeState)
}

/** Notification text stays app-private and is excluded from Android backups. */
private class AtomicInboxNoticeStorage(file: File) : InboxLocalNoticeStorage {
    private val file = AtomicFile(file)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(): InboxLocalNoticeState = withContext(Dispatchers.IO) {
        try {
            json.decodeFromString<InboxLocalNoticeState>(file.readFully().decodeToString())
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists()) throw missing
            InboxLocalNoticeState()
        }
    }

    override suspend fun write(state: InboxLocalNoticeState) = withContext(Dispatchers.IO) {
        val bytes = json.encodeToString(InboxLocalNoticeState.serializer(), state).encodeToByteArray()
        val output = file.startWrite()
        try {
            output.write(bytes)
            output.fd.sync()
            file.finishWrite(output)
            // AtomicFile may log a failed rename instead of propagating it.
            check(file.readFully().contentEquals(bytes)) { "Could not save the inbox" }
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }
}

/** Serializes capture, enrichment and dismissals; never publishes a failed write. */
class InboxLocalNotices(private val storage: InboxLocalNoticeStorage) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<InboxLocalNoticeState?>(null)
    val state = current.asStateFlow()

    suspend fun load(): InboxLocalNoticeState = mutex.withLock { read() }

    suspend fun canUpload(capture: CapturedMessage): Boolean =
        !(current.value ?: load()).isDismissed(capture)

    suspend fun canUpload(entry: PendingInboxUpload): Boolean =
        !(current.value ?: load()).isDismissed(entry)

    suspend fun conversationItems(key: String): List<InboxItem> {
        val target = InboxConversationNormalizer.normalizeCompositeKey(key)
        return load().items.filter { InboxConversationNormalizer.matchKey(it.app, it.conversation) == target }
    }

    suspend fun record(capture: CapturedMessage): Boolean = mutex.withLock {
        if (capture.fromOwner || capture.notificationKey.isBlank()) return@withLock false
        val raw = InboxItem(
            app = capture.app,
            appLabel = capture.appLabel,
            packageName = capture.packageName,
            sender = capture.sender,
            conversation = capture.conversation,
            text = capture.text.trim().take(MAX_CAPTURE_TEXT),
            postedAt = capture.postedAt,
            notificationKey = capture.notificationKey.take(MAX_CAPTURE_KEY),
            isGroup = capture.isGroup,
            promotion = capture.promotion,
        )
        val item = raw.copy(id = capture.noticeIdentity())
        val before = read()
        if (before.isDismissed(item)) return@withLock false
        if (before.items.none { it.noticeIdentity() == item.id }) {
            save(before, before.copy(items = (before.items + item).takeLast(MAX_NOTICES)))
        }
        true
    }

    /** A partial server page only replaces explicitly matched captures, never evicts local ones. */
    suspend fun reconcile(remote: List<InboxItem>): InboxLocalNoticeState = mutex.withLock {
        val before = read()
        val byIdentity = remote.associateBy { it.noticeIdentity() }
        val byId = remote.associateBy { it.id }
        val closed = mutableListOf<InboxItem>()
        val updated = before.items.mapNotNull { item ->
            val match = byId[item.id] ?: byIdentity[item.noticeIdentity()] ?: return@mapNotNull item
            if (match.state != InboxItemState.OPEN || before.isDismissed(match)) {
                closed += item
                closed += match
                null
            } else {
                // Keep the original posted time for the bubble's stable capture
                // order and the phone's own promotion flag until the PC agrees.
                match.copy(
                    postedAt = item.postedAt ?: match.postedAt,
                    promotion = match.promotion || item.promotion,
                )
            }
        }
        val after = before.copy(items = updated).without(closed)
        save(before, after)
    }

    suspend fun dismissAll(remote: List<InboxItem>) = mutex.withLock {
        val before = read()
        val after = before.without(before.items + remote)
        save(before, after)
    }

    suspend fun dismiss(items: List<InboxItem>): InboxLocalNoticeState = mutex.withLock {
        val before = read()
        save(before, before.without(items))
    }

    /**
     * Attaches an on-device offline AI analysis to a still-local notice.
     * Never overwrites a notice that was already dismissed or reconciled with
     * the PC server's richer item.
     */
    suspend fun applyLocalAnalysis(
        itemId: String,
        summary: String,
        importance: String?,
        suggestedReply: String,
    ): InboxLocalNoticeState? = mutex.withLock {
        if (itemId.isBlank() || summary.isBlank()) return@withLock null
        val before = read()
        var matched = false
        val updated = before.items.map { item ->
            if (item.id == itemId && item.isLocalNotice() && !before.isDismissed(item)) {
                matched = true
                item.copy(
                    status = InboxItemStatus.READY,
                    summary = summary.trim(),
                    importance = importance?.takeIf { it.isNotBlank() } ?: item.importance,
                    suggestedReply = suggestedReply.trim(),
                    category = LOCAL_AI_CATEGORY,
                )
            } else {
                item
            }
        }
        if (!matched) return@withLock null
        save(before, before.copy(items = updated))
    }

    private fun InboxLocalNoticeState.without(rows: List<InboxItem>): InboxLocalNoticeState {
        if (rows.isEmpty()) return this
        val keys = rows.flatMap { listOf(it.id, it.noticeIdentity()) }.filter { it.isNotBlank() }.toSet()
        val kept = items.filterNot { it.id in keys || it.noticeIdentity() in keys }
        return copy(items = kept, dismissed = ((dismissed - keys) + keys).toList().takeLast(MAX_DISMISSED).toSet())
    }

    private suspend fun read(): InboxLocalNoticeState =
        current.value ?: storage.read().also { current.value = it }

    private suspend fun save(before: InboxLocalNoticeState, after: InboxLocalNoticeState): InboxLocalNoticeState {
        if (before == after) return before
        val saved = after.copy(revision = before.revision + 1)
        storage.write(saved)
        current.value = saved
        return saved
    }
}

object InboxLocalNoticesProvider {
    val notices: InboxLocalNotices by lazy {
        InboxLocalNotices(AtomicInboxNoticeStorage(File(IduPiApp.instance.noBackupFilesDir, "inbox-notices.json")))
    }

    fun getOrNull(): InboxLocalNotices? = try {
        notices
    } catch (_: UninitializedPropertyAccessException) {
        null
    }
}

/** Keep server-backed operations usable even if local storage is unavailable. */
internal suspend fun InboxLocalNotices.reconcileSafely(remote: List<InboxItem>): InboxLocalNoticeState? =
    try {
        reconcile(remote)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        state.value
    }
