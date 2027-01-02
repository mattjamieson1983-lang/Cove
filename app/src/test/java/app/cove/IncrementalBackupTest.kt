package app.cove

import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncrementalBackupTest {
    private class Folder : BackupFolder {
        val storage = mutableMapOf<String, ByteArray>()
        var corruptWrites = false
        override fun put(name: String, write: (OutputStream) -> Unit) {
            check(name !in storage)
            val out = ByteArrayOutputStream()
            write(out)
            storage[name] = if (corruptWrites) out.toByteArray().copyOf(9) else out.toByteArray()
        }
        override fun read(name: String, consume: (InputStream) -> Unit) =
            storage.getValue(name).inputStream().use(consume)
        override fun size(name: String) = storage[name]?.size?.toLong()
        override fun snapshots() = storage.keys.filter { snapshotName.matches(it) }
        override fun syncBatches() = storage.keys.filter { syncBatchName.matches(it) }
        override fun inventory() = storage.filterKeys(::isStorageRecord).mapValues { it.value.size.toLong() }
        fun objects() = storage.keys.filter { it.startsWith("cove-media-") }
    }

    private val folder = Folder()
    private val secret = "private test passphrase"
    private val vault = IncrementalBackup(folder, secret, { true }) {}
    private val sync = BackupSettings("","https://dav.example.org/cove","","", secret,false,true)
    private var opened = 0
    private fun item(name: String, data: String): BackupItem {
        val bytes = data.toByteArray()
        return BackupItem(JSONObject().put("name",name), bytes.size.toLong(), fingerprint(bytes.inputStream()).first) {
            opened++
            bytes.inputStream()
        }
    }

    private fun entry(id: Long, item: BackupItem) = LibraryEntry(id, "content://local/$id",
        item.metadata.getString("name"),"image/jpeg",item.size,item.sha256,"",123,"{}","{}","Verified")

    @Test fun dailyMediaCheckResumesByObjectNameAndWrapsAfterEveryUniqueZip() {
        val items = List(5) { item("item-$it.jpg","file-$it") }
        val name = vault.save(items + items.take(2),null,null).name
        val order = folder.objects().sorted()
        val opened = mutableListOf<String>()
        val view = object : BackupFolder by folder {
            override fun read(name: String, consume: (InputStream) -> Unit) {
                if (blobName.matches(name)) opened.add(name)
                folder.read(name,consume)
            }
            override fun put(name: String, write: (OutputStream) -> Unit) = error("Read only")
        }
        val reader = IncrementalBackup(view,secret,{true}) {}
        var cursor: String? = null
        assertEquals(BatchCheck(2,2,5),reader.verifyBatch(name,cursor,maxObjects = 2) { cursor = it })
        assertEquals(order[1],cursor)
        val next = vault.save(items,null,name).name
        assertEquals(BatchCheck(1,3,5),reader.verifyBatch(next,cursor,targetBytes = 1) { cursor = it })
        assertEquals(order[2],cursor)
        assertEquals(BatchCheck(2,5,5),reader.verifyBatch(next,cursor) { cursor = it })
        assertNull(cursor)
        assertEquals(order,opened)
        reader.verifyBatch(next,cursor,maxObjects = 1) { cursor = it }
        assertEquals(order.first(),cursor)
        assertEquals(order.first(),opened.last())
    }

    @Test fun failedDailyVerificationRetriesTheSameObjectAndLeavesPreviousCopiesAlone() {
        val name = vault.save(List(3) { item("$it.jpg","file-$it") },null,null).name
        val order = folder.objects().sorted()
        val original = folder.storage.getValue(order[1])
        val prefs = (RuntimeEnvironment.getApplication() as CoveApp).backupPreferences
        folder.storage[order[1]] = original.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        assertThrows(BackupIssue::class.java) { prefs.checkBackupMedia(vault,name) { true } }
        assertEquals(order[0],prefs.getString(MEDIA_CURSOR,null))
        assertThrows(InterruptedIOException::class.java) { prefs.checkBackupMedia(vault,name) { false } }
        assertEquals(order[0],prefs.getString(MEDIA_CURSOR,null))
        folder.storage[order[1]] = original
        val interrupted = VerificationHistory.read(prefs).first()
        assertEquals(CheckKind.BATCH,interrupted.kind)
        assertEquals(CheckResult.FAILED,interrupted.result)
        assertTrue(prefs.checkBackupMedia(vault,name) { true }.contains("Checked 2 media ZIPs"))
        val resumed = VerificationHistory.read(prefs).first()
        assertEquals(CheckKind.BATCH,resumed.kind)
        assertEquals(CheckResult.PASSED,resumed.result)
        assertEquals(2,resumed.checked)
        assertFalse(prefs.contains(MEDIA_CURSOR))
        assertEquals(3,vault.verify(name))
    }

    @Test fun cancelledJobDoesNotOpenTheSnapshotOrReportAnAccessError() {
        val name = vault.save(listOf(item("photo.png","image")),null,null).name
        val prefs = (RuntimeEnvironment.getApplication() as CoveApp).backupPreferences
        var running = false
        var reads = 0
        val failing = object : BackupFolder by folder {
            override fun read(name: String, consume: (InputStream) -> Unit) {
                reads++
                running = false
                throw IOException("provider closed")
            }
        }
        val reader = IncrementalBackup(failing,secret,{ true }) {}
        assertThrows(InterruptedIOException::class.java) { prefs.checkBackupMedia(reader,name) { running } }
        assertEquals(0,reads)
        running = true
        assertThrows(InterruptedIOException::class.java) { prefs.checkBackupMedia(reader,name) { running } }
        assertEquals(1,reads)
        assertFalse(prefs.contains(MEDIA_CURSOR))
    }

    @Test fun cancelledBatchResumesAndEmptySnapshotClearsTheCursor() {
        val items = List(4) { item("$it.jpg","file-$it") }
        val name = vault.save(items,null,null).name
        var cursor: String? = null
        var running = true
        val check = IncrementalBackup(folder,secret,{ running }) {}
        assertThrows(InterruptedIOException::class.java) {
            check.verifyBatch(name,null) { cursor = it; running = false }
        }
        assertEquals(folder.objects().minOrNull(),cursor)
        val empty = vault.save(emptyList(),null,name).name
        assertEquals(BatchCheck(0,0,0),vault.verifyBatch(empty,cursor) { cursor = it })
        assertNull(cursor)
        val batch = vault.save(items,null,null,true).name
        assertThrows(IllegalArgumentException::class.java) { vault.verifyBatch(batch,null) {} }
    }

    private fun rebuildCache() = RuntimeEnvironment.getApplication().cacheDir.also {
        ShadowStatFs.registerStats(it,900_000,800_000,800_000)
    }

    @Test fun rebuildingCreatesSeparateVerifiedCopiesWithOriginalStateAndSharedFiles() {
        val good = item("still.jpg","good")
        val bad = item("house.jpg","changed")
        val copy = item("house copy.jpg","changed")
        val missing = item("tree.jpg","missing")
        val state = JSONObject().put("custom","saved state")
        bad.metadata.put("title","Source title")
        val name = vault.save(listOf(bad,copy,good,missing),state,null).name
        val ids = folder.objects()
        folder.storage.remove(ids[2])
        val data = folder.storage.getValue(ids.first())
        folder.storage[ids.first()] = data.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        val before = folder.storage.mapValues { it.value.copyOf() }
        val review = vault.audit(name)
        assertTrue(review.canRebuild)
        val changed = bad.copy { "altered".byteInputStream() }
        val cache = rebuildCache()
        val result = vault.rebuild(review,listOf(changed,copy,missing),cache)
        assertEquals(2,result.uploaded)
        assertEquals(2,result.reused)
        assertNotEquals(name,result.name)
        assertEquals(2,folder.snapshots().size)
        before.forEach { (key,bytes) -> assertArrayEquals(bytes,folder.storage.getValue(key)) }
        assertTrue(vault.audit(result.name).issues.isEmpty())
        assertEquals(3,vault.verify(result.name))
        assertEquals(3,vault.audit(name).issues.size)
        assertEquals(vault.browse(name),vault.browse(result.name))
        val recovered = vault.restore(result.name,null) { _,_,_ -> VerificationSink }
        assertEquals("saved state",recovered!!.getString("custom"))
        assertFalse(cache.listFiles().orEmpty().any { it.name.startsWith("cove-rebuild-") })
    }

    @Test fun rebuildingRefusesAnUnverifiedLocalCopyOrChangedSnapshotWithoutUploading() {
        val photo = item("photo.png","original")
        val name = vault.save(listOf(photo),null,null).name
        val zip = folder.objects().single()
        val bytes = folder.storage.remove(zip)!!
        val report = vault.audit(name)
        val cache = rebuildCache()
        for (choices in listOf(emptyList(),listOf(photo.copy { "modified".byteInputStream() }))) {
            assertThrows(BackupIssue::class.java) { vault.rebuild(report,choices,cache) }
            assertEquals(setOf(name),folder.storage.keys)
        }
        folder.storage[zip] = bytes
        assertThrows(BackupIssue::class.java) { vault.rebuild(report,listOf(photo),cache) }
        assertFalse(vault.audit(name).canRebuild)
        folder.storage.remove(zip)
        val unrelated = vault.save(listOf(photo),JSONObject().put("other","value"),null).name
        folder.storage[name] = folder.storage.getValue(unrelated)
        val before = folder.storage.keys.toSet()
        assertThrows(BackupIssue::class.java) { vault.rebuild(report,listOf(photo),cache) }
        assertEquals(before,folder.storage.keys)
        assertFalse(cache.listFiles().orEmpty().any { it.name.startsWith("cove-rebuild-") })
    }

    @Test fun cancelledOrFailedRebuildLeavesOriginalIndexesAndMediaInPlace() {
        val photo = item("bridge.png","bridge")
        val name = vault.save(listOf(photo),null,null).name
        folder.storage.remove(folder.objects().single())
        val report = vault.audit(name)
        val cache = rebuildCache()
        val indexBytes = folder.storage.getValue(name).copyOf()
        var running = true
        val cancel = IncrementalBackup(folder,secret,{running}) {
            if (it.startsWith("Rebuilding media")) running = false
        }
        assertThrows(InterruptedIOException::class.java) { cancel.rebuild(report,listOf(photo),cache) }
        assertEquals(listOf(name),folder.snapshots())
        assertTrue(folder.objects().isEmpty())
        folder.corruptWrites = true
        assertThrows(BackupIssue::class.java) { vault.rebuild(report,listOf(photo),cache) }
        assertEquals(listOf(name),folder.snapshots())
        assertArrayEquals(indexBytes,folder.storage.getValue(name))
        assertFalse(cache.listFiles().orEmpty().any { it.name.startsWith("cove-rebuild-") })
    }

    @Test fun stagingCannotLeakAnOriginalIfTheAppStopsOrSourceChanges() {
        val cache = rebuildCache()
        val photo = item("private.png","expected")
        val file = AuditFile(0,"private.png","missing.zip",photo.size,photo.sha256,AuditResult.MISSING)
        var uploaded = false
        withVerifiedCopy(file,listOf(photo),cache,{true}) { verified ->
            assertFalse(cache.listFiles().orEmpty().any { it.name.startsWith("cove-rebuild-") })
            assertArrayEquals("expected".toByteArray(),verified.open().use { it.readBytes() })
            uploaded = true
        }
        assertTrue(uploaded)
        val changed = photo.copy { "tampered".byteInputStream() }
        assertThrows(BackupIssue::class.java) {
            withVerifiedCopy(file,listOf(changed),cache,{true}) { fail("Unverified data reached upload") }
        }
    }

    @Test fun lowSpaceCheckPreventsStagingOrUploadingAnOriginal() {
        val photo = item("example.png","unchanged")
        val name = vault.save(listOf(photo),null,null).name
        folder.storage.remove(folder.objects().single())
        val report = vault.audit(name)
        val cache = rebuildCache()
        ShadowStatFs.registerStats(cache,100,1,1)
        val previous = opened
        val error = assertThrows(BackupIssue::class.java) { vault.rebuild(report,listOf(photo),cache) }
        assertTrue(error.message.orEmpty().contains("Free space"))
        assertEquals(previous,opened)
        assertEquals(setOf(name),folder.storage.keys)
    }

    @Test fun auditListsEachFileAndChecksSharedObjectsOnceAfterMultipleFailures() {
        val good = item("good.jpg","good")
        val bad = item("bad.jpg","changed")
        val absent = item("missing.jpg","missing")
        val unreadable = item("private.jpg","denied")
        val copy = item("copy.jpg","changed")
        val name = vault.save(listOf(bad,absent,unreadable,copy,good),null,null).name
        val ids = folder.objects()
        val previous = folder.storage.getValue(ids[0])
        folder.storage[ids[0]] = previous.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        folder.storage.remove(ids[1])
        val visited = mutableListOf<String>()
        val guarded = object : BackupFolder by folder {
            override fun put(name: String, write: (OutputStream) -> Unit) = error("Read only")
            override fun read(name: String, consume: (InputStream) -> Unit) {
                if (blobName.matches(name)) visited.add(name)
                if (name == ids[2]) throw SecurityException("private account info")
                folder.read(name,consume)
            }
        }
        val report = IncrementalBackup(guarded,secret,{true}) {}.audit(name)
        assertEquals(ids,visited)
        assertEquals(4,report.unique)
        assertEquals(3,report.affected)
        assertEquals(4,report.issues.size)
        assertEquals(0,report.skipped)
        assertEquals(listOf("FAILED","MISSING","UNREADABLE","FAILED","VERIFIED"),report.entries.map { it.result.name })
        assertEquals("copy.jpg",report.issues.last().name)
        val output = ByteArrayOutputStream()
        writeAuditCsv(output,report) { true }
        val csv = output.toString("UTF-8")
        assertTrue(csv.contains("missing.jpg"))
        assertTrue(csv.contains(ids[0]))
        assertFalse(csv.contains("private account info"))
        assertFalse(csv.contains(secret))
        assertEquals(6,csv.trim().lines().size)
    }

    @Test fun auditDistinguishesDisconnectionAndCancellationAndRejectsAChangedIndex() {
        val name = vault.save(List(3) { item("$it.png","body-$it") },null,null).name
        val down = object : BackupFolder by folder {
            override fun read(name: String, consume: (InputStream) -> Unit) {
                if (blobName.matches(name)) throw java.net.UnknownHostException()
                folder.read(name,consume)
            }
        }
        val report = IncrementalBackup(down,secret,{true}) {}.audit(name)
        assertEquals(2,report.skipped)
        assertEquals(3,report.issues.size)
        assertFalse(report.summary.startsWith("Snapshot verified"))
        assertThrows(InterruptedIOException::class.java) { IncrementalBackup(folder,secret,{false}) {}.audit(name) }
        assertThrows(InterruptedIOException::class.java) { writeAuditCsv(ByteArrayOutputStream(),report) { false } }
        val complete = vault.audit(name)
        assertTrue(complete.issues.isEmpty())
        assertEquals(3,complete.unique)
        folder.storage[name] = byteArrayOf(0,1,2)
        assertThrows(Exception::class.java) { vault.audit(name) }
    }

    @Test fun auditCsvEscapesNamesAndLeavesOutOtherMetadata() {
        val bad = item("=SUM(1,2).jpg","picture")
        bad.metadata.put("source","https://example.org/secret")
        bad.metadata.put("creator","hiddenName")
        val name = vault.save(listOf(bad),null,null).name
        val report = vault.audit(name)
        val output = ByteArrayOutputStream()
        writeAuditCsv(output,report) { true }
        val csv = output.toString("UTF-8")
        assertTrue(csv.contains("\"'=SUM(1,2).jpg\""))
        assertFalse(csv.contains("example.org"))
        assertFalse(csv.contains("hiddenName"))
    }

    @Test fun auditStopsAfterTimeoutAndPropagatesInterruptedReads() {
        val name = vault.save(List(3) { item("photo-$it.jpg","data-$it") },null,null).name
        var reads = 0
        var timeout = true
        val interrupted = object : BackupFolder by folder {
            override fun read(name: String, consume: (InputStream) -> Unit) {
                if (blobName.matches(name)) {
                    reads++
                    if (timeout) throw java.net.SocketTimeoutException()
                    throw InterruptedIOException()
                }
                folder.read(name,consume)
            }
        }
        val reader = IncrementalBackup(interrupted,secret,{ true }) {}
        val report = reader.audit(name)
        assertEquals(1,reads)
        assertEquals(2,report.skipped)
        assertEquals(AuditResult.UNREADABLE,report.entries.first().result)
        timeout = false
        assertThrows(InterruptedIOException::class.java) { reader.audit(name) }
        assertEquals(2,reads)
    }

    @Test fun compareRecordedFilesWithoutReadingOrWritingMedia() {
        val a = item("a.jpg","aa")
        val b = item("b.jpg","bb")
        val c = item("c.jpg","cc")
        val d = item("d.jpg","dd")
        val e = item("e.jpg","ee")
        val name = vault.save(listOf(a,a,b,c,d,e),null,null).name
        val objects = folder.objects()
        var reads = 0
        val readOnly = object : BackupFolder by folder {
            override fun read(name: String, consume: (InputStream) -> Unit) {
                assertTrue(snapshotName.matches(name))
                reads++
                folder.read(name,consume)
            }
            override fun put(name: String, write: (OutputStream) -> Unit) = error("Read only")
            override fun inventory() = folder.inventory().toMutableMap().apply {
                remove(objects[1])
                put(objects[2],11L)
                put(objects[3],-1L)
            }
        }
        val library = listOf(entry(1,a).copy(name = "renamed.jpg"),entry(2,a).copy(health = "Missing"),
            entry(3,a).copy(health = "Changed"),entry(4,a).copy(health = "Unavailable"),
            entry(5,b),entry(6,c),entry(7,d),entry(8,a).copy(size = 55L),
            entry(9,a).copy(sha256 = ""),entry(10,item("a.jpg","other bytes")))
        val result = IncrementalBackup(readOnly,secret,{true}) {}.coverage(name,library)
        assertEquals(1,reads)
        assertEquals(4,result.matches)
        assertEquals(6,result.gaps)
        assertEquals(9,result.attention)
        assertEquals(2,result.candidates)
        assertEquals(1,result.onlyInSnapshot)
        assertEquals(listOf("MATCH","REPAIR","REPAIR","ACCESS","MISSING","WRONG_SIZE",
            "UNKNOWN_SIZE","ABSENT","NO_HASH","ABSENT"),result.rows.sortedBy { it.entry.id }.map { it.status.name })
    }

    @Test fun comparisonRejectsUnstableOrWrongSnapshotAndHandlesAnEmptyLibrary() {
        val file = item("first.jpg","body")
        val name = vault.save(listOf(file,file),null,null).name
        val batch = vault.save(listOf(file),null,null,sync = true).name
        val library = listOf(entry(1,file))
        val empty = vault.coverage(name,emptyList())
        assertTrue(empty.rows.isEmpty())
        assertEquals(1,empty.onlyInSnapshot)
        assertThrows(BackupIssue::class.java) { vault.coverage(batch,library) }
        assertThrows(Exception::class.java) {
            IncrementalBackup(folder,"a different passphrase",{ true }) {}.coverage(name,library)
        }
        var calls = 0
        val changing = object : BackupFolder by folder {
            override fun inventory() = if (++calls == 1) folder.inventory() else emptyMap()
        }
        assertThrows(BackupIssue::class.java) {
            IncrementalBackup(changing,secret,{true}) {}.coverage(name,library)
        }
        assertThrows(InterruptedIOException::class.java) {
            IncrementalBackup(folder,secret,{false}) {}.coverage(name,library)
        }
        folder.storage.remove(name)
        assertThrows(BackupIssue::class.java) { vault.coverage(name,library) }
    }

    @Test fun storageReviewCountsReferencesAcrossSnapshotsAndSyncWithoutReadingMedia() {
        val a = item("a.jpg","same")
        val first = vault.save(listOf(a,a),null,null)
        vault.save(listOf(a),null,first.name)
        vault.save(listOf(a),null,null,sync = true)
        val stray = "cove-media-" + "1".repeat(32) + ".zip"
        folder.storage[stray] = byteArrayOf(1,2,3)
        val original = folder.storage.toMap()
        val guarded = object : BackupFolder by folder {
            override fun read(name: String, consume: (InputStream) -> Unit) {
                check(!blobName.matches(name))
                folder.read(name,consume)
            }
            override fun put(name: String, write: (OutputStream) -> Unit) = error("Read only")
        }
        val report = IncrementalBackup(guarded,secret,{true}) {}.reviewStorage()
        assertEquals(2,report.snapshots)
        assertEquals(1,report.batches)
        assertEquals(4L,report.references)
        assertEquals(3,report.objects)
        assertEquals(1,report.additional)
        assertEquals(1,report.copies)
        assertEquals(0,report.broken)
        assertEquals(stray,report.issues.single { it.kind == StorageFinding.EXTRA }.name)
        assertEquals(folder.objects().sumOf { folder.storage.getValue(it).size.toLong() },report.knownBytes)
        assertEquals(original,folder.storage)
    }

    @Test fun missingAndTruncatedObjectsAreReportedSeparatelyFromUnlistedOnes() {
        vault.save(listOf(item("a.jpg","one"),item("b.jpg","two")),null,null)
        val (a,b) = folder.objects()
        folder.storage.remove(a)
        folder.storage[b] = byteArrayOf(1)
        val report = vault.reviewStorage()
        assertEquals(2,report.broken)
        assertEquals(0,report.additional)
        assertEquals(listOf(StorageFinding.MISSING,StorageFinding.SIZE),report.issues.map { it.kind })
        assertEquals(1L,report.knownBytes)
    }

    @Test fun storageReviewRejectsChangingIncompleteOrUnreadableCatalogs() {
        assertThrows(BackupIssue::class.java) { vault.reviewStorage() }
        val index = vault.save(listOf(item("lake.jpg","content")),null,null)
        val changing = object : BackupFolder by folder {
            var pass = 0
            override fun inventory() = if (pass++ == 0) folder.inventory() else emptyMap()
        }
        assertThrows(BackupIssue::class.java) { IncrementalBackup(changing,secret,{true}) {}.reviewStorage() }
        assertThrows(InterruptedIOException::class.java) { IncrementalBackup(folder,secret,{false}) {}.reviewStorage() }
        assertThrows(BackupIssue::class.java) { IncrementalBackup(folder,"wrong-key-value",{true}) {}.reviewStorage() }
        folder.storage[index.name] = byteArrayOf(1)
        assertThrows(BackupIssue::class.java) { vault.reviewStorage() }
    }

    @Test fun parseWebDavListingPreservesUnknownSizesAndRejectsAmbiguousRecords() {
        val name = "cove-media-" + "b".repeat(32) + ".zip"
        val syncName = "cove-sync-" + "a".repeat(32) + ".zip"
        fun response(file: String, bytes: String) = """<d:response><d:href>/cove/$file</d:href>
            <d:propstat><d:prop><d:getcontentlength>$bytes</d:getcontentlength></d:prop>
            <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
        fun xml(body: String) = """<d:multistatus xmlns:d="DAV:">$body</d:multistatus>"""
        val body = response(name,"50") + response(syncName,"") + response("readme.txt","19")
        assertEquals(mapOf(name to 50L,syncName to -1L),parseStorageListing(xml(body)))
        assertThrows(BackupIssue::class.java) { parseStorageListing(xml(body + body)) }
        assertThrows(BackupIssue::class.java) { parseStorageListing(xml(body.replace("200 OK","403 Forbidden"))) }
        assertThrows(BackupIssue::class.java) { parseStorageListing(xml(response("cove-sync-invalid.zip","123"))) }
        assertThrows(Exception::class.java) { parseStorageListing("<!DOCTYPE xml>"+xml(body)) }
    }

    @Test fun twoDevicesExchangeNewMediaAndKeepBothVersionsOnce() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val local = item("lake.jpg", "local version")
        val peer = item("lake.jpg", "peer version")
        peer.metadata.put("creator","Peer").put("tags","landscapes")
        val row = entry(1, local)
        app.library.importLinked(listOf(row))
        val shadow = Shadows.shadowOf(app.contentResolver)
        shadow.registerInputStreamSupplier(Uri.parse(row.uri)) { local.open() }
        ShadowStatFs.registerStats(Environment.getExternalStorageDirectory(),900_000,800_000,800_000)
        ShadowStatFs.registerStats(app.cacheDir,900_000,800_000,800_000)
        val output = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI,"42")
        val bytes = ByteArrayOutputStream()
        DownloadsProvider.install(42)
        shadow.registerOutputStream(output,bytes)
        shadow.registerInputStreamSupplier(output) { bytes.toByteArray().inputStream() }
        vault.save(listOf(peer), null, null, sync = true)
        val before = folder.storage.size
        val plan = MediaSync.scan(app.library.entries.value,folder,secret,{ true }) {}
        assertEquals(1, plan.downloads)
        assertEquals(local.size, plan.uploadBytes)
        assertEquals(before, folder.storage.size)
        MediaSync.transfer(app,sync,plan,{ true },{},folder)
        assertEquals("peer version",bytes.toString())
        assertEquals("Peer",app.library.entries.value.first().creator)
        assertEquals("landscapes",app.library.entries.value.first().tags)
        assertEquals(setOf(local.sha256, peer.sha256),app.library.entries.value.map { it.sha256 }.toSet())
        assertEquals(2,folder.syncBatches().size)
        assertTrue(folder.snapshots().isEmpty())
        val peerPlan = MediaSync.scan(listOf(entry(2,peer)),folder,secret,{ true }) {}
        assertEquals(local.sha256,peerPlan.incoming.values.flatten().single().sha)
        assertTrue(peerPlan.upload.isEmpty())
        val repeat = MediaSync.scan(app.library.entries.value,folder,secret,{ true }) {}
        assertFalse(repeat.hasChanges)
        assertEquals(2,repeat.shared)
    }

    @Test fun syncIgnoresBackupsConsolidatesDuplicatesAndSkipsDamagedFiles() {
        val a = item("a.jpg","one")
        val b = item("b.jpg","two")
        val missing = item("c.jpg","missing")
        vault.save(listOf(a), null, null)
        repeat(2) { vault.save(listOf(b), null, null, sync = true) }
        val rows = listOf(entry(1,a),entry(2,a),entry(3,missing).copy(health = "Missing"))
        val plan = MediaSync.scan(rows,folder,secret,{ true }) {}
        assertEquals(1,plan.skipped)
        assertEquals(a.sha256,plan.upload.single().sha256)
        assertEquals(1,plan.downloads)
        assertEquals(b.sha256,plan.incoming.values.flatten().single().sha)
        assertThrows(BackupIssue::class.java) { MediaSync.scan(rows,folder,"wrong passphrase",{ true }) {} }
        assertThrows(IllegalArgumentException::class.java) { MediaSync.scan(rows,folder,"",{ true }) {} }
        assertThrows(InterruptedIOException::class.java) { MediaSync.scan(rows,folder,secret,{ false }) {} }
        assertThrows(IllegalArgumentException::class.java) {
            vault.save(listOf(a), JSONObject(), null, sync = true)
        }
    }

    @Test fun syncStopsWhenAnotherDeviceWritesAfterTheReview() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val review = MediaSync.scan(emptyList(),folder,secret,{ true }) {}
        vault.save(listOf(item("peer.jpg","new")), null, null, sync = true)
        assertThrows(BackupIssue::class.java) {
            MediaSync.transfer(app,sync,review,{ true },{},folder)
        }
        assertTrue(app.library.entries.value.isEmpty())
        assertEquals(1,folder.syncBatches().size)
    }

    @Test fun corruptIncomingMediaCannotCommitOrPublishLocalChanges() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        app.library.importLinked(listOf(entry(1,item("a.jpg","local"))))
        vault.save(listOf(item("b.jpg","peer")), null, null, sync = true)
        val review = MediaSync.scan(app.library.entries.value,folder,secret,{ true }) {}
        folder.storage[folder.objects().single()] = byteArrayOf(1,2,3)
        assertThrows(Exception::class.java) {
            MediaSync.transfer(app,sync,review,{ true },{},folder)
        }
        assertEquals(1,app.library.entries.value.size)
        assertEquals(1,folder.syncBatches().size)
    }

    @Test fun versionsKeepOriginalBytesAndApplyNewMetadataWithoutReuploading() {
        val first = vault.save(listOf(item("a.jpg","one"),item("b.png","two"),item("copy.jpg","one")), null, null)
        assertEquals(2, first.uploaded)
        assertEquals(1, first.reused)
        val second = vault.save(listOf(item("renamed.jpg","one"),item("c.jpg","three")),
            JSONObject().put("title","Later"),first.name)
        assertEquals(1, second.uploaded)
        assertEquals(3, opened)
        assertEquals(3, folder.objects().size)
        val files = mutableMapOf<String, ByteArrayOutputStream>()
        val restored = vault.restore(second.name, null) { meta, _, _ ->
            ByteArrayOutputStream().also { files[meta.getString("name")] = it }
        }
        assertEquals("Later", restored!!.getString("title"))
        assertEquals(mapOf("renamed.jpg" to "one","c.jpg" to "three"),files.mapValues { it.value.toString() })
        folder.storage.remove(second.name)
        files.clear()
        vault.restore(first.name,null) { meta,_,_ -> ByteArrayOutputStream().also { files[meta.getString("name")] = it } }
        assertEquals(3,files.size)
        assertEquals("two",files["b.png"].toString())
    }

    @Test fun missingOrTruncatedObjectsAreReuploadedAndRepairOnlyReadsRequestedMedia() {
        val files = listOf(item("a.jpg","one"),item("b.png","two"))
        val first = vault.save(files,null,null)
        folder.storage.remove(folder.objects().first())
        val out = ByteArrayOutputStream()
        vault.restore(first.name,setOf(files[1].sha256)) { _,_,_ -> out }
        assertEquals("two",out.toString())
        assertThrows(Exception::class.java) { vault.restore(first.name,null) { _,_,_ -> out } }
        val second = vault.save(files,null,first.name)
        assertEquals(1,second.uploaded)
        folder.storage[folder.objects().first()] = byteArrayOf(1)
        assertEquals(1,vault.save(files,null,second.name).uploaded)
    }

    @Test fun fullVerificationDetectsEqualLengthSubstitutionAndNeverPublishesCopies() {
        val items = listOf(item("a.jpg","one"),item("b.png","two"),item("c.jpg","one"))
        val snapshot = vault.save(items,null,null)
        assertEquals(2,vault.verify(snapshot.name))
        val name = folder.objects().first()
        val data = folder.storage.getValue(name)
        data[data.size/3] = (data[data.size/3].toInt() xor 1).toByte()
        assertTrue(vault.available(snapshot.name))
        assertThrows(Exception::class.java) { vault.verify(snapshot.name) }
        folder.storage.remove(name)
        assertFalse(vault.available(snapshot.name))
    }

    @Test fun mediaZipHeaderChangeIsDetectedForReusedSnapshotsAndSync() {
        val files = listOf(item("lake.jpg","photo"))
        val original = vault.save(files,null,null)
        val next = vault.save(files,null,original.name)
        val batch = vault.save(files,null,null,sync = true)
        assertEquals(1,next.reused)
        assertEquals(2,folder.objects().size)
        for (name in folder.objects()) {
            // Changing a local header timestamp does not change the media payload.
            val data = folder.storage.getValue(name)
            data[10] = (data[10].toInt() xor 1).toByte()
        }
        for (snapshot in listOf(original, next, batch)) {
            assertTrue(vault.available(snapshot.name))
            assertThrows(BackupIssue::class.java) { vault.verify(snapshot.name) }
            val selected = vault.browse(snapshot.name)
            assertThrows(BackupIssue::class.java) {
                vault.restoreSelected(snapshot.name,selected) { _,_,_ -> ByteArrayOutputStream() }
            }
        }
    }

    @Test fun legacySnapshotWithoutZipDigestStaysReadableAndReusable() {
        val media = item("lake.jpg","old bytes")
        val name = "cove-media-" + "a".repeat(32) + ".zip"
        val index = "cove-snapshot-20250101-100001-11111111.zip"
        val archive = BackupArchive(secret)
        folder.put(name) { archive.write(it,listOf(media)) }
        val meta = JSONObject().put("name","lake.jpg").put("size",media.size).put("sha256",media.sha256)
            .put("object",name).put("objectBytes",folder.size(name))
        folder.put(index) { archive.write(it,emptyList(),index = JSONObject().put("files",org.json.JSONArray().put(meta))) }
        assertEquals(1,vault.verify(index))
        media.metadata.put("objectSha256","untrusted metadata")
        val next = vault.save(listOf(media),null,index)
        assertEquals(1,next.reused)
        val bytes = ByteArrayOutputStream()
        vault.restore(next.name,null) { _,_,_ -> bytes }
        assertEquals("old bytes",bytes.toString())
    }

    @Test fun failedReadbackAndCancellationKeepOldSnapshot() {
        val first = vault.save(listOf(item("a.jpg","one")),null,null)
        folder.corruptWrites = true
        assertThrows(BackupIssue::class.java) { vault.save(listOf(item("b.jpg","two")),null,first.name) }
        assertEquals(listOf(first.name),folder.snapshots())
        val stopped = IncrementalBackup(folder,secret,{ false }) {}
        assertThrows(InterruptedIOException::class.java) { stopped.save(listOf(item("a.jpg","one")),null,first.name) }
        val wrong = IncrementalBackup(folder,"wrong password",{ true }) {}
        assertThrows(Exception::class.java) { wrong.restore(first.name,null) { _,_,_ -> error("Untrusted index") } }
        val out = ByteArrayOutputStream()
        vault.restore(first.name,null) { _,_,_ -> out }
        assertEquals("one",out.toString())
    }

    @Test fun selectingOneDuplicatePreservesItsOwnMetadataAndSkipsMissingObjects() {
        val chosen = item("second.jpg","one")
        chosen.metadata.put("creator","Jamie").put("collection","Sunsets")
        val snap = vault.save(listOf(item("first.jpg","one"), item("gone.jpg","two"), chosen),
            JSONObject().put("theme","Dark"),null)
        folder.storage.remove(folder.objects().last())
        val rows = vault.browse(snap.name)
        assertEquals(3,rows.size)
        assertEquals(rows[0].sha,rows[2].sha)
        assertTrue(rows[2].matches("SUNSET"))
        val out = ByteArrayOutputStream()
        vault.restoreSelected(snap.name, listOf(rows[2])) { meta, _, _ ->
            assertEquals("second.jpg",meta.getString("name"))
            assertEquals("Jamie",meta.getString("creator"))
            out
        }
        assertEquals("one",out.toString())
    }

    @Test fun staleSelectionsAbortBeforeWritingAndNeverBecomeFullRestores() {
        val a = item("first.jpg","one")
        val first = vault.save(listOf(a, item("second.jpg","two")),null,null)
        val rows = vault.browse(first.name)
        val next = vault.save(listOf(a, item("second.jpg","new")),null,first.name)
        folder.storage[first.name] = folder.storage.getValue(next.name)
        assertThrows(BackupIssue::class.java) {
            vault.restoreSelected(first.name, rows) { _,_,_ -> error("Stale choice was accepted") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            vault.restoreSelected(next.name, emptyList()) { _,_,_ -> error("Unexpected restore") }
        }
        assertThrows(Exception::class.java) {
            IncrementalBackup(folder, "wrong passphrase", { true }) {}.browse(next.name)
        }
    }

    @Test fun emptySnapshotDoesNotDeleteAnEarlierVersion() {
        val first = vault.save(listOf(item("lake.jpg","image")),null,null)
        val empty = vault.save(emptyList(),null,first.name)
        assertEquals(0,vault.verify(empty.name))
        assertEquals(1,vault.verify(first.name))
        assertEquals(1,folder.objects().size)
    }

    @Test fun webDavListingReadsOnlyDistinctVerifiedResponsesAndRejectsPartialResults() {
        val name = "cove-snapshot-20260101-140055-abcd1234.zip"
        val batch = "cove-sync-" + "b".repeat(32) + ".zip"
        fun xml(body: String) = """<d:multistatus xmlns:d="DAV:">$body</d:multistatus>"""
        fun response(file: String, code: Int=200) =
            """<d:response><d:href>/folder/$file</d:href><d:status>HTTP/1.1 $code</d:status></d:response>"""
        val both = xml(response(name) + response("readme.txt") + response(batch.replaceFirst("c","%63")))
        assertEquals(listOf(name),parseSnapshotNames(both))
        assertEquals(listOf(batch),parseSnapshotNames(both,syncBatchName))
        val export = name.removeSuffix(".zip") + "-verification.csv"
        assertEquals(listOf(name),parseSnapshotNames(xml(response(name) + response(export))))
        assertTrue(parseSnapshotNames(xml("")).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { parseSnapshotNames("<!DOCTYPE a>$both") }
        for (bad in listOf(xml(response(name) + response("",507)),xml(response(name,403)),
            xml(response(batch)+response(batch.replaceFirst("c","%63"))),
            xml("""<d:href>/folder/$name</d:href>"""),xml("""<d:response><d:href>/folder/$name</d:href></d:response>"""),
            xml(response("cove-sync-partial.zip")),xml(response(name) + "<d:error/>"),
            xml(response(name)).replace("DAV:","unrelated"))) {
            assertThrows(BackupIssue::class.java) { parseSnapshotNames(bad) }
            assertThrows(BackupIssue::class.java) { parseSnapshotNames(bad,syncBatchName) }
            assertThrows(BackupIssue::class.java) { parseStorageListing(bad) }
        }
    }

    @Test fun webDavPropertyProblemsCannotBeCountedAsSuccessfulBackupReads() {
        val name = "cove-snapshot-20260101-140055-abcd1234.zip"
        val xml = """<multistatus xmlns="DAV:"><response><href>/cove/$name</href>
            <propstat><prop><resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat>
            <propstat><prop><getcontentlength/></prop><status>HTTP/1.1 403 Forbidden</status></propstat>
            </response></multistatus>"""
        assertThrows(BackupIssue::class.java) { parseSnapshotNames(xml) }
        assertThrows(BackupIssue::class.java) { parseStorageListing(xml) }
        assertThrows(BackupIssue::class.java) { parseSnapshotNames(xml.replace("<status>HTTP/1.1 403 Forbidden</status>","")) }
        assertTrue(parseSnapshotNames(xml.replace(name,"")).isEmpty())
    }

    @Test fun repairKeepsCatalogIdentityAndEditsAndNeverWritesToDamagedUri() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val originals = DownloadsProvider.install(authority = "example")
        val original = Uri.parse("content://example/old")
        val shadow = Shadows.shadowOf(app.contentResolver)
        val row = item("original.jpg","original bytes")
        val old = "different bytes".toByteArray()
        shadow.registerInputStreamSupplier(original) { old.inputStream() }
        app.library.importLinked(listOf(LibraryEntry(0, original.toString(), "original.jpg", "image/jpeg",
            row.size, row.sha256, "", 123, "{}", """{"tags":"lake","favorite":true}""")))
        app.library.verify(app.library.entries.value)
        val damaged = app.library.entries.value.single()
        assertEquals("Changed",damaged.health)
        val snapshot = vault.save(listOf(row),null,null)
        val settings = BackupSettings("","","","",secret,false,true)
        val output = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI,"42")
        val bytes = ByteArrayOutputStream()
        ShadowStatFs.registerStats(Environment.getExternalStorageDirectory(),900_000,800_000,800_000)
        ShadowStatFs.registerStats(app.cacheDir,900_000,800_000,800_000)
        DownloadsProvider.install(42)
        shadow.registerOutputStream(output,bytes)
        shadow.registerInputStreamSupplier(output) { bytes.toByteArray().inputStream() }
        val result = app.restoreBackup(null,settings,{ true },{},snapshot.name,true,folder)
        assertTrue(result.contains("Repaired 1 of 1"))
        val repaired = app.library.entries.value.single()
        assertEquals(damaged.id,repaired.id)
        assertEquals(damaged.metadata,repaired.metadata)
        assertEquals(output.toString(),repaired.uri)
        assertEquals("original bytes",bytes.toString())
        assertEquals("Verified",repaired.health)
        assertTrue(originals.deleted.isEmpty())
    }
}
