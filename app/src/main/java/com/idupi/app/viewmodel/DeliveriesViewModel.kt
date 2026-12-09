package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.IduPiApp
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.install.AndroidDeliveryFileOpener
import com.idupi.app.data.install.ApkInstaller
import com.idupi.app.data.install.DeliveryActionOutcome
import com.idupi.app.data.install.DeliveryFileOpener
import com.idupi.app.data.install.DeliveryFileSaver
import com.idupi.app.data.install.DeliverySavedState
import com.idupi.app.data.install.DeliverySavedStore
import com.idupi.app.data.install.InstallOutcome
import com.idupi.app.data.install.InstallResultStore
import com.idupi.app.data.install.MediaStoreDeliveryFileSaver
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.data.install.PackageInstallerApkInstaller
import com.idupi.app.data.install.UnavailableApkInstaller
import com.idupi.app.domain.model.DeliveryInfo
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Per-row install state shown by the deliveries list. */
sealed interface DeliveryInstallState {
    data object Idle : DeliveryInstallState

    /** [progress] is 0..1, or `null` when the delivery did not report a size. */
    data class Downloading(val progress: Float?) : DeliveryInstallState

    /** Session committed; the system dialog / install is in flight. */
    data object Installing : DeliveryInstallState

    data object Installed : DeliveryInstallState

    data class Failed(val message: String) : DeliveryInstallState
}

/**
 * Per-row file state for a delivery that can be kept in Downloads/IDUPI.
 * File deliveries always can; APK rows keep "Instalar" and also save/share
 * the same way so the owner may publish the APK later.
 */
sealed interface DeliveryFileState {
    data object Idle : DeliveryFileState

    /** [progress] is 0..1, or `null` when the delivery did not report a size. */
    data class Saving(val progress: Float?) : DeliveryFileState

    /** [uri] is the content URI in Downloads/IDUPI. */
    data class Saved(val uri: String) : DeliveryFileState

    data class Failed(val message: String) : DeliveryFileState
}

/**
 * State for the Entregas screen: list, per-delivery install progress, and the
 * unknown-sources gate.
 *
 * Installs are serialized on purpose -- the system owns one confirmation
 * dialog at a time, and the final verdict arrives asynchronously through
 * [InstallResultStore].
 */
