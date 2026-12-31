package app.cove

import android.app.job.JobScheduler
import android.net.Uri
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreservationTest {
    private val app get() = RuntimeEnvironment.getApplication() as CoveApp
    private val url = "https://example.org/photo?token=private#fragment"
    private val original = "saved bytes".toByteArray()
    private val sha = fingerprint(original.inputStream()).first

    @Test fun archiveOptionsAndSafeTemplates() {
        val options = Options(backend = Backend.STREAMLINK, recording = true, recordSeconds = 240,
            segmentSeconds = 60, archiveMode = true, pattern = "{name} {id}", folderPattern = "{creator}/{site}")
        assertEquals(options, Options.read(options.json().toString()))
        assertEquals(Options(), Options.read("{}"))
        val t = Transfer(31,url,options)
        assertEquals("sample 31", t.expand(options.pattern, "sample", JSONObject()))
        val unsafe = t.expand("{creator}", "sample", JSONObject().put("creator", "../bad/path"))
        assertFalse(unsafe.contains('/'))
        assertFalse(unsafe.startsWith("."))
        assertEquals("https://example.org/photo", safeSource(url))
    }

    @Test fun newArchiveLayoutIsNotSkippedAfterAnOrdinaryDownload() {
        val store = app.downloads
        val ordinary = store.add(url, Options())
        store.saved(ordinary.id, listOf(SavedFile("content://test/1", "photo.jpg", "image/jpeg")), "photo")
        assertTrue(store.skip(store.add(url, Options()).id, "photo"))
        assertFalse(store.skip(store.add(url, Options(archiveMode = true)).id, "photo"))
        assertFalse(store.skip(store.add(url, Options(folderPattern = "{creator}")).id, "photo"))
    }

    @Test fun interruptedLiveRecordingWaitsForManualRecoveryEvenOnUnmeteredNetworks() {
        val id = Downloads(app).use { store ->
            val t = store.add(url, Options(backend = Backend.STREAMLINK, recording = true, unmetered = true))
            store.transition(t.id, Phase.RUNNING)
            t.id
        }
        Downloads(app).use { store ->
            assertNull(store.next(true))
            assertEquals(Phase.FAILED, store.find(id)?.phase)
            assertTrue(store.find(id)!!.reason.contains("recover"))
            assertEquals(id, store.retry(setOf(id), manual = true).single().id)
        }
    }

    @Test fun archivePublishesMediaAndPortableSidecars() {
        val t = app.downloads.add(url, Options(archiveMode = true))
        app.downloads.transition(t.id, Phase.RUNNING)
        val folder = File(app.cacheDir,"preserve").also { it.mkdirs() }
        val file = File(folder, "lake.jpg").also { it.writeBytes(original) }
        val shadow = Shadows.shadowOf(app.contentResolver)
        shadow.setNextDatabaseIdForInserts(100)
        val streams = (101..105).map {
            ByteArrayOutputStream().also { output ->
                val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it.toString())
                shadow.registerOutputStream(uri, output)
                shadow.registerInputStreamSupplier(uri) { output.toByteArray().inputStream() }
            }
        }
        val listener = TransferListener(app, t, folder) { true }
        listener.metadata(JSONObject().put("creator","Artist").put("description","A lake").toString())
        listener.save(JSONArray(listOf(file.path)).toString(), "photo")
        assertArrayEquals(original, streams[0].toByteArray())
        assertEquals("Artist", JSONObject(streams[1].toString()).getJSONArray("files").getJSONObject(0).getString("creator"))
        assertFalse(streams[2].toString().contains("private"))
        assertEquals("A lake", streams[3].toString())
        assertTrue(streams[4].toString().contains("$sha  media/lake.jpg"))
        assertEquals(4, streams[4].toString().trim().lines().size)
        val record = app.library.entries.value.single()
        assertEquals(sha, record.sha256)
        assertEquals(1, app.downloads.files(t.id).size)
    }

    @Test fun historyClearingAndHashBasedDetection() {
        val uri = Uri.parse("content://test/1")
        val t = app.downloads.add(url, Options())
        val file = SavedFile(uri.toString(), "sea.jpg","image/jpeg")
        app.downloads.saved(t.id,file)
        app.downloads.transition(t.id,Phase.COMPLETE)
        app.downloads.clearFinished()
        val library = app.library
        var data = original
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { data.inputStream() }
        library.verify(library.entries.value)
        val item = library.entries.value.single()
        assertEquals(sha, item.sha256)
        assertEquals(item, library.duplicate(sha,"") { false })
        assertNull(library.duplicate(sha,"content://another") { false })
        library.edit(setOf(item.id), true,"Nature","blue, waves")
        val tagged = library.entries.value.single()
        assertTrue(tagged.favorite && tagged.matches("NATURE waves example"))
        data = "changed".toByteArray()
        assertNull(library.duplicate(sha,"") { false })
        library.verify(library.entries.value)
        val damaged = library.entries.value.single()
        assertEquals("Changed",damaged.health)
        assertEquals(sha,damaged.sha256)
        assertFalse(damaged.json().has("uri"))
        assertFalse(damaged.json().toString().contains("private"))
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { throw FileNotFoundException() }
        library.verify(library.entries.value)
        assertEquals("Missing", library.entries.value.single().health)
    }

    @Test fun feedsRestrictHostsAndRejectDoctypes() {
        val rss = """<rss><channel><item><title>First</title><enclosure url="https://media.example.org/item.mp4"/></item>
            <item><link>https://other.example.org/item</link></item></channel></rss>"""
        assertEquals(listOf("https://media.example.org/item.mp4"),
            parseFeed(rss.toByteArray(), setOf("media.example.org")).keys.toList())
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Sample</title>
            <link rel="alternate" href="https://example.org/post"/></entry></feed>"""
        assertTrue(parseFeed(atom.toByteArray(), setOf("example.org")).containsKey("https://example.org/post"))
        assertThrows(IllegalArgumentException::class.java) {
            parseFeed("<!DOCTYPE rss><rss/>".toByteArray(),emptySet())
        }
    }

    @Test fun schedulesHaveExplicitConstraintsAndPauseOnRestore() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        val source = Watch(0, url, SourceKind.PAGE, Options(unmetered = true),
            24, true, true, true, System.currentTimeMillis())
        val live = app.subscriptions.add(source)
        assertTrue(checkNotNull(jobs.getPendingJob(live.id)).isRequireCharging)
        assertTrue(checkNotNull(jobs.getPendingJob(live.id)).isPersisted)
        val day = ZonedDateTime.now().withHour(13)
        assertEquals(day.plusDays(1).toLocalDate().atStartOfDay(day.zone).toInstant().toEpochMilli(),
            windowTime(day.toInstant().toEpochMilli(), true))
        app.downloads.bookmark(url,"Example",Options(destination="content://do-not-restore"))
        val t = app.downloads.add(url, Options())
        val snapshot = backupState(app)
        assertFalse(snapshot.toString().contains("do-not-restore"))
        app.downloads.cancel(t.id)
        app.downloads.clearFinished()
        app.subscriptions.change(live, remove = true)
        restoreState(app,snapshot)
        assertFalse(app.subscriptions.watches.value.single().enabled)
        assertTrue(jobs.allPendingJobs.isEmpty())
        assertFalse(app.downloads.items.value.single().phase.active)
    }

    @Test fun dashboardCountsUniqueUrisAndExcludesMissingCopiesFromDuplicateEstimates() {
        val a = LibraryEntry(11,"content://test/1","lake.jpg","image/jpeg",100L,sha,
            url,System.currentTimeMillis(),"{}","{}","Verified")
        val rows = listOf(a,a.copy(id=12),a.copy(id=13,uri="content://test/2"),
            a.copy(id=14,uri="content://test/3",health="Missing"))
        val stats = LibraryStats(rows, java.time.LocalDate.now())
        assertEquals(300L,stats.bytes)
        assertEquals(100L,stats.duplicateBytes)
        assertEquals(2,stats.groups.single().locations)
        assertEquals(3,stats.groups.single().files.size)
        val shared = duplicateGroups(rows.take(2))
        assertEquals(1,shared.single().locations)
        assertEquals(0L,shared.single().extraBytes)
        assertTrue(duplicateGroups(listOf(a,a.copy(id = 15,size = 98))).isEmpty())
        assertEquals(1,stats.issues)
        assertEquals(3,stats.verified)
        assertEquals(4,stats.week.sumOf { it.second })
    }

    @Test fun changeHistoryIsBoundedAndDoesNotFlagOlderEntriesWithoutRevisions() {
        val watch = Watch(1001,url,SourceKind.PAGE,Options(),24,false,false,true,0L,
            seen = mapOf("first" to "Photo","second" to "Video","third" to "Old","fourth" to "Legacy"),
            revisions = mapOf("first" to "abc","second" to "def"), refreshEdits = true,
            history = List(20) { "event $it" })
        val current = mapOf("first" to "Photo","second" to "Renamed","fourth" to "Legacy","fifth" to url)
        val changes = ListingChanges(watch, current, mapOf("first" to "xyz","fourth" to "fresh"))
        assertEquals(listOf("first","second"),changes.edited)
        assertEquals(setOf("fifth"),changes.added)
        assertEquals(setOf("third"),changes.missing)
        val history = changes.history(1234L,true)
        assertEquals(20,history.size)
        assertTrue(history.first().contains("Preview only"))
        assertFalse(history.first().contains("private"))
        assertEquals(watch, Watch.read(watch.json()))
        assertEquals(watch.history,ListingChanges(watch,watch.seen,watch.revisions).history(456L,false))
    }

    @Test fun maintenanceIsOptInAndCanBeDisabled() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        assertTrue(jobs.allPendingJobs.isEmpty())
        app.preferences().edit().putBoolean("autoVerify",true).apply()
        Maintenance.schedule(app)
        assertTrue(jobs.allPendingJobs.single().isPeriodic)
        app.preferences().edit().putBoolean("autoVerify",false).apply()
        Maintenance.schedule(app)
        assertTrue(jobs.allPendingJobs.isEmpty())
    }
}
