package com.idupi.app.data.finance

import com.idupi.app.IduPiApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Persistence seam for the ledger; tests inject an in-memory store. */
interface FinanceLedgerStorage {
    suspend fun read(): FinanceLedger
    suspend fun write(ledger: FinanceLedger)
}

/**
 * App-private JSON file for the ledger (finance ledger S2).
 *
 * A missing or corrupt file reads as an empty ledger: losing a movement is
 * better than crashing the notification listener, which Android would then
 * disable. Writes go through a sibling temp file so a process kill mid-write
 * cannot leave half a document behind.
 */
class FileFinanceLedgerStorage(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) : FinanceLedgerStorage {

    override suspend fun read(): FinanceLedger = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext FinanceLedger()
        try {
            json.decodeFromString<FinanceLedger>(file.readText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never log content; the failure class is enough.
            FinanceLedger()
        }
    }

    override suspend fun write(ledger: FinanceLedger) = withContext(Dispatchers.IO) {
        val parent = file.parentFile
        parent?.mkdirs()
        val temp = File(parent, "${file.name}.tmp")
        temp.writeText(json.encodeToString(ledger))
        if (!temp.renameTo(file)) {
            file.writeText(temp.readText())
            temp.delete()
        }
    }
}

/**
 * On-phone ledger repository (finance ledger S2/S3).
 *
 * [FinanceLedgerPolicy] owns the dedupe and totals, [FinanceCategoryPolicy]
 * owns classification; this class only adds storage, the mutex that keeps the
 * listener and the screen from interleaving read-modify-write, and the cache
 * that avoids re-reading the file per operation.
 */
class FinanceLedgerRepository(
    private val storage: FinanceLedgerStorage,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {

    private val mutex = Mutex()
    private var cache: FinanceLedger? = null

    suspend fun snapshot(): FinanceLedger = mutex.withLock { current() }

    /**
     * Stores one parsed movement. Returns null when the same movement was
     * already stored inside the dedupe window.
     */
    suspend fun addCapture(parsed: ParsedFinanceTransaction): FinanceTransaction? = mutex.withLock {
        val ledger = current()
        val postedAt = parsed.postedAtMillis.takeIf { it > 0 } ?: clock()
        val candidate = parsed.copy(postedAtMillis = postedAt)
        if (FinanceLedgerPolicy.isDuplicate(ledger.transactions, candidate)) return@withLock null
        val transaction = FinanceTransaction(
            id = idFactory(),
            kind = candidate.kind,
            amountClp = candidate.amountClp,
            merchant = candidate.merchant.trim(),
            category = FinanceCategoryPolicy.classify(
                candidate.merchant,
                candidate.kind,
                ledger.merchantCategories,
            ),
            packageName = candidate.packageName,
            sourceLabel = candidate.sourceLabel,
            postedAtMillis = postedAt,
            cardLast4 = candidate.cardLast4,
            manual = false,
        )
        persist(ledger.copy(transactions = ledger.transactions + transaction))
        transaction
    }

    /** Owner-entered movement; never deduplicated against captures. */
    suspend fun addManual(
        kind: FinanceTransactionKind,
        amountClp: Long,
        merchant: String,
        postedAtMillis: Long = clock(),
        category: FinanceCategory? = null,
    ): FinanceTransaction? = mutex.withLock {
        if (amountClp <= 0) return@withLock null
        val ledger = current()
        val transaction = FinanceTransaction(
            id = idFactory(),
            kind = kind,
            amountClp = amountClp,
            merchant = merchant.trim(),
            category = category ?: FinanceCategoryPolicy.classify(
                merchant,
                kind,
                ledger.merchantCategories,
            ),
            postedAtMillis = postedAtMillis.takeIf { it > 0 } ?: clock(),
            manual = true,
        )
        persist(ledger.copy(transactions = ledger.transactions + transaction))
        transaction
    }

    /**
     * Changes one movement's category. With [applyToMerchant] the choice is
     * remembered for that merchant and applied to every movement already
     * stored with it ("siempre clasificar X como …").
     */
    suspend fun updateCategory(
        id: String,
        category: FinanceCategory,
        applyToMerchant: Boolean = false,
    ): Boolean = mutex.withLock {
        val ledger = current()
        val target = ledger.transactions.firstOrNull { it.id == id } ?: return@withLock false
        var transactions = ledger.transactions.map {
            if (it.id == id) it.copy(category = category) else it
        }
        var overrides = ledger.merchantCategories
        if (applyToMerchant) {
            val key = FinanceCategoryPolicy.normalize(target.merchant)
            if (key.isNotEmpty()) {
                overrides = overrides + (key to category.name)
                transactions = transactions.map {
                    if (FinanceCategoryPolicy.normalize(it.merchant) == key) {
                        it.copy(category = category)
                    } else {
                        it
                    }
                }
            }
        }
        persist(ledger.copy(transactions = transactions, merchantCategories = overrides))
        true
    }

    suspend fun updateAmount(id: String, amountClp: Long): Boolean = mutex.withLock {
        if (amountClp <= 0) return@withLock false
        val ledger = current()
        if (ledger.transactions.none { it.id == id }) return@withLock false
        persist(
            ledger.copy(
                transactions = ledger.transactions.map {
                    if (it.id == id) it.copy(amountClp = amountClp) else it
                },
            ),
        )
        true
    }

    suspend fun delete(id: String): Boolean = mutex.withLock {
        val ledger = current()
        val remaining = ledger.transactions.filterNot { it.id == id }
        if (remaining.size == ledger.transactions.size) return@withLock false
        persist(ledger.copy(transactions = remaining))
        true
    }

    private suspend fun current(): FinanceLedger {
        cache?.let { return it }
        val stored = storage.read()
        cache = stored
        return stored
    }

    private suspend fun persist(ledger: FinanceLedger) {
        storage.write(ledger)
        cache = ledger
    }
}

/**
 * Process-wide ledger used by the listener and the screen. The file lives under
 * `noBackupFilesDir`, which is app-private and never uploaded by Android's
 * backup, and is created lazily on first use.
 */
object FinanceLedgerProvider {

    const val FILE_NAME = "finance-ledger.json"

    private val repository: FinanceLedgerRepository by lazy {
        FinanceLedgerRepository(
            FileFinanceLedgerStorage(File(IduPiApp.instance.noBackupFilesDir, FILE_NAME)),
        )
    }

    fun get(): FinanceLedgerRepository = repository
}
