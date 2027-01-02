package app.cove
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebDavRoundTrip {
    @Test fun partialFolderListingStopsWebDavReadsAndSync() {
        val endpoint = "https://127.0.0.1:" + System.getProperty("cove.fixture") + "/media/partial/"
        val settings = BackupSettings("",endpoint,"test","fixture","temporary test phrase",false,true)
        val folder = settings.folder(RuntimeEnvironment.getApplication())
        assertThrows(BackupIssue::class.java) { folder.snapshots() }
        assertThrows(BackupIssue::class.java) { folder.inventory() }
        assertThrows(BackupIssue::class.java) {
            MediaSync.scan(emptyList(),folder,settings.password,{ true }) {}
        }
    }

    @Test fun encryptedSnapshotOnTestWebDAV() {
        val endpoint = "https://127.0.0.1:" + System.getProperty("cove.fixture") + "/media/"
        val settings = BackupSettings("",endpoint,"test","fixture","temporary test phrase",false,true)
        val folder = settings.folder(RuntimeEnvironment.getApplication())
        val vault = IncrementalBackup(folder, settings.password, { true }) {}
        val data = "media contents".toByteArray()
        val item = BackupItem(JSONObject().put("name","sample.jpg"),data.size.toLong(),fingerprint(data.inputStream()).first) { data.inputStream() }
        val snap = vault.save(listOf(item), null, null)
        assertEquals(1, snap.uploaded)
        assertEquals(listOf(snap.name), folder.snapshots())
        val next = vault.save(listOf(item), null, snap.name)
        assertEquals(1, next.reused)
        assertEquals(2, folder.snapshots().size)
        assertEquals(1, vault.verify(next.name))
        val result = ByteArrayOutputStream()
        vault.restoreSelected(next.name, vault.browse(next.name)) { _,_,_ -> result }
        assertArrayEquals(data, result.toByteArray())
        val peer = settings.folder(RuntimeEnvironment.getApplication())
        val peerVault = IncrementalBackup(peer,settings.password,{ true }) {}
        check(MediaSync.scan(emptyList(), peer, settings.password, { true }) {}.downloads == 0)
        val first = vault.save(listOf(item),null,null,true)
        val row = LibraryEntry(1,"content://peer/test","sample.jpg","image/jpeg",item.size,item.sha256,"",123,"{}","{}","Verified")
        val other = "different contents under the same name".toByteArray()
        val second = item.copy(size = other.size.toLong(), sha256 = fingerprint(other.inputStream()).first, open = { other.inputStream() })
        val otherRow = row.copy(size = second.size, sha256 = second.sha256)
        val comparison = peerVault.coverage(next.name,listOf(row.copy(health = "Missing"),otherRow))
        assertEquals(1,comparison.candidates)
        assertEquals(1,comparison.matches)
        assertEquals(1,comparison.gaps)
        assertEquals(0,comparison.onlyInSnapshot)
        val plan = MediaSync.scan(listOf(otherRow),peer,settings.password,{ true }) {}
        assertEquals(1,plan.downloads)
        assertEquals(1,plan.upload.size)
        val received = ByteArrayOutputStream()
        peerVault.restoreSelected(first.name,plan.incoming.getValue(first.name)) { _,_,_ -> received }
        assertArrayEquals(data,received.toByteArray())
        val back = peerVault.save(listOf(second),null,null,true)
        val reverse = MediaSync.scan(listOf(row),folder,settings.password,{ true }) {}
        assertEquals(1,reverse.downloads)
        val backBytes = ByteArrayOutputStream()
        vault.restoreSelected(back.name,reverse.incoming.getValue(back.name)) { _,_,_ -> backBytes }
        assertArrayEquals(other,backBytes.toByteArray())
        assertFalse(MediaSync.scan(listOf(row,otherRow),folder,settings.password,{ true }) {}.hasChanges)
        assertEquals(2,folder.snapshots().size)
        assertEquals(2,folder.syncBatches().size)
        val audit = vault.reviewStorage()
        assertEquals(2,audit.snapshots)
        assertEquals(2,audit.batches)
        assertEquals(4L,audit.references)
        assertEquals(3,audit.objects)
        assertEquals(0,audit.unknownSizes)
        assertEquals(0,audit.additional)
        assertEquals(1,audit.copies)
        assertEquals(0,audit.broken)
        assertTrue(audit.knownBytes > 0)
        assertEquals(audit,peerVault.reviewStorage())

        // Exercise both UI save paths against a real HTTPS provider, then reopen the catalog.
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val otherFile = otherRow.copy(uri="content://peer/other")
        val resolver = org.robolectric.Shadows.shadowOf(app.contentResolver)
        resolver.registerInputStreamSupplier(android.net.Uri.parse(row.uri)) { data.inputStream() }
        resolver.registerInputStreamSupplier(android.net.Uri.parse(otherFile.uri)) { other.inputStream() }
        app.library.insert(row)
        app.library.insert(otherFile)
        app.library.refresh()
        val entries = app.library.entries.value
        assertEquals(2,entries.size)
        val full = BackupJobs.save(app,settings,emptySet(),{ true }) {}
        val one = BackupJobs.save(app,settings,setOf(entries.first().id),{ true }) {}
        val key = settings.snapshotKey()
        assertEquals(one,app.backupPreferences.latestSnapshot(key))
        assertEquals(full,app.backupPreferences.getString(key,null))
        assertEquals(1,peerVault.coverage(one,entries).matches)
        assertEquals(2,peerVault.coverage(full,entries).matches)
        assertEquals(2,peerVault.verify(full))
        assertEquals(1,peerVault.verify(one))

        val prefs = app.backupPreferences
        BackupJobs.verify(app,settings,full,{ true }) {}
        val event = VerificationHistory.read(prefs).first()
        assertEquals(CheckKind.SNAPSHOT,event.kind)
        assertEquals(CheckResult.PASSED,event.result)
        assertEquals(2,event.checked)
        val auditReport = peerVault.audit(full)
        assertEquals(2,auditReport.entries.size)
        assertEquals(0,auditReport.issues.size)
        val partial = peerVault.verifyBatch(full,null,maxObjects=1) { cursor ->
            prefs.commitChecked { putString(MEDIA_CURSOR,cursor) }
        }
        assertEquals(BatchCheck(1,1,2),partial)
        assertTrue(prefs.contains(MEDIA_CURSOR))
        val resumed = IncrementalBackup(settings.folder(app),settings.password,{ true }) {}
        assertTrue(prefs.checkBackupMedia(resumed,full) { true }.contains("Checked 1 media ZIP"))
        assertFalse(prefs.contains(MEDIA_CURSOR))

        val missing = auditReport.entries.first().zip
        val damagedView = object : BackupFolder by peer {
            override fun read(name: String, consume: (java.io.InputStream) -> Unit) {
                if (name == missing) throw java.io.FileNotFoundException()
                peer.read(name,consume)
            }
            override fun size(name: String) = if (name == missing) null else peer.size(name)
        }
        val recovery = IncrementalBackup(damagedView,settings.password,{ true }) {}
        val damage = recovery.audit(full)
        assertTrue(damage.canRebuild)
        org.robolectric.shadows.ShadowStatFs.registerStats(app.cacheDir,900_000,800_000,800_000)
        val replacement = recovery.rebuild(damage,listOf(item,second),app.cacheDir)
        assertEquals(1,replacement.uploaded)
        assertEquals(1,replacement.reused)
        assertEquals(2,recovery.verify(replacement.name))
        assertEquals(2,peerVault.verify(full))
        assertEquals(peerVault.browse(full),peerVault.browse(replacement.name))
    }

    @Test fun selectOneEncryptedFileOnWebDAV() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val endpoint = "https://127.0.0.1:" + System.getProperty("cove.fixture") + "/media/"
        val settings = BackupSettings("",endpoint,"test","fixture","temporary test phrase",false)
        val target = DavTarget(settings,"sample.zip")
        val rows = listOf("one","two","three").map { name ->
            val bytes = name.toByteArray()
            BackupItem(JSONObject().put("name","$name.png"),bytes.size.toLong(),
                fingerprint(bytes.inputStream()).first) { bytes.inputStream() }
        }
        target.save { out -> BackupArchive(settings.password).write(out, rows) }
        BackupJobs.verifyZip(app,settings,null,"sample.zip",{ true }) {}
        val event = VerificationHistory.read(app.backupPreferences).first()
        assertEquals(CheckKind.ZIP,event.kind)
        assertEquals(CheckResult.PASSED,event.result)
        assertEquals(3,event.checked)
        val catalog = BackupJobs.browseZip(app,settings,null,"sample.zip",{ true }) {}
        assertEquals(3,catalog.rows.size)
        val missing = LibraryEntry(1,"content://fixture/unavailable","renamed.png","image/png",
            rows[1].size,rows[1].sha256,"",0L,"{}","{}","Missing")
        val selected = recoverySelection(catalog.rows,listOf(missing)).additions(emptyList())
        assertEquals(listOf(catalog.rows[1]),selected)
        val exported = ByteArrayOutputStream()
        writeLibraryReport(exported,listOf(missing),ReportFormat.JSON,false)
        val report = parseFileReport(exported.toByteArray().inputStream()) { true }
        val fromReport = reportSelection(catalog.rows,report).additions(emptyList())
        assertEquals(selected,fromReport)
        val plan = planRestore(selected,listOf(missing),1000L) { "" }
        assertEquals(3L,plan.total)
        assertTrue(plan.verified.isEmpty())
        val output = android.net.Uri.withAppendedPath(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,"42")
        val bytes = ByteArrayOutputStream()
        val shadow = org.robolectric.Shadows.shadowOf(app.contentResolver)
        val destination = android.os.Environment.getExternalStorageDirectory()
        org.robolectric.shadows.ShadowStatFs.registerStats(app.cacheDir,900_000,800_000,800_000)
        DownloadsProvider.install(42)
        shadow.registerOutputStream(output,bytes)
        shadow.registerInputStreamSupplier(output) { bytes.toByteArray().inputStream() }
        org.robolectric.shadows.ShadowStatFs.registerStats(destination,900_000,0,0)
        val failure = assertThrows(BackupIssue::class.java) {
            BackupJobs.restoreZipSelection(app,settings,catalog,selected,{ true }) {}
        }
        assertTrue(failure.message.orEmpty().contains("Free up space"))
        assertEquals(0,bytes.size())
        assertTrue(app.library.entries.value.isEmpty())
        org.robolectric.shadows.ShadowStatFs.registerStats(destination,900_000,800_000,800_000)
        BackupJobs.restoreZipSelection(app,settings,catalog,fromReport,{ true }) {}
        assertEquals("two",bytes.toString())
        assertEquals("two.png",app.library.entries.value.single().name)
    }
}
