package app.cove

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
        val b = store.add("https://example.com/", Options())
        store.transition(a.id, Phase.RUNNING)
        store.progress(a.id, 25, 100)
        assertEquals(0.25f, store.find(a.id)?.fraction)
        store.saved(a.id, SavedFile("content://a", "a.png", "image/png"))
        store.transition(a.id, Phase.COMPLETE)
        store.close()
        val restored = Downloads(app)
        assertEquals(Phase.FAILED, restored.find(b.id)?.phase)
        assertEquals(1, restored.find(a.id)?.count)
        assertEquals(a.options, restored.find(a.id)?.options)
        assertEquals("Download/Cove/example.org/", a.directory)
        restored.forget(a.id)
        assertTrue(restored.files(a.id).isEmpty())
        assertNull(restored.find(a.id))
        restored.close()
    }

    @Test fun cancellation() {
        val store = Downloads(RuntimeEnvironment.getApplication())
        val task = store.add("https://example.com", Options())
        store.cancel(task.id)
        store.transition(task.id, Phase.RUNNING)
        assertEquals(Phase.CANCELLED, store.find(task.id)?.phase)
        store.close()
    }
}