class DeliveriesViewModel(
    private val clientSource: IduPiClientSource = IduPiClientProvider,
    private val installerProvider: () -> ApkInstaller = {
        if (EditionFeatures.apkInstall) {
            PackageInstallerApkInstaller(IduPiApp.instance.applicationContext) { id ->
                clientSource.client.downloadDelivery(id)
            }
        } else {
            UnavailableApkInstaller
        }
    },
    private val resultStore: InstallResultStore = InstallResultStore.shared,
    /**
     * Scope for the install coroutine. Production always uses `viewModelScope`;
     * the seam exists so a test can cancel one install without tearing down the
     * whole ViewModel.
     */
    installScope: CoroutineScope? = null,
    /** deliveries-everything T2: file saver; lazy so JVM tests inject a fake. */
    private val fileSaverProvider: () -> DeliveryFileSaver = {
        MediaStoreDeliveryFileSaver(
            IduPiApp.instance.applicationContext,
            download = { id -> clientSource.client.downloadDelivery(id) },
        )
    },
    /** Persisted deliveryId -> content URI, re-checked before "Abrir". */
    private val savedStateProvider: () -> DeliverySavedState = {
        DeliverySavedStore(IduPiApp.instance.applicationContext)
    },
    private val openerProvider: () -> DeliveryFileOpener = {
        AndroidDeliveryFileOpener(IduPiApp.instance.applicationContext)
    },
    /** The saved-URI check queries a ContentResolver, so it runs off main. */
    private val restoreDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val client get() = clientSource.client

    private val scope: CoroutineScope = installScope ?: viewModelScope

    // Lazy so JVM tests can inject a fake provider without touching IduPiApp.
    private val installer: ApkInstaller by lazy { installerProvider() }

    private val fileSaver: DeliveryFileSaver by lazy { fileSaverProvider() }

    private val savedState: DeliverySavedState by lazy { savedStateProvider() }

    private val opener: DeliveryFileOpener by lazy { openerProvider() }

    private val _deliveries = MutableStateFlow<List<DeliveryInfo>>(emptyList())
    val deliveries: StateFlow<List<DeliveryInfo>> = _deliveries.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _installStates =
        MutableStateFlow<Map<String, DeliveryInstallState>>(emptyMap())
    val installStates: StateFlow<Map<String, DeliveryInstallState>> = _installStates.asStateFlow()

    private val _fileStates =
        MutableStateFlow<Map<String, DeliveryFileState>>(emptyMap())
    val fileStates: StateFlow<Map<String, DeliveryFileState>> = _fileStates.asStateFlow()

    /** Short owner-facing feedback (toast) for file actions. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _permissionGranted = MutableStateFlow(true)
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    /** Delivery with an install in flight; installs are serialized. */
    private var activeInstallId: String? = null

    /**
     * True once the row moved to [DeliveryInstallState.Installing], i.e. the
     * system confirmation dialog was launched. ON_RESUME after that dialog is
     * dismissed arrives without an [InstallOutcome] when the owner cancelled,
     * which is the case [onScreenResumed] repairs.
     */
    private var awaitingSystemConfirmation = false

    /** Test seam: the delivery with an install in flight, if any. */
    internal val activeInstallIdForTest: String?
        get() = activeInstallId

    init {
        refreshPermission()
        refresh()
        viewModelScope.launch {
            resultStore.outcomes.collect { outcome -> onInstallOutcome(outcome) }
        }
    }

    /**
     * Re-reads `canRequestPackageInstalls()`. The screen calls this on resume
     * so returning from the system's "install unknown apps" settings updates
     * the gate without a reload.
     */
    fun refreshPermission() {
        _permissionGranted.value = installer.canInstallPackages()
    }

    fun refresh() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val loaded = client.listDeliveries()
                _deliveries.value = loaded
                // The saved-URI check queries the ContentResolver; keep it off
                // the main thread the ViewModel scope starts on. Any row,
                // APKs included, may already have a saved file to restore.
                withContext(restoreDispatcher) { restoreFileStates(loaded) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load deliveries", e)
                _errorMessage.value = "No se pudieron cargar las entregas: ${e.localizedMessage}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun install(delivery: DeliveryInfo) {
        if (!delivery.isApk) return
        if (activeInstallId != null) return
        if (_installStates.value[delivery.id].isInFlight()) return
        if (!installer.canInstallPackages()) {
            _permissionGranted.value = false
            return
        }

        activeInstallId = delivery.id
        awaitingSystemConfirmation = false
        setInstallState(delivery.id, DeliveryInstallState.Downloading(initialProgress(delivery)))

        scope.launch {
            try {
                installer.install(delivery) { written ->
                    setInstallState(
                        delivery.id,
                        DeliveryInstallState.Downloading(progressOf(delivery, written))
                    )
                }
                // The receiver can publish the terminal outcome while the last
                // bytes are being written. Do not overwrite it with Installing:
                // the row would sit on "Esperando confirmación" forever.
                if (_installStates.value[delivery.id] is DeliveryInstallState.Downloading) {
                    awaitingSystemConfirmation = true
                    setInstallState(delivery.id, DeliveryInstallState.Installing)
                }
            } catch (e: CancellationException) {
                if (activeInstallId == delivery.id) activeInstallId = null
                awaitingSystemConfirmation = false
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to install ${delivery.id}", e)
                activeInstallId = null
                awaitingSystemConfirmation = false
                setInstallState(
                    delivery.id,
                    DeliveryInstallState.Failed(
                        e.localizedMessage ?: "No se pudo instalar el APK"
                    )
                )
            }
        }
    }

    // --- file actions (deliveries-everything T2, APK rows included) ---------

    /**
     * Downloads a delivery (APK or file) into Downloads/IDUPI and remembers
     * the content URI. The row goes Idle -> Saving(progress) -> Saved | Failed.
     * Saving an APK does not touch the install flow: the row can be saved and
     * installed independently.
     */
    fun save(delivery: DeliveryInfo) {
        when (_fileStates.value[delivery.id]) {
            is DeliveryFileState.Saving, is DeliveryFileState.Saved -> return
            else -> Unit
        }
        setFileState(delivery.id, DeliveryFileState.Saving(initialProgress(delivery)))
        viewModelScope.launch {
            try {
                val uri = fileSaver.save(delivery) { written ->
                    setFileState(
                        delivery.id,
                        DeliveryFileState.Saving(progressOf(delivery, written)),
                    )
                }
                savedState.save(delivery.id, uri)
                setFileState(delivery.id, DeliveryFileState.Saved(uri))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save ${delivery.id}", e)
                setFileState(
                    delivery.id,
                    DeliveryFileState.Failed(
                        e.localizedMessage ?: "No se pudo guardar el archivo"
                    ),
                )
            }
        }
    }

    fun open(delivery: DeliveryInfo) {
        // An APK row's equivalent action is "Instalar"; the screen never
        // offers "Abrir" for it.
        if (delivery.isApk) return
        val uri = currentSavedFile(delivery) ?: return
        if (opener.open(uri, delivery.mimeType) == DeliveryActionOutcome.NO_APP) {
            _message.value = "No hay una app para abrir este archivo"
        }
    }

    fun share(delivery: DeliveryInfo) {
        val uri = currentSavedFile(delivery) ?: return
        if (opener.share(uri, delivery.mimeType, delivery.name) ==
            DeliveryActionOutcome.NO_APP
        ) {
            _message.value = "No hay una app para compartir este archivo"
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    /** The saved file, only while its content URI still resolves. */
    private fun currentSavedFile(delivery: DeliveryInfo): String? {
        val saved = _fileStates.value[delivery.id] as? DeliveryFileState.Saved ?: return null
        if (savedState.isOpenable(delivery.id)) return saved.uri
        savedState.forget(delivery.id)
        setFileState(delivery.id, DeliveryFileState.Idle)
        _message.value = "El archivo guardado ya no está en el teléfono."
        return null
    }

    /**
     * Restores `Saved` rows from the persisted store for every delivery that
     * can be saved (APKs included), keeping any state this ViewModel already
     * owns (an in-flight save is not overwritten by refresh).
     */
    private fun restoreFileStates(deliveries: List<DeliveryInfo>) {
        if (deliveries.isEmpty()) {
            if (_fileStates.value.isNotEmpty()) _fileStates.value = emptyMap()
            return
        }
        val current = _fileStates.value
        val restored = LinkedHashMap<String, DeliveryFileState>()
        deliveries.forEach { delivery ->
            val existing = current[delivery.id]
            if (existing != null) {
                restored[delivery.id] = existing
                return@forEach
            }
            val savedUri = savedState.savedUri(delivery.id)
            when {
                savedUri == null -> Unit
                savedState.isOpenable(delivery.id) ->
                    restored[delivery.id] = DeliveryFileState.Saved(savedUri)
                else -> savedState.forget(delivery.id)
            }
        }
        _fileStates.value = restored
    }

    private fun setFileState(deliveryId: String, state: DeliveryFileState) {
        _fileStates.update { states -> states + (deliveryId to state) }
    }

    fun delete(delivery: DeliveryInfo) {
        if (activeInstallId == delivery.id) return
        viewModelScope.launch {
            try {
                client.deleteDelivery(delivery.id)
                _deliveries.update { list -> list.filterNot { it.id == delivery.id } }
                _installStates.update { states -> states - delivery.id }
                _fileStates.update { states -> states - delivery.id }
                runCatching { savedState.forget(delivery.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to delete ${delivery.id}", e)
                _errorMessage.value = "No se pudo borrar la entrega: ${e.localizedMessage}"
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    /**
     * The Entregas screen calls this on ON_RESUME. Returning from the system
     * install confirmation without confirming publishes no outcome at all, so
     * the row would stay on "Esperando confirmación del sistema…" forever.
     * Only a row that actually launched the confirmation is reset, and only
     * while it still has no terminal outcome.
     */
    fun onScreenResumed() {
        if (!awaitingSystemConfirmation) return
        awaitingSystemConfirmation = false
        val deliveryId = activeInstallId ?: return
        if (_installStates.value[deliveryId] == DeliveryInstallState.Installing) {
            activeInstallId = null
            setInstallState(deliveryId, DeliveryInstallState.Idle)
        }
    }

    private fun onInstallOutcome(outcome: InstallOutcome) {
        val deliveryId = outcome.deliveryId ?: activeInstallId ?: return
        if (activeInstallId == deliveryId) {
            activeInstallId = null
            awaitingSystemConfirmation = false
        }
        setInstallState(
            deliveryId,
            if (outcome.success) {
                DeliveryInstallState.Installed
            } else {
                DeliveryInstallState.Failed(outcome.message)
            }
        )
    }

    private fun setInstallState(deliveryId: String, state: DeliveryInstallState) {
        _installStates.update { states -> states + (deliveryId to state) }
    }

    private fun initialProgress(delivery: DeliveryInfo): Float? =
        if (delivery.size > 0L) 0f else null

    private fun progressOf(delivery: DeliveryInfo, written: Long): Float? =
        if (delivery.size > 0L) {
            (written.toFloat() / delivery.size.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }

    private fun DeliveryInstallState?.isInFlight(): Boolean =
        this is DeliveryInstallState.Downloading || this is DeliveryInstallState.Installing

    companion object {
        private const val TAG = "DeliveriesViewModel"
    }
}
