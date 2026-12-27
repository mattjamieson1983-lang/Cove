package app.cove

import android.graphics.Bitmap
import android.graphics.Canvas
import android.content.Context
import android.os.Looper
import android.view.View
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w392dp-h844dp-xxhdpi")
class LayoutTest {
    @Test fun home() = render(392, 844, "home")

    @Test fun recentDownloads() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val transfer = app.downloads.add("https://example.org/gallery", Options())
        val image = "android.resource://" + app.packageName + "/" + R.drawable.ic_cove
        app.downloads.saved(transfer.id, SavedFile(image, "gallery.png", "image/png"))
        app.downloads.transition(transfer.id, Phase.COMPLETE)
        render(392, 844, "recent-downloads")
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xxhdpi")
    fun compact() = render(320, 640, "compact")

    @Test fun darkWallpaperThemeKeepsBlackBackground() {
        RuntimeEnvironment.getApplication().getSharedPreferences("options", Context.MODE_PRIVATE)
            .edit().putString("theme", "Dark").putBoolean("wallpaperColors", true)
            .putBoolean("oledBlack", true).commit()
        render(392, 844, "oled") { bitmap ->
            assertEquals(android.graphics.Color.BLACK, bitmap.getPixel(10, bitmap.height / 2))
        }
    }

    private fun render(w: Int, h: Int, name: String, verify: (Bitmap) -> Unit = {}) {
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            val activity = controller.setup().get()
            val root = activity.window.decorView
            val density = activity.resources.displayMetrics.density
            val width = (w * density).toInt()
            val height = (h * density).toInt()
            repeat(3) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
            }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            verify(bitmap)
            val file = File("build/screenshots/$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            (activity.application as CoveApp).downloads.close()
        }
    }
}
