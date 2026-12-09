package com.idupi.app.viewmodel

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.MainDispatcherRule
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.domain.model.UpdateItem
import com.idupi.app.domain.model.UpdateJob
import com.idupi.app.domain.model.UpdateJobItem
import com.idupi.app.domain.model.UpdateSummary
import com.idupi.app.domain.model.UpdatesFeed
import kotlinx.coroutines.test.advanceTimeBy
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

/**
 * RED-first coverage for the phone's Actualizaciones screen (updates-inbox T5,
 * S7/S8/S9).
 *
 * The phone never runs installers: it reads the server's cached feed, asks the
 * server for notes/summaries and starts server-side apply jobs. The tests below
 * pin exactly that: the inbox count that gates the drawer entry (S8), the
 * 60 s feed poll, the 2 s summary and job polls, the owner confirmation step
 * for `review` verdicts, and the short copy for 409/429.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class UpdatesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var fake: FakeIduPiClient

    private val currentItem = UpdateItem(
        id = "npm:gentle-ai",
        name = "gentle-ai",
        kind = "npm",
        source = "npm",
        installed = "1.4.0",
        latest = "1.4.0",
        updateAvailable = false,
        update = listOf("npm", "install", "-g", "gentle-ai@latest"),
        status = UpdateItem.STATUS_OK,
    )

    private val npmItem = UpdateItem(
        id = "npm:@google/gemini-cli",
        name = "@google/gemini-cli",
        kind = "npm",
        source = "npm",
        installed = "0.1.0",
        latest = "0.2.0",
        updateAvailable = true,
        usedBy = listOf("opencode"),
        update = listOf("npm", "install", "-g", "@google/gemini-cli@latest"),
        status = UpdateItem.STATUS_OK,
        notesUrl = "https://example.test/notes",
    )

    private val wingetItem = UpdateItem(
        id = "winget:Git.Git",
        name = "Git",
        kind = "winget",
        source = "winget",
        installed = "2.40.0",
        latest = "2.47.1",
        updateAvailable = true,
        update = listOf("winget", "upgrade", "--id", "Git.Git", "--exact", "--silent"),
        status = UpdateItem.STATUS_OK,
    )

    private val brokenItem = UpdateItem(
        id = "mcp:broken-launcher",
        name = "broken-launcher",
        kind = "mcp",
        source = "mcp",
        installed = "1.0.0",
        latest = null,
        updateAvailable = false,
        update = null,
        status = UpdateItem.STATUS_BROKEN,
        notes = listOf("El lanzador no existe: C:\\tools\\mcp.cmd"),
    )

    private val manualItem = UpdateItem(
        id = "npm-pin:@upstash/context7-mcp",
        name = "@upstash/context7-mcp",
        kind = "npm-pin",
        source = "npm",
        installed = "1.0.0",
        latest = "1.1.0",
        updateAvailable = true,
        update = null,
        status = UpdateItem.STATUS_OK,
        notes = listOf("Fijado en package.json; actualízalo a mano."),
    )

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
    }

    private fun createViewModel() = UpdatesViewModel(
        clientSource = FakeClientSource(fake),
        pollIntervalMillis = 60_000,
        jobPollIntervalMillis = 1_000,
        summaryPollIntervalMillis = 1_000,
        watchIntervalMillis = 900_000,
    )

    private fun job(
        status: String,
        itemStatus: String,
        verdict: String? = null,
        note: String? = null,
    ) = UpdateJob(
        id = "job-1",
        origin = "owner",
        status = status,
        items = listOf(
            UpdateJobItem(
                id = npmItem.id,
                name = npmItem.name,
                from = npmItem.installed,
                to = npmItem.latest,
                verdict = verdict,
                status = itemStatus,
                note = note,
            )
        ),
    )

    @Test
    fun `startPolling loads the feed and counts the items that need attention`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(
            items = listOf(currentItem, npmItem, brokenItem, wingetItem),
            tracked = 4,
        )

        val viewModel = createViewModel()
        viewModel.startPolling()
        runCurrent()

        assertEquals(3, viewModel.count.value)
        assertEquals(
            listOf(npmItem.id, brokenItem.id, wingetItem.id),
            viewModel.items.value.map { it.id },
        )
        viewModel.stopPolling()
    }

    @Test
    fun `everything current reports zero so the drawer hides the entry`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(currentItem), tracked = 1)

        val viewModel = createViewModel()
        viewModel.startPolling()
        runCurrent()

        assertEquals(0, viewModel.count.value)
        assertTrue(viewModel.items.value.isEmpty())
        viewModel.stopPolling()
    }

    @Test
    fun `refresh asks the PC and adopts the refreshed feed`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(currentItem), tracked = 2)
        fake.refreshUpdatesFeedToReturn = UpdatesFeed(
            items = listOf(currentItem, npmItem),
            tracked = 2,
            refreshedAt = "2026-12-10T00:00:00.000Z",
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        assertEquals(1, fake.getUpdatesCalls)
        assertEquals(0, viewModel.count.value)

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(1, fake.refreshUpdatesCalls)
        assertEquals(1, viewModel.count.value)
        assertFalse(viewModel.isRefreshing.value)
        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `a 409 refresh error keeps the last feed and shows short copy`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem), tracked = 1)
        fake.failRefreshWith = IduPiHttpException(
            409,
            "http://pc/api/v1/updates/refresh",
            "conflict",
            "UPDATES_ALREADY_ACTIVE",
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(1, viewModel.count.value)
        assertNotNull(viewModel.errorMessage.value)
        assertFalse(viewModel.isRefreshing.value)
    }

    @Test
    fun `requestSummary polls until the summary is ready`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem))
        fake.updateSummaryQueue.addAll(
            listOf(
                UpdateSummary(status = UpdateSummary.STATUS_PENDING),
                UpdateSummary(status = UpdateSummary.STATUS_READY, text = "Mejora el arranque."),
            )
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()

        viewModel.requestSummary(npmItem.id)
        advanceUntilIdle()

        assertEquals(listOf(npmItem.id), fake.summaryRequests)
        assertEquals(2, fake.summaryPolls)
        assertEquals(
            UpdateSummary.STATUS_READY,
            viewModel.summaries.value[npmItem.id]?.status,
        )
        assertEquals("Mejora el arranque.", viewModel.summaries.value[npmItem.id]?.text)
        assertFalse(viewModel.summariesLoading.value.contains(npmItem.id))
    }

    @Test
    fun `apply polls the job, confirms a review verdict and re-fetches the feed`() = runTest {
        fake.updatesFeedQueue.add(UpdatesFeed(items = listOf(npmItem), tracked = 1))
        fake.updatesFeedQueue.add(
            UpdatesFeed(
                items = listOf(
                    currentItem.copy(
                        installed = "0.2.0",
                        latest = "0.2.0",
                        updateAvailable = false,
                    )
                ),
                tracked = 1,
            )
        )
        fake.applyUpdatesResult = "job-1"
        fake.updateJobQueue.add(job(UpdateJob.STATUS_RUNNING, UpdateJobItem.STATUS_PREVIEWING))
        fake.updateJobQueue.add(
            job(
                UpdateJob.STATUS_AWAITING_CONFIRMATION,
                UpdateJobItem.STATUS_AWAITING_CONFIRMATION,
                verdict = "review",
                note = "Cambio de versión mayor.",
            )
        )
        fake.confirmUpdateJobResult = job(
            UpdateJob.STATUS_RUNNING,
            UpdateJobItem.STATUS_APPLYING,
            verdict = "review",
        )
        fake.updateJobQueue.add(
            job(
                UpdateJob.STATUS_DONE,
                UpdateJobItem.STATUS_APPLIED,
                verdict = "compatible",
            )
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        assertEquals(1, viewModel.count.value)

        viewModel.apply(listOf(npmItem.id))
        advanceUntilIdle()

        assertEquals(listOf(listOf(npmItem.id)), fake.applyRequests)
        // running -> awaiting_confirmation; the owner must confirm next.
        assertEquals(2, fake.jobPolls.size)
        assertEquals(UpdateJob.STATUS_AWAITING_CONFIRMATION, viewModel.job.value?.status)

        viewModel.confirm("job-1", viewModel.awaitingConfirmationIds())
        advanceUntilIdle()

        assertEquals(1, fake.confirmRequests.size)
        assertEquals("job-1", fake.confirmRequests.first().first)
        assertEquals(listOf(npmItem.id), fake.confirmRequests.first().second)
        // The confirm answer runs again, then the job finishes.
        assertEquals(3, fake.jobPolls.size)
        // Initial load + the re-fetch after the job ends.
        assertEquals(2, fake.getUpdatesCalls)
        assertEquals(UpdateJob.STATUS_DONE, viewModel.job.value?.status)
        assertEquals(0, viewModel.count.value)
        assertFalse(viewModel.isApplying.value)
    }

    @Test
    fun `awaiting confirmation stops the job poll until the owner confirms`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem), tracked = 1)
        fake.applyUpdatesResult = "job-1"
        fake.updateJobQueue.add(
            job(
                UpdateJob.STATUS_AWAITING_CONFIRMATION,
                UpdateJobItem.STATUS_AWAITING_CONFIRMATION,
                verdict = "review",
            )
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        viewModel.apply(listOf(npmItem.id))
        advanceUntilIdle()

        assertEquals(1, fake.jobPolls.size)
        assertEquals(UpdateJob.STATUS_AWAITING_CONFIRMATION, viewModel.job.value?.status)
        assertEquals(1, viewModel.awaitingConfirmationIds().size)
        assertFalse(viewModel.isApplying.value)
    }

    @Test
    fun `a 409 from apply explains that an update is already running`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem))
        fake.failApplyWith = IduPiHttpException(
            409,
            "http://pc/api/v1/updates/apply",
            "conflict",
            "UPDATES_ALREADY_ACTIVE",
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        viewModel.apply(listOf(npmItem.id))
        advanceUntilIdle()

        val message = viewModel.message.value
        assertNotNull(message)
        assertTrue("expected the already-active copy, got: $message", message!!.contains("en curso"))
        assertNull(viewModel.job.value)
        assertFalse(viewModel.isApplying.value)
    }

    @Test
    fun `a 429 from apply explains that too many jobs are open`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem))
        fake.failApplyWith = IduPiHttpException(
            429,
            "http://pc/api/v1/updates/apply",
            "too many",
            "UPDATES_TOO_MANY_JOBS",
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        viewModel.apply(listOf(npmItem.id))
        advanceUntilIdle()

        val message = viewModel.message.value
        assertNotNull(message)
        assertTrue("expected the too-many copy, got: $message", message!!.contains("demasiadas"))
        assertFalse(viewModel.isApplying.value)
    }

    @Test
    fun `a second apply is refused while a job waits for confirmation`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem, wingetItem), tracked = 2)
        fake.applyUpdatesResult = "job-1"
        fake.updateJobQueue.add(
            job(
                UpdateJob.STATUS_AWAITING_CONFIRMATION,
                UpdateJobItem.STATUS_AWAITING_CONFIRMATION,
                verdict = "review",
            )
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()
        viewModel.apply(listOf(npmItem.id))
        advanceUntilIdle()

        viewModel.apply(listOf(wingetItem.id))
        advanceUntilIdle()

        assertEquals(1, fake.applyRequests.size)
        assertEquals(
            UpdatesViewModel.CONFIRM_FIRST,
            viewModel.message.value,
        )
    }

    @Test
    fun `an empty id list never starts a job`() = runTest {
        val viewModel = createViewModel()
        viewModel.apply(emptyList())
        advanceUntilIdle()

        assertTrue(fake.applyRequests.isEmpty())
        assertNull(viewModel.job.value)
    }

    @Test
    fun `the drawer watcher loads the count now and again every fifteen minutes`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem), tracked = 2)

        val viewModel = createViewModel()
        viewModel.startWatching()
        runCurrent()

        assertEquals(1, fake.getUpdatesCalls)
        assertEquals(1, viewModel.count.value)

        advanceTimeBy(900_001)
        runCurrent()

        assertEquals(2, fake.getUpdatesCalls)
        viewModel.stopWatching()
    }

    @Test
    fun `an unreachable PC never reports an all-current feed`() = runTest {
        fake.failWith = RuntimeException("offline")

        val viewModel = createViewModel()
        viewModel.startPolling()
        runCurrent()

        assertFalse(viewModel.hasLoaded.value)
        assertEquals(0, viewModel.count.value)
        assertNotNull(viewModel.errorMessage.value)
        viewModel.stopPolling()
    }

    @Test
    fun `a failed background poll keeps the last feed and stays silent`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem), tracked = 1)

        val viewModel = createViewModel()
        viewModel.startPolling()
        runCurrent()
        assertEquals(1, viewModel.count.value)

        fake.failWith = RuntimeException("offline")
        advanceTimeBy(60_001)
        runCurrent()

        assertEquals(1, viewModel.count.value)
        assertNull(viewModel.errorMessage.value)
        viewModel.stopPolling()
    }

    @Test
    fun `the auto-update toggle saves the setting on the PC`() = runTest {
        fake.updatesSettingsToReturn = com.idupi.app.domain.model.UpdatesSettings(autoUpdate = false)
        fake.savedUpdatesSettings = com.idupi.app.domain.model.UpdatesSettings(autoUpdate = true)

        val viewModel = createViewModel()
        viewModel.loadSettings()
        advanceUntilIdle()
        assertEquals(false, viewModel.autoUpdate.value)

        viewModel.setAutoUpdate(true)
        advanceUntilIdle()

        assertEquals(listOf(true), fake.updatesSettingsPuts)
        assertEquals(true, viewModel.autoUpdate.value)
        assertFalse(viewModel.savingSettings.value)
    }

    @Test
    fun `notes are fetched once and kept for the expanded row`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(npmItem))
        fake.updatesNotesToReturn = mapOf(
            npmItem.id to com.idupi.app.domain.model.UpdateNotes(
                id = npmItem.id,
                url = npmItem.notesUrl,
                releases = listOf(
                    com.idupi.app.domain.model.UpdateRelease(
                        version = "0.2.0",
                        body = "Arregla el arranque en Windows.",
                    )
                ),
            )
        )

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()

        viewModel.loadNotes(npmItem.id)
        advanceUntilIdle()
        viewModel.loadNotes(npmItem.id)
        advanceUntilIdle()

        assertEquals(1, fake.notesRequests.size)
        assertEquals(
            "Arregla el arranque en Windows.",
            viewModel.notes.value[npmItem.id]?.releases?.first()?.body,
        )
        assertFalse(viewModel.notesLoading.value.contains(npmItem.id))
    }

    @Test
    fun `the manual item cannot be applied and keeps its note`() = runTest {
        fake.updatesFeedToReturn = UpdatesFeed(items = listOf(manualItem), tracked = 1)

        val viewModel = createViewModel()
        viewModel.fetchNow()
        advanceUntilIdle()

        assertEquals(1, viewModel.count.value)
        assertFalse(manualItem.canApply)
        assertEquals("Fijado en package.json; actualízalo a mano.", manualItem.notes.first())
    }
}
