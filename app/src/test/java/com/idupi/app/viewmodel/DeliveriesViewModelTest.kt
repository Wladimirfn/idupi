package com.idupi.app.viewmodel

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.MainDispatcherRule
import com.idupi.app.data.install.ApkInstallException
import com.idupi.app.data.install.ApkInstaller
import com.idupi.app.data.install.DeliveryActionOutcome
import com.idupi.app.data.install.DeliveryFileOpener
import com.idupi.app.data.install.DeliveryFileSaveException
import com.idupi.app.data.install.DeliveryFileSaver
import com.idupi.app.data.install.DeliverySavedState
import com.idupi.app.data.install.InstallOutcome
import com.idupi.app.data.install.InstallResultStore
import com.idupi.app.domain.model.DeliveryInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DeliveriesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var fake: FakeIduPiClient
    private lateinit var installer: FakeApkInstaller
    private lateinit var resultStore: InstallResultStore
    private lateinit var saver: FakeDeliveryFileSaver
    private lateinit var savedState: FakeDeliverySavedState
    private lateinit var opener: FakeDeliveryFileOpener

    private val delivery = DeliveryInfo(
        id = "dlv-0123456789ab",
        name = "app-release.apk",
        size = 1024L,
        sha256 = "a".repeat(64),
        sourcePath = "C:\\build\\app-release.apk",
        createdAt = "2026-11-23T10:00:00.000Z"
    )

    private val fileDelivery = DeliveryInfo(
        id = "dlv-file000000001",
        name = "informe.pdf",
        size = 2048L,
        sha256 = "b".repeat(64),
        sourcePath = "C:\\docs\\informe.pdf",
        createdAt = "2026-11-23T10:05:00.000Z",
        kind = DeliveryInfo.KIND_FILE,
        mimeType = "application/pdf",
    )

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
        installer = FakeApkInstaller()
        resultStore = InstallResultStore()
        saver = FakeDeliveryFileSaver()
        savedState = FakeDeliverySavedState()
        opener = FakeDeliveryFileOpener()
    }

    private fun createViewModel(scope: CoroutineScope? = null) = DeliveriesViewModel(
        clientSource = FakeClientSource(fake),
        installerProvider = { installer },
        resultStore = resultStore,
        installScope = scope,
        fileSaverProvider = { saver },
        savedStateProvider = { savedState },
        openerProvider = { opener },
        restoreDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `init loads deliveries and reads the install permission`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(listOf(delivery), viewModel.deliveries.value)
        assertTrue(viewModel.permissionGranted.value)
        assertFalse(viewModel.isLoading.value)
        assertEquals(1, fake.listDeliveriesCalls)
    }

    @Test
    fun `list failure surfaces a Spanish error message`() = runTest {
        fake.failWith = RuntimeException("offline")

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value!!.contains("offline"))
        assertFalse(viewModel.isLoading.value)
    }

    @Test
    fun `install moves downloading then installing then installed`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.progressSteps = listOf(512L)
        installer.gate = CompletableDeferred()

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()

        assertEquals(
            DeliveryInstallState.Downloading(0.5f),
            viewModel.installStates.value[delivery.id]
        )
        assertEquals(1, installer.installCalls)
        assertEquals(delivery, installer.lastDelivery)

        installer.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(DeliveryInstallState.Installing, viewModel.installStates.value[delivery.id])

        resultStore.publish(InstallOutcome(delivery.id, success = true, message = "APK instalada"))
        advanceUntilIdle()
        assertEquals(DeliveryInstallState.Installed, viewModel.installStates.value[delivery.id])
    }

    @Test
    fun `install failure is reported on the row`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.failure = ApkInstallException("El APK descargado está dañado (SHA-256 no coincide).")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        advanceUntilIdle()

        val state = viewModel.installStates.value[delivery.id]
        assertTrue(state is DeliveryInstallState.Failed)
        assertEquals(
            "El APK descargado está dañado (SHA-256 no coincide).",
            (state as DeliveryInstallState.Failed).message
        )
    }

    @Test
    fun `install is refused when unknown sources are not allowed`() = runTest {
        installer.canInstall = false

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertFalse(viewModel.permissionGranted.value)

        viewModel.install(delivery)
        advanceUntilIdle()

        assertEquals(0, installer.installCalls)
        assertEquals(null, viewModel.installStates.value[delivery.id])
    }

    @Test
    fun `a second install is ignored while one is in flight`() = runTest {
        fake.deliveriesToReturn = listOf(delivery, delivery.copy(id = "dlv-bbbbbbbbbbbb", name = "other.apk"))
        installer.gate = CompletableDeferred()

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()
        viewModel.install(delivery.copy(id = "dlv-bbbbbbbbbbbb", name = "other.apk"))
        runCurrent()

        assertEquals(1, installer.installCalls)
    }

    @Test
    fun `failure outcome from the receiver maps to the row message`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        resultStore.publish(
            InstallOutcome(
                deliveryId = delivery.id,
                success = false,
                message = "La firma no coincide con la app instalada"
            )
        )
        advanceUntilIdle()

        assertEquals(
            DeliveryInstallState.Failed("La firma no coincide con la app instalada"),
            viewModel.installStates.value[delivery.id]
        )
    }

    @Test
    fun `an outcome that lands during the download is not overwritten by installing`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.gate = CompletableDeferred()

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()

        // The receiver can publish while the last bytes are still being written.
        resultStore.publish(InstallOutcome(delivery.id, success = true, message = "APK instalada"))
        advanceUntilIdle()
        assertEquals(DeliveryInstallState.Installed, viewModel.installStates.value[delivery.id])

        installer.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            DeliveryInstallState.Installed,
            viewModel.installStates.value[delivery.id]
        )
    }

    @Test
    fun `resume after a launched confirmation returns the stuck row to idle`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.gate = CompletableDeferred()

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()
        installer.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(DeliveryInstallState.Installing, viewModel.installStates.value[delivery.id])
        assertEquals(delivery.id, viewModel.activeInstallIdForTest)

        // Back from the system dialog without an InstallOutcome: the owner
        // cancelled, so the row must be installable again.
        viewModel.onScreenResumed()

        assertEquals(DeliveryInstallState.Idle, viewModel.installStates.value[delivery.id])
        assertNull(viewModel.activeInstallIdForTest)

        viewModel.install(delivery)
        runCurrent()
        assertEquals(2, installer.installCalls)
    }

    @Test
    fun `resume does not rewrite a terminal outcome`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.gate = CompletableDeferred()

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()
        installer.gate!!.complete(Unit)
        advanceUntilIdle()
        resultStore.publish(InstallOutcome(delivery.id, success = false, message = "Cancelada"))
        advanceUntilIdle()

        viewModel.onScreenResumed()

        assertEquals(
            DeliveryInstallState.Failed("Cancelada"),
            viewModel.installStates.value[delivery.id]
        )
    }

    @Test
    fun `resume while the download is running keeps the install untouched`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.gate = CompletableDeferred()

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()

        viewModel.onScreenResumed()

        assertEquals(
            DeliveryInstallState.Downloading(0f),
            viewModel.installStates.value[delivery.id]
        )
        assertEquals(delivery.id, viewModel.activeInstallIdForTest)
    }

    @Test
    fun `cancelling the install clears the active delivery`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        installer.gate = CompletableDeferred()
        val installScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(installScope)
        advanceUntilIdle()

        viewModel.install(delivery)
        runCurrent()
        assertEquals(delivery.id, viewModel.activeInstallIdForTest)

        installScope.cancel()
        runCurrent()

        assertNull(viewModel.activeInstallIdForTest)
    }

    // --- file deliveries (deliveries-everything T2) ----------------------

    @Test
    fun `a file row is never installed`() = runTest {
        fake.deliveriesToReturn = listOf(fileDelivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.install(fileDelivery)
        advanceUntilIdle()

        assertEquals(0, installer.installCalls)
    }

    @Test
    fun `saving a file reports progress then saved and remembers the uri`() = runTest {
        fake.deliveriesToReturn = listOf(fileDelivery)
        saver.progressSteps = listOf(1024L)
        saver.gate = CompletableDeferred()
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.save(fileDelivery)
        runCurrent()

        assertEquals(
            DeliveryFileState.Saving(0.5f),
            viewModel.fileStates.value[fileDelivery.id],
        )
        assertEquals(1, saver.saveCalls)
        assertEquals(fileDelivery, saver.lastDelivery)

        saver.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            DeliveryFileState.Saved(saver.contentUri),
            viewModel.fileStates.value[fileDelivery.id],
        )
        assertEquals(saver.contentUri, savedState.saved[fileDelivery.id])
    }

    @Test
    fun `a failed save shows the neutral message`() = runTest {
        fake.deliveriesToReturn = listOf(fileDelivery)
        saver.failure = DeliveryFileSaveException(
            "El archivo descargado está dañado (SHA-256 no coincide)."
        )
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.save(fileDelivery)
        advanceUntilIdle()

        assertEquals(
            DeliveryFileState.Failed("El archivo descargado está dañado (SHA-256 no coincide)."),
            viewModel.fileStates.value[fileDelivery.id],
        )
    }

    @Test
    fun `a saved file from a previous session is restored when its uri resolves`() = runTest {
        savedState.saved[fileDelivery.id] = "content://media/external/downloads/7"
        savedState.resolvable += fileDelivery.id
        fake.deliveriesToReturn = listOf(fileDelivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(
            DeliveryFileState.Saved("content://media/external/downloads/7"),
            viewModel.fileStates.value[fileDelivery.id],
        )
    }

    @Test
    fun `a stale saved uri is forgotten and the row stays idle`() = runTest {
        savedState.saved[fileDelivery.id] = "content://media/external/downloads/stale"
        fake.deliveriesToReturn = listOf(fileDelivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertNull(viewModel.fileStates.value[fileDelivery.id])
        assertNull(savedState.saved[fileDelivery.id])
    }

    @Test
    fun `opening a saved file uses the opener and reports no app`() = runTest {
        savedState.saved[fileDelivery.id] = "content://media/external/downloads/7"
        savedState.resolvable += fileDelivery.id
        fake.deliveriesToReturn = listOf(fileDelivery)
        opener.openOutcome = DeliveryActionOutcome.NO_APP
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.open(fileDelivery)

        assertEquals(1, opener.openCalls)
        assertEquals("content://media/external/downloads/7", opener.lastUri)
        assertEquals("application/pdf", opener.lastMime)
        assertEquals("No hay una app para abrir este archivo", viewModel.message.value)
    }

    @Test
    fun `a saved uri that disappeared before opening drops the saved state`() = runTest {
        savedState.saved[fileDelivery.id] = "content://media/external/downloads/7"
        savedState.resolvable += fileDelivery.id
        fake.deliveriesToReturn = listOf(fileDelivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        savedState.resolvable -= fileDelivery.id
        viewModel.open(fileDelivery)

        assertEquals(0, opener.openCalls)
        assertNull(savedState.saved[fileDelivery.id])
        assertEquals(DeliveryFileState.Idle, viewModel.fileStates.value[fileDelivery.id])
        assertNotNull(viewModel.message.value)
    }

    @Test
    fun `sharing a saved file uses the opener`() = runTest {
        savedState.saved[fileDelivery.id] = "content://media/external/downloads/7"
        savedState.resolvable += fileDelivery.id
        fake.deliveriesToReturn = listOf(fileDelivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.share(fileDelivery)

        assertEquals(1, opener.shareCalls)
        assertEquals("content://media/external/downloads/7", opener.lastUri)
        assertNull(viewModel.message.value)
    }

    // --- APK rows also save/share (ape-delivery download) ----------------

    @Test
    fun `saving an apk delivery reports progress then saved and remembers the uri`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        saver.progressSteps = listOf(512L)
        saver.gate = CompletableDeferred()
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.save(delivery)
        runCurrent()

        assertEquals(
            DeliveryFileState.Saving(0.5f),
            viewModel.fileStates.value[delivery.id],
        )
        assertEquals(1, saver.saveCalls)
        assertEquals(delivery, saver.lastDelivery)

        saver.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            DeliveryFileState.Saved(saver.contentUri),
            viewModel.fileStates.value[delivery.id],
        )
        assertEquals(saver.contentUri, savedState.saved[delivery.id])
    }

    @Test
    fun `an apk delivery saved in a previous session is restored on an apk-only list`() = runTest {
        savedState.saved[delivery.id] = "content://media/external/downloads/99"
        savedState.resolvable += delivery.id
        fake.deliveriesToReturn = listOf(delivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(
            DeliveryFileState.Saved("content://media/external/downloads/99"),
            viewModel.fileStates.value[delivery.id],
        )
    }

    @Test
    fun `sharing a saved apk delivery uses the opener`() = runTest {
        savedState.saved[delivery.id] = "content://media/external/downloads/99"
        savedState.resolvable += delivery.id
        fake.deliveriesToReturn = listOf(delivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.share(delivery)

        assertEquals(1, opener.shareCalls)
        assertEquals("content://media/external/downloads/99", opener.lastUri)
        assertNull(viewModel.message.value)
    }

    @Test
    fun `opening an apk delivery is not offered and stays a no-op`() = runTest {
        savedState.saved[delivery.id] = "content://media/external/downloads/99"
        savedState.resolvable += delivery.id
        fake.deliveriesToReturn = listOf(delivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.open(delivery)

        assertEquals(0, opener.openCalls)
    }

    @Test
    fun `an apk delivery can be saved and installed independently`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.save(delivery)
        advanceUntilIdle()

        assertEquals(
            DeliveryFileState.Saved(saver.contentUri),
            viewModel.fileStates.value[delivery.id],
        )

        viewModel.install(delivery)
        advanceUntilIdle()

        assertEquals(1, installer.installCalls)
        assertEquals(DeliveryInstallState.Installing, viewModel.installStates.value[delivery.id])
    }

    @Test
    fun `deleting an apk delivery forgets its saved uri`() = runTest {
        savedState.saved[delivery.id] = "content://media/external/downloads/99"
        savedState.resolvable += delivery.id
        fake.deliveriesToReturn = listOf(delivery)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.delete(delivery)
        advanceUntilIdle()

        assertNull(savedState.saved[delivery.id])
    }

    @Test
    fun `delete removes the row and calls the client`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.delete(delivery)
        advanceUntilIdle()

        assertEquals(listOf(delivery.id), fake.deletedDeliveryIds)
        assertTrue(viewModel.deliveries.value.isEmpty())
    }

    @Test
    fun `delete failure keeps the row and surfaces an error`() = runTest {
        fake.deliveriesToReturn = listOf(delivery)

        val viewModel = createViewModel()
        advanceUntilIdle()

        fake.failWith = RuntimeException("delete failed")
        viewModel.delete(delivery)
        advanceUntilIdle()

        assertEquals(listOf(delivery), viewModel.deliveries.value)
        assertNotNull(viewModel.errorMessage.value)
    }
}

/** Test double for the PackageInstaller-backed installer. */
private class FakeApkInstaller(
    var canInstall: Boolean = true,
    var progressSteps: List<Long> = emptyList(),
    var failure: Exception? = null,
) : ApkInstaller {

    /** When set, [install] suspends after reporting progress until completed. */
    var gate: CompletableDeferred<Unit>? = null
    var installCalls: Int = 0
    var lastDelivery: DeliveryInfo? = null

    override fun canInstallPackages(): Boolean = canInstall

    override suspend fun install(delivery: DeliveryInfo, onProgress: (Long) -> Unit) {
        installCalls++
        lastDelivery = delivery
        failure?.let { throw it }
        progressSteps.forEach(onProgress)
        gate?.await()
    }
}

/** Test double for the MediaStore file saver. */
private class FakeDeliveryFileSaver(
    var contentUri: String = "content://media/external/downloads/42",
) : DeliveryFileSaver {

    var progressSteps: List<Long> = emptyList()
    var failure: Exception? = null
    var gate: CompletableDeferred<Unit>? = null
    var saveCalls: Int = 0
    var lastDelivery: DeliveryInfo? = null

    override suspend fun save(delivery: DeliveryInfo, onProgress: (Long) -> Unit): String {
        saveCalls++
        lastDelivery = delivery
        failure?.let { throw it }
        progressSteps.forEach(onProgress)
        gate?.await()
        return contentUri
    }
}

/** In-memory saved state with an explicit "still resolves" set. */
private class FakeDeliverySavedState : DeliverySavedState {

    val saved = mutableMapOf<String, String>()
    val resolvable = mutableSetOf<String>()

    override fun savedUri(deliveryId: String): String? = saved[deliveryId]

    override fun isOpenable(deliveryId: String): Boolean =
        saved[deliveryId] != null && deliveryId in resolvable

    override fun save(deliveryId: String, uri: String) {
        saved[deliveryId] = uri
        resolvable += deliveryId
    }

    override fun forget(deliveryId: String) {
        saved.remove(deliveryId)
        resolvable -= deliveryId
    }
}

private class FakeDeliveryFileOpener : DeliveryFileOpener {

    var openOutcome: DeliveryActionOutcome = DeliveryActionOutcome.OPENED
    var shareOutcome: DeliveryActionOutcome = DeliveryActionOutcome.OPENED
    var openCalls: Int = 0
    var shareCalls: Int = 0
    var lastUri: String? = null
    var lastMime: String? = null

    override fun open(uri: String, mimeType: String): DeliveryActionOutcome {
        openCalls++
        lastUri = uri
        lastMime = mimeType
        return openOutcome
    }

    override fun share(uri: String, mimeType: String, name: String): DeliveryActionOutcome {
        shareCalls++
        lastUri = uri
        lastMime = mimeType
        return shareOutcome
    }
}
