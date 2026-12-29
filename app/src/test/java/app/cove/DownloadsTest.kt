package app.cove

import android.content.Context
import android.app.job.JobInfo
import android.app.job.JobScheduler
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadsTest {
    @Test fun links() {
        assertEquals("https://example.org/123?x=y", extractLink("Shared https://example.org/123?x=y today"))
        assertNull(extractLink("file:///private/data"))
        assertNull(extractLink("https://alice:password@example.org/123"))
        assertNull(extractLink("http://"))
    }

    @Test fun historyAndRecovery() {
        val app = RuntimeEnvironment.getApplication()
        val store = Downloads(app)
        val a = store.add("https://www.example.org/p/1", Options(Media.IMAGES, 5))
        val b = store.add("https://example.com/", Options(backend = Backend.VIDEO))
        store.transition(a.id, Phase.RUNNING)
        store.progress(a.id, 25, 100)
        assertEquals(0.25f, store.find(a.id)?.fraction)
        store.saved(a.id, SavedFile("content://a", "a.png", "image/png"))
        store.transition(a.id, Phase.COMPLETE)
        store.close()
        val restored = Downloads(app)
        assertEquals(Phase.FAILED, restored.find(b.id)?.phase)
        assertEquals(Backend.VIDEO, restored.find(b.id)?.options?.backend)
        assertEquals(1, restored.find(a.id)?.count)
        assertEquals(a.options, restored.find(a.id)?.options)
        assertEquals("Download/Cove/example.org/", a.directory)
        restored.forget(a.id)
        assertTrue(restored.files(a.id).isEmpty())
        assertNull(restored.find(a.id))
        restored.close()
    }

    @Test fun existingTransfersKeepGalleryBackend() {
        val app = RuntimeEnvironment.getApplication()
        app.openOrCreateDatabase("downloads.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TABLE transfers(
                id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT, created INTEGER, media TEXT,
                maximum INTEGER, bySite INTEGER, phase TEXT, reason TEXT DEFAULT '')""")
            db.execSQL("""CREATE TABLE files(id INTEGER PRIMARY KEY,
                task INTEGER REFERENCES transfers(id) ON DELETE CASCADE, uri TEXT, name TEXT, type TEXT)""")
            db.execSQL("INSERT INTO transfers VALUES (1, 'https://example.org', 0, 'ALL', 0, 1, 'COMPLETE', '')")
            db.execSQL("INSERT INTO files VALUES (1, 1, 'content://a', 'a.png', 'image/png')")
            db.version = 1
        }
        Downloads(app).use { store ->
            assertEquals(Backend.GALLERY, store.find(1)?.options?.backend)
            assertEquals(Phase.COMPLETE, store.find(1)?.phase)
            assertEquals("a.png", store.files(1).single().name)
        }
    }

    @Test fun cancellation() {
        val store = Downloads(RuntimeEnvironment.getApplication())
        val task = store.add("https://example.com", Options())
        store.cancel(task.id)
        store.transition(task.id, Phase.RUNNING)
        assertEquals(Phase.CANCELLED, store.find(task.id)?.phase)
        store.close()
    }

    @Test fun recordingCanFinishAndSaveIndependentlyOfDiscard() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val recording = Options(backend = Backend.STREAMLINK, recording = true, recordSeconds = 120,
            stream = StreamChoice("720p", StreamKind.MUXED, "720p"))
        assertEquals(recording, Options.read(recording.json().toString()))
        assertFalse(Options.read("""{"backend":"VIDEO"}""").isRecording)
        val store = app.downloads
        val ordinary = store.add("https://example.com/video", Options(backend = Backend.STREAMLINK))
        store.transition(ordinary.id, Phase.RUNNING)
        store.finishRecording(ordinary.id)
        assertEquals(Phase.RUNNING, store.find(ordinary.id)?.phase)

        val live = store.add("https://example.com/live", recording)
        store.transition(live.id, Phase.RUNNING)
        val listener = TransferListener(app, live, app.cacheDir) { true }
        assertFalse(listener.stopRequested())
        store.finishRecording(live.id)
        assertEquals(Phase.FINISHING, store.find(live.id)?.phase)
        assertTrue(listener.stopRequested())
        assertFalse(listener.cancelled())
        store.cancel(live.id)
        assertTrue(listener.cancelled())
        assertFalse(listener.stopRequested())
    }

    @Test fun cyberdropLibrariesUseHttpsAndKeepCollectionFoldersSeparate() {
        assertEquals("https://library.example.org", cyberdropOrigin(" https://LIBRARY.example.org:443/ "))
        assertNull(cyberdropOrigin("http://library.example.org"))
        assertNull(cyberdropOrigin("https://token@library.example.org"))
        assertNull(cyberdropOrigin("https://library.example.org/v1"))
        assertFalse(validCyberdropToken("token\r\n" + "a".repeat(32)))
        val options = Options(backend = Backend.CYBERDROP)
        val collection = Transfer(1, "https://library.example.org/v1/collections/gallery-5", options)
        val unrelated = Transfer(2, "https://library.example.org/v1/collections/other", options)
        assertEquals("Download/Cove/library.example.org/gallery-5/", collection.directory)
        assertNotEquals(collection.archiveScope, unrelated.archiveScope)
        assertEquals("Download/Cove/", collection.copy(options = options.copy(bySite = false)).directory)
        assertEquals("Download/Cove/library.example.org/", collection.copy(
            url = "https://library.example.org/v1/collections/anything%2Finvalid").directory)
    }

    @Test fun preservesBatchOptionsAndSavedLinksAfterClearingHistory() {
        val app = RuntimeEnvironment.getApplication()
        val urls = extractLinks("one https://example.org/a\nhttps://example.org/b https://example.org/a")
            .distinct().toList()
        val options = Options(backend = Backend.VIDEO, quality = Quality.HD, subtitles = "en,fr", aria2 = true,
            destination = "content://test/tree/primary%3Acove", unmetered = true, selected = setOf("vid"))
        Downloads(app).use { store ->
            val tasks = store.addBatch(urls, options)
            assertEquals(urls, tasks.map { it.url })
            assertEquals(tasks.first().id, store.next(unmetered = true)?.id)
            assertNull(store.next(unmetered = false))
            store.bookmark(urls.first(), "Saved video", options)
            store.transition(tasks.first().id, Phase.COMPLETE)
            store.clearFinished()
        }
        Downloads(app).use { store ->
            val remaining = store.items.value.single()
            assertEquals(urls.last(), remaining.url)
            assertEquals(Phase.QUEUED, remaining.phase)
            assertEquals(options, remaining.options)
            assertEquals(options, store.bookmarks.value.single().options)
        }
    }

    @Test fun archiveSurvivesHistoryAndIsScopedToDestination() {
        val app = RuntimeEnvironment.getApplication()
        val url = "https://example.org/post"
        Downloads(app).use { store ->
            val transfer = store.add(url, Options())
            store.transition(transfer.id, Phase.RUNNING)
            assertFalse(store.skip(transfer.id, "page-one"))
            store.saved(transfer.id, listOf(SavedFile("content://a", "a.png", "image/png")), "page-one")
            store.transition(transfer.id, Phase.COMPLETE)
            store.clearFinished()
        }
        Downloads(app).use { store ->
            val sameFolder = store.add(url, Options())
            assertTrue(store.skip(sameFolder.id, "page-one"))
            assertEquals(1, store.find(sameFolder.id)?.skipped)
            val otherFolder = store.add(url, Options(destination = "content://saf/tree/another"))
            assertFalse(store.skip(otherFolder.id, "page-one"))
            val override = store.add(url, Options(skipExisting = false))
            assertFalse(store.skip(override.id, "page-one"))
        }
    }

    @Test fun schedulesSavedNetworkConstraintOnce() {
        val app = RuntimeEnvironment.getApplication()
        UnmeteredDownloads.schedule(app)
        UnmeteredDownloads.schedule(app)
        val job = app.getSystemService(JobScheduler::class.java).allPendingJobs.single()
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        assertTrue(job.isPersisted)
    }

    @Test fun retryPreservesPartialFilesAndSkipsAlreadyPublishedItems() {
        val app = RuntimeEnvironment.getApplication()
        val transferId = Downloads(app).use { store ->
            val failed = store.add("https://example.org/gallery", Options(limit = 2, skipExisting = false))
            store.transition(failed.id, Phase.RUNNING)
            store.saved(failed.id, listOf(SavedFile("content://image", "page.png", "image/png")), "page-one")
            store.partialDirectory(failed.id).apply { mkdirs() }.resolve("file.part").writeText("validated bytes")
            store.transition(failed.id, Phase.FAILED)
            val cancelled = store.add("https://example.org/cancelled", Options())
            store.cancel(cancelled.id)
            store.partialDirectory(cancelled.id).apply { mkdirs() }.resolve("file.part").writeText("stale bytes")

            assertEquals(listOf(failed.id), store.retry(null).map { it.id })
            assertEquals(Phase.CANCELLED, store.find(cancelled.id)?.phase)
            store.clearFinished(cancelledOnly = true)
            assertFalse(store.partialDirectory(cancelled.id).exists())
            assertEquals(1, store.remainingLimit(failed))
            assertTrue(store.skip(failed.id, "page-one"))
            assertEquals("validated bytes", store.partialDirectory(failed.id).resolve("file.part").readText())
            store.transition(failed.id, Phase.FAILED)
            failed.id
        }
        Downloads(app).use { store ->
            val retried = store.retry(setOf(transferId)).single()
            assertEquals(1, store.remainingLimit(retried))
            assertEquals("page.png", store.files(transferId).single().name)
            assertEquals("validated bytes", store.partialDirectory(transferId).resolve("file.part").readText())
        }
    }

    @Test fun sharedStorageNeedsRoomForWorkingAndOutputFiles() {
        val mb = 1024L * 1024
        val shared = storageShortage(120 * mb, 120 * mb, true, 60 * mb, 55 * mb, 70 * mb)
        assertEquals(StorageLocation.SHARED, shared?.location)
        assertEquals(146 * mb, shared?.required)
        val destination = storageShortage(160 * mb, 60 * mb, false, 60 * mb, 55 * mb, 70 * mb)
        assertEquals(StorageLocation.DESTINATION, destination?.location)
        assertNull(storageShortage(160 * mb, null, false, 60 * mb, 55 * mb, 70 * mb))
    }

    @Test fun clearingHistoryKeepsActiveTransfersAndSavedFiles() {
        val app = RuntimeEnvironment.getApplication()
        val saved = File(app.cacheDir, "sample.png").apply { writeText("saved media") }
        val remaining = Downloads(app).use { store ->
            val complete = store.add("https://example.org/complete", Options())
            val failed = store.add("https://example.org/failed", Options())
            val cancelled = store.add("https://example.org/cancelled", Options())
            val queued = store.add("https://example.org/queued", Options())
            val running = store.add("https://example.org/running", Options())
            val stopping = store.add("https://example.org/stopping", Options())
            store.saved(complete.id, SavedFile(saved.toURI().toString(), saved.name, "image/png"))
            store.transition(complete.id, Phase.COMPLETE)
            store.transition(failed.id, Phase.FAILED)
            store.cancel(cancelled.id)
            store.transition(running.id, Phase.RUNNING)
            store.transition(stopping.id, Phase.RUNNING)
            store.cancel(stopping.id)
            store.saved(running.id, SavedFile("content://partial", "partial.png", "image/png"))

            store.clearFinished()

            assertEquals(listOf(Phase.STOPPING, Phase.RUNNING, Phase.QUEUED),
                store.items.value.map { it.phase })
            assertTrue(store.files(complete.id).isEmpty())
            assertEquals("partial.png", store.files(running.id).single().name)
            assertEquals("saved media", saved.readText())
            listOf(stopping.id, running.id, queued.id)
        }
        Downloads(app).use { reopened ->
            assertEquals(remaining, reopened.items.value.map { it.id })
        }
    }
}
