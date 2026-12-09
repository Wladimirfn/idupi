package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.domain.model.UpdateItem
import com.idupi.app.domain.model.UpdateJob
import com.idupi.app.domain.model.UpdateNotes
import com.idupi.app.domain.model.UpdateSummary
import com.idupi.app.domain.model.UpdatesFeed
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * State for the phone's Actualizaciones screen (updates-inbox T5, S7/S8/S9).
 *
 * Pull only, no push (S7 decision): while the screen is visible the feed is
 * polled every [POLL_INTERVAL_MS], and an apply job every [JOB_POLL_INTERVAL_MS]
 * while it runs. A slower app-level watcher ([WATCH_INTERVAL_MS]) runs while
 * AppNavigation is composed so the drawer entry "Actualizaciones" can appear
 * with its count without the owner opening the screen (S8: "nothing shows when
 * everything is current").
 *
 * The phone never installs anything: [apply] asks the server for a job (S4),
 * shows the per-item verdict, surfaces the awaiting-confirmation items for the
 * owner to confirm, and re-reads the feed when the job ends.
 *
 * All intervals are constructor parameters so unit tests can drive virtual
 * time instead of waiting real minutes.
 */
class UpdatesViewModel(
    private val clientSource: IduPiClientSource = IduPiClientProvider,
    private val pollIntervalMillis: Long = POLL_INTERVAL_MS,
    private val jobPollIntervalMillis: Long = JOB_POLL_INTERVAL_MS,
    private val summaryPollIntervalMillis: Long = SUMMARY_POLL_INTERVAL_MS,
    private val watchIntervalMillis: Long = WATCH_INTERVAL_MS,
) : ViewModel() {

    private val client get() = clientSource.client

    private val _feed = MutableStateFlow(UpdatesFeed())
    val feed: StateFlow<UpdatesFeed> = _feed.asStateFlow()

    /** Rows that need attention: update available or broken (S8). */
    private val _items = MutableStateFlow<List<UpdateItem>>(emptyList())
    val items: StateFlow<List<UpdateItem>> = _items.asStateFlow()

    /** Drawer badge; 0 hides the drawer entry. */
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** False until the PC answered at least once; an empty feed without it is not "al día". */
    private val _hasLoaded = MutableStateFlow(false)
    val hasLoaded: StateFlow<Boolean> = _hasLoaded.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    /** Owner-visible short line (409/429, job finished, notes failed…). */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** null until the PC answered; the switch is disabled meanwhile. */
    private val _autoUpdate = MutableStateFlow<Boolean?>(null)
    val autoUpdate: StateFlow<Boolean?> = _autoUpdate.asStateFlow()

    private val _savingSettings = MutableStateFlow(false)
    val savingSettings: StateFlow<Boolean> = _savingSettings.asStateFlow()

    private val _notes = MutableStateFlow<Map<String, UpdateNotes>>(emptyMap())
    val notes: StateFlow<Map<String, UpdateNotes>> = _notes.asStateFlow()

    private val _notesLoading = MutableStateFlow<Set<String>>(emptySet())
    val notesLoading: StateFlow<Set<String>> = _notesLoading.asStateFlow()

    private val _summaries = MutableStateFlow<Map<String, UpdateSummary>>(emptyMap())
    val summaries: StateFlow<Map<String, UpdateSummary>> = _summaries.asStateFlow()

    private val _summariesLoading = MutableStateFlow<Set<String>>(emptySet())
    val summariesLoading: StateFlow<Set<String>> = _summariesLoading.asStateFlow()

    /** The current (or last) apply job; kept after it ends so verdicts stay. */
    private val _job = MutableStateFlow<UpdateJob?>(null)
    val job: StateFlow<UpdateJob?> = _job.asStateFlow()

    private val _isApplying = MutableStateFlow(false)
    val isApplying: StateFlow<Boolean> = _isApplying.asStateFlow()

    private var pollingJob: Job? = null
    private var watchingJob: Job? = null
    private val summaryJobs = mutableMapOf<String, Job>()

    // --- Polling / watching ----------------------------------------------

    /**
     * Tied to the screen's composition, like Alertas: an immediate load, then
     * one GET every [pollIntervalMillis]. Poll failures stay silent — the PC
     * may simply be off and the last feed is still the best information.
     */
    fun startPolling() {
        if (pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            loadNow(reportErrors = !_hasLoaded.value, showLoading = _items.value.isEmpty())
            if (_autoUpdate.value == null) loadSettingsNow()
            while (isActive) {
                delay(pollIntervalMillis)
                loadNow(reportErrors = false, showLoading = false)
            }
        }
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    /**
     * App-level watcher for the drawer entry: the count must exist before the
     * owner opens the screen. 15 min is enough because this is an inbox, not a
     * live feed; opening the screen polls every minute.
     */
    fun startWatching() {
        if (watchingJob?.isActive == true) return
        watchingJob = viewModelScope.launch {
            loadNow(reportErrors = false, showLoading = false)
            while (isActive) {
                delay(watchIntervalMillis)
                loadNow(reportErrors = false, showLoading = false)
            }
        }
    }

    fun stopWatching() {
        watchingJob?.cancel()
        watchingJob = null
    }

    // --- Feed -------------------------------------------------------------

    /** One explicit load outside the poll; used by the screen on entry. */
    fun fetchNow() {
        viewModelScope.launch {
            loadNow(reportErrors = !_hasLoaded.value, showLoading = _items.value.isEmpty())
        }
    }

    /** "Buscar actualizaciones": asks the PC to refresh its cached feed. */
    fun refresh() {
        if (_isRefreshing.value) return
        _isRefreshing.value = true
        viewModelScope.launch {
            try {
                publishFeed(client.refreshUpdates())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "updates refresh failed: ${e.javaClass.simpleName}")
                _errorMessage.value = feedErrorMessage(e, REFRESH_FAILED)
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearMessage() {
        _message.value = null
    }

    private suspend fun loadNow(reportErrors: Boolean, showLoading: Boolean) {
        if (showLoading) _isLoading.value = true
        try {
            publishFeed(client.getUpdates())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "updates load failed: ${e.javaClass.simpleName}")
            if (reportErrors) {
                _errorMessage.value = feedErrorMessage(e, LOAD_FAILED)
            }
        } finally {
            if (showLoading) _isLoading.value = false
        }
    }

    private fun publishFeed(feed: UpdatesFeed) {
        _feed.value = feed
        _items.value = feed.inboxItems
        _count.value = feed.inboxCount
        _hasLoaded.value = true
    }

    // --- Settings ---------------------------------------------------------

    /** Loads `{autoUpdate}`; the switch stays disabled until this answers. */
    fun loadSettings() {
        viewModelScope.launch { loadSettingsNow() }
    }

    private suspend fun loadSettingsNow() {
        try {
            _autoUpdate.value = client.getUpdatesSettings().autoUpdate
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "updates settings load failed: ${e.javaClass.simpleName}")
        }
    }

    fun setAutoUpdate(enabled: Boolean) {
        if (_savingSettings.value) return
        _savingSettings.value = true
        viewModelScope.launch {
            try {
                _autoUpdate.value = client.setUpdatesSettings(enabled).autoUpdate
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "updates settings save failed: ${e.javaClass.simpleName}")
                _message.value = SETTINGS_FAILED
            } finally {
                _savingSettings.value = false
            }
        }
    }

    // --- Notes ------------------------------------------------------------

    /** "Ver novedades": cached per id for the life of this ViewModel. */
    fun loadNotes(id: String) {
        if (id.isBlank()) return
        if (_notes.value.containsKey(id)) return
        if (id in _notesLoading.value) return
        _notesLoading.update { it + id }
        viewModelScope.launch {
            try {
                val notes = client.getUpdateNotes(id)
                _notes.update { it + (id to notes) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "update notes failed: ${e.javaClass.simpleName}")
                _message.value = NOTES_FAILED
            } finally {
                _notesLoading.update { it - id }
            }
        }
    }

    // --- Summary ----------------------------------------------------------

    /**
     * "Resumir": POST starts the agent summary on the PC, then GET is polled
     * every [summaryPollIntervalMillis] until ready or failed (S3).
     */
    fun requestSummary(id: String) {
        if (id.isBlank() || summaryJobs.containsKey(id)) return
        summaryJobs[id] = viewModelScope.launch {
            _summariesLoading.update { it + id }
            try {
                val started = client.requestUpdateSummary(id)
                _summaries.update { it + (id to started) }
                pollSummary(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "update summary failed: ${e.javaClass.simpleName}")
                _summaries.update {
                    it + (id to UpdateSummary(
                        status = UpdateSummary.STATUS_FAILED,
                        error = e.localizedMessage,
                    ))
                }
                _message.value = SUMMARY_FAILED
            } finally {
                _summariesLoading.update { it - id }
                summaryJobs.remove(id)
            }
        }
    }

    private suspend fun pollSummary(id: String) {
        while (currentCoroutineContext().isActive) {
            val current = _summaries.value[id] ?: return
            if (!current.isPending) return
            delay(summaryPollIntervalMillis)
            val latest = client.getUpdateSummary(id)
            _summaries.update { it + (id to latest) }
        }
    }

    // --- Apply job (S4/S7) -----------------------------------------------

    /**
     * Starts one server-side job for [ids]. The sign-in here IS the owner's
     * approval; a `review` verdict still parks the item until [confirm].
     */
    fun apply(ids: List<String>) {
        val unique = ids.filter { it.isNotBlank() }.distinct()
        if (unique.isEmpty() || _isApplying.value) return
        // A job parked in awaiting_confirmation is still holding its ids: a new
        // apply would replace the card and hide the owner's Confirmar button.
        if (_job.value?.isAwaitingConfirmation == true) {
            _message.value = CONFIRM_FIRST
            return
        }
        _isApplying.value = true
        _message.value = null
        viewModelScope.launch {
            try {
                val jobId = client.applyUpdates(unique)
                _job.value = UpdateJob(id = jobId, status = UpdateJob.STATUS_RUNNING)
                pollJob(jobId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "updates apply failed: ${e.javaClass.simpleName}")
                _message.value = applyErrorMessage(e)
            } finally {
                _isApplying.value = false
            }
        }
    }

    /**
     * Owner confirmation for the `awaiting_confirmation` items of [jobId].
     * The server answers the updated job, so polling resumes only while it is
     * still running.
     */
    fun confirm(jobId: String, ids: List<String>) {
        val unique = ids.filter { it.isNotBlank() }.distinct()
        if (jobId.isBlank() || unique.isEmpty() || _isApplying.value) return
        _isApplying.value = true
        viewModelScope.launch {
            try {
                val updated = client.confirmUpdateJob(jobId, unique)
                _job.value = updated
                when {
                    updated.isRunning -> pollJob(jobId)
                    updated.isFinished -> loadNow(reportErrors = false, showLoading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "updates confirm failed: ${e.javaClass.simpleName}")
                _message.value = CONFIRM_FAILED
            } finally {
                _isApplying.value = false
            }
        }
    }

    /** Ids of the current job still waiting for the owner's confirmation. */
    fun awaitingConfirmationIds(): List<String> =
        _job.value?.awaitingConfirmationIds() ?: emptyList()

    fun confirmAllAwaiting() {
        val job = _job.value ?: return
        confirm(job.id, job.awaitingConfirmationIds())
    }

    fun clearJob() {
        _job.value = null
    }

    private suspend fun pollJob(jobId: String) {
        while (currentCoroutineContext().isActive) {
            delay(jobPollIntervalMillis)
            val latest = client.getUpdateJob(jobId)
            _job.value = latest
            when (latest.status) {
                UpdateJob.STATUS_RUNNING -> Unit
                // Nothing changes until the owner confirms: no point polling.
                UpdateJob.STATUS_AWAITING_CONFIRMATION -> return
                else -> {
                    loadNow(reportErrors = false, showLoading = false)
                    _message.value = JOB_FINISHED
                    return
                }
            }
        }
    }

    // --- Copy -------------------------------------------------------------

    private fun applyErrorMessage(error: Exception): String {
        val code = (error as? IduPiHttpException)?.code
        return when (code) {
            "UPDATES_ALREADY_ACTIVE" -> APPLY_ALREADY_ACTIVE
            "UPDATES_TOO_MANY_JOBS" -> APPLY_TOO_MANY
            "UPDATE_NOT_FOUND" -> APPLY_NOT_IN_FEED
            else -> APPLY_FAILED
        }
    }

    private fun feedErrorMessage(error: Exception, fallback: String): String {
        val code = (error as? IduPiHttpException)?.code
        return when (code) {
            "UPDATES_ALREADY_ACTIVE" -> REFRESH_ALREADY_ACTIVE
            "UPDATES_TOO_MANY_JOBS" -> APPLY_TOO_MANY
            else -> fallback
        }
    }

    companion object {
        private const val TAG = "UpdatesViewModel"

        const val POLL_INTERVAL_MS = 60_000L
        const val JOB_POLL_INTERVAL_MS = 2_000L
        const val SUMMARY_POLL_INTERVAL_MS = 2_000L
        const val WATCH_INTERVAL_MS = 15 * 60_000L

        const val LOAD_FAILED = "No se pudo cargar la lista de actualizaciones."
        const val REFRESH_FAILED = "No se pudieron buscar actualizaciones."
        const val REFRESH_ALREADY_ACTIVE = "Ya hay una actualización en curso en el PC."
        const val SETTINGS_FAILED = "No se pudo guardar el ajuste."
        const val NOTES_FAILED = "No se pudieron cargar las novedades."
        const val SUMMARY_FAILED = "No se pudo resumir la actualización."
        const val APPLY_ALREADY_ACTIVE = "Ya hay una actualización en curso para ese elemento."
        const val APPLY_TOO_MANY = "Hay demasiadas actualizaciones en curso. Espera a que terminen."
        const val APPLY_NOT_IN_FEED = "Ese elemento ya no está en la lista."
        const val APPLY_FAILED = "No se pudo iniciar la actualización."
        const val CONFIRM_FAILED = "No se pudo confirmar la actualización."
        const val CONFIRM_FIRST = "Confirma la actualización pendiente antes de iniciar otra."
        const val JOB_FINISHED = "Actualización terminada."
    }
}
