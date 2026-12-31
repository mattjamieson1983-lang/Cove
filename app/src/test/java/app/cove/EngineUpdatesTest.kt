package app.cove

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test

class EngineUpdatesTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val bundled = EngineState("1.0","1.0")
    private val release = CoveRelease("2.5.1",true,"8.1.4","",0L)

    @Test fun updateChecksEveryProjectAndInstallsOnlyTheExactOfferedVersion() {
        val calls = mutableListOf<String>()
        val updates = EngineUpdates(scope, { engine,action,wanted ->
            calls.add("${engine.project} $action")
            when (action) {
                "check" -> if (engine == PythonEngine.VIDEO) bundled else bundled.copy(available = "2.0")
                "install" -> {
                    assertEquals("2.0",wanted)
                    bundled.copy(version = wanted,message = "Update installed.")
                }
                else -> error("Unexpected call")
            }
        }, { calls.add("Cove"); release })
        updates.updateAll()
        assertEquals(listOf("gallery-dl check","gallery-dl install","yt-dlp check","streamlink check",
            "streamlink install","Cove"),calls)
        val result = updates.state.value
        assertEquals(UpdateAllState(updated = 2,current = 1,release = release),result.batch)
        assertEquals("2.0",result.engines.getValue(PythonEngine.STREAMLINK).version)
        assertTrue(result.canStart)
        // Returning to Settings must not discard per-engine results or reset installed versions.
        PythonEngine.entries.forEach { updates.manage(it,"status") }
        assertEquals(6,calls.size)
        assertEquals(result,updates.state.value)
    }

    @Test fun checkAndInstallFailuresLeavePreviousVersionsAndContinue() {
        val updates = EngineUpdates(scope, { engine,action,wanted ->
            when {
                action == "status" -> bundled
                engine == PythonEngine.GALLERY -> throw IOException("offline")
                action == "check" -> bundled.copy(available = "2.0")
                engine == PythonEngine.VIDEO -> throw IOException("bad wheel")
                else -> bundled.copy(version = wanted)
            }
        }, { throw IOException("GitHub offline") })
        PythonEngine.entries.forEach { updates.manage(it,"status") }
        updates.updateAll()
        val result = updates.state.value
        assertEquals(UpdateAllState(updated = 1,failed = 2,releaseFailed = true),result.batch)
        for (key in listOf(PythonEngine.GALLERY,PythonEngine.VIDEO)) {
            val panel = result.engines.getValue(key)
            assertTrue(panel.failed)
            assertEquals("1.0",panel.version)
            assertTrue(panel.available.isEmpty())
        }
        assertEquals("2.0",result.engines.getValue(PythonEngine.STREAMLINK).version)
        updates.manage(PythonEngine.VIDEO,"check")
        assertNull(updates.state.value.batch)
        assertEquals("2.0",updates.state.value.engines.getValue(PythonEngine.VIDEO).available)
    }

    @Test fun doubleTapsAndIndividualActionsCannotOverlapAnUpdate() {
        var calls = 0
        lateinit var updates: EngineUpdates
        updates = EngineUpdates(scope, { _,_,_ ->
            calls++
            assertFalse(updates.state.value.canStart)
            updates.updateAll()
            if (updates.state.value.batch != null) updates.manage(PythonEngine.STREAMLINK,"reset")
            bundled
        }, { release.copy(available=false) })
        updates.manage(PythonEngine.GALLERY,"check")
        assertEquals(1,calls)
        updates.updateAll()
        assertEquals(4,calls)
        assertEquals(3,updates.state.value.batch!!.current)
        assertTrue(updates.state.value.canStart)
    }
}
