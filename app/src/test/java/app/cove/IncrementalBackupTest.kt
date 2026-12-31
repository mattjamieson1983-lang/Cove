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
        fun objects() = storage.keys.filter { it.startsWith("cove-media-") }
    }

    private val folder = Folder()
    private val secret = "private test passphrase"
    private val vault = IncrementalBackup(folder, secret, { true }) {}
    private var opened = 0
    private fun item(name: String, data: String): BackupItem {
        val bytes = data.toByteArray()
        return BackupItem(JSONObject().put("name",name), bytes.size.toLong(), fingerprint(bytes.inputStream()).first) {
            opened++
            bytes.inputStream()
        }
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

    @Test fun webDavListingIgnoresForeignPathsAndRejectsDoctype() {
        val name = "cove-snapshot-20260101-140055-abcd1234.zip"
        val xml = """<d:multistatus xmlns:d="DAV:"><d:href>/folder/$name</d:href>
            <d:href>/wrong.bin</d:href><d:href>/folder/$name</d:href><d:href>../unsafe.zip</d:href></d:multistatus>"""
        assertEquals(listOf(name),parseSnapshotNames(xml))
        assertThrows(IllegalArgumentException::class.java) { parseSnapshotNames("<!DOCTYPE a>$xml") }
    }

    @Test fun repairKeepsCatalogIdentityAndEditsAndNeverWritesToDamagedUri() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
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
        shadow.setNextDatabaseIdForInserts(41)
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
        assertFalse(original in shadow.deletedUris)
    }
}
