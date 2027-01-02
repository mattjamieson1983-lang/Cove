package app.cove

import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import android.graphics.Bitmap
import android.graphics.Canvas
import android.content.Context
import android.os.Looper
import android.view.View
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.graphics.Paint
import android.graphics.drawable.AdaptiveIconDrawable
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private fun registerThumbnail(app: CoveApp, uri: String) {
        val png = ByteArrayOutputStream()
        checkNotNull(app.getDrawable(R.drawable.ic_cove)).toBitmap(64,64)
            .compress(Bitmap.CompressFormat.PNG, 100, png)
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri.toUri()) { png.toByteArray().inputStream() }
    }

    @Test fun recentDownloads() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val transfer = app.downloads.add("https://example.org/gallery", Options())
        val image = "content://example/gallery.png"
        registerThumbnail(app,image)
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

    @Test fun queueActions() {
        val rows = listOf(
            Transfer(1, "https://gallery.example/album", Options(), phase = Phase.RUNNING,
                count = 4, bytes = 68, total = 100),
            Transfer(2, "https://video.example/clip", Options(backend = Backend.VIDEO), phase = Phase.QUEUED),
            Transfer(3, "https://media.example/video.mp4", Options(), phase = Phase.FAILED),
            Transfer(4, "https://images.example/archive", Options(cbz = true), phase = Phase.COMPLETE, count = 1),
            Transfer(5, "https://gallery.example/collection", Options(), phase = Phase.CANCELLED)
        )
        render(392, 844, "queue", content = {
            Box(Modifier.fillMaxSize().padding(horizontal = 22.dp)) { History(rows, {}, {}, {}, {}) }
        })
    }

    @Test fun library() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val task = app.downloads.add("https://gallery.example.org/landscape",Options())
        val files = listOf(SavedFile("content://example/album", "Landscape.cbz","application/vnd.comicbook+zip"),
            SavedFile("content://example/music", "Soundscape.mka","audio/x-matroska"))
        files.forEach { registerThumbnail(app,it.uri) }
        app.downloads.saved(task.id, files, "", files.mapIndexed { index, file ->
            LibraryEntry.from(file, task).copy(size = listOf(42817351L, 8531304L)[index], health = "Verified")
        })
        render(392,844,"library", content = {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) { LibraryScreen(app, {}) {} }
        })
    }

    @Test fun dashboard() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val today = java.time.LocalDate.now()
        val rows = List(23) { n ->
            val image = n % 3 != 0
            val day = today.minusDays(listOf(0,2,1,0,3,0,5,6,5,4,3,5,3,3,1,5,3,5,2,0,0,1,3)[n].toLong())
            LibraryEntry(n.toLong(), "content://example/$n", "View $n", if (image) "image/jpeg" else "video/mp4",
                if (image) 4310000L else 18710000L, "hash$n", "https://gallery.example.org",
                day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), "{}", "{}",
                if (n < 18) "Verified" else if (n < 21) "Saved" else "Missing")
        }
        render(392,844,"dashboard", content = {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                LibraryDashboard(app, rows, {}, {}, {}, {}, {}, {})
            }
        })
    }

    @Test fun subscriptions() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        app.subscriptions.add(Watch(0,"https://example.org/galleries/parks",SourceKind.PAGE,
            Options(unmetered = true),24,true,false,true,0,false,"2 new · 1 changed · 3 saved",
            history = listOf("2 new · 1 changed","1 new")))
        render(392,844,"subscriptions", content = {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) { SubscriptionsScreen(app, "", Options()) }
        })
    }

    @Test fun backupScreen() {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        render(392,844,"backup", content = {
            Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) { Backups(app, {}) }
        })
    }

    @Test fun syncReviewScreen() {
        val local = listOf("Valley sunrise.jpg", "Birdsong.flac").mapIndexed { i, name ->
            LibraryEntry(i.toLong(),"content://sample/$i",name,"",7250000,"", "",0,"{}","{}")
        }
        val remote = listOf(SnapshotChoice(0,"Lake at dusk.mp4","","","",48320000,""))
        val plan = SyncPlan(local, emptyList(), local, mapOf("device" to remote), 37, 0)
        render(392,760,"sync-review",content = {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                PageHeader("Review changes") {}
                SyncReview(plan,false)
            }
        })
    }

    @Test fun allEngineUpdates() {
        val states = listOf(EngineState("1.32.23","1.32.23",message = "You have the latest version."),
            EngineState("2026.12.12","2026.12.12",message = "You have the latest version."),
            EngineState("8.7.0","8.7.0",message = "You have the latest version."))
        val update = UpdateScreenState(PythonEngine.entries.zip(states).toMap(), UpdateAllState(current = 3))
        render(360,820,"engine-updates",content = {
            Column(Modifier.fillMaxSize().padding(18.dp)) {
                SectionTitle("Download engines")
                Spacer(Modifier.height(12.dp))
                UpdateAllButton(update,{}) {}
                update.engines.forEach { (engine, status) ->
                    Spacer(Modifier.height(12.dp))
                    EnginePanel(engine.displayName,status) {}
                }
            }
        })
    }

    @Test fun backupStorageReview() {
        val items = listOf(
            StorageItem("cove-media-46a0584b36114ec6b8130cead4c924c5.zip",null,StorageFinding.MISSING),
            StorageItem("cove-media-a586c84000044193888d58cb9a6ec49f.zip",3_200_000,StorageFinding.EXTRA))
        val report = StorageReview(8,4,380,104,426_000_000,0,items)
        render(392,844,"backup-storage",content = {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                PageHeader("Backup storage") {}
                StorageReviewContents(report)
            }
        })
    }

    @Test fun checkHistoryScreen() {
        val sha = fingerprint("lake".byteInputStream()).first
        val observed = fingerprint("cliffs".byteInputStream()).first
        val now = java.time.Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val day = 86400000L
        val entry = LibraryEntry(1,"content://sample/1","Evening at the lake.jpg","image/jpeg",
            4736223,sha,"",now - 6*day,"{}","{}","Verified",now)
        val events = listOf(
            FileCheck("Repaired",now,now,1,null,null),
            FileCheck("Changed",now - day,now - day,1,4362240,observed),
            FileCheck("Verified",now - 6*day,now - 2*day,5,null,null))
        render(360,760,"file-history",content = {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                PageHeader("File history") {}
                CheckHistoryList(entry,events)
            }
        })
    }

    @Test fun reportComparison() = renderReportCheck(392,1f,"file-report-check")

    @Test @Config(qualifiers = "w320dp-h844dp-xxhdpi")
    fun compactReportComparison() = renderReportCheck(320,1.7f,"file-report-check-large-text")

    private fun renderReportCheck(width: Int, scale: Float, screenshot: String) {
        val names = listOf("Lake Louise.jpg","Moraine Lake.mp4","Valley of the Ten Peaks.png")
        val rows = names.mapIndexed { i, name ->
            val file = ReportItem(name,20000L,i.toString().repeat(64))
            ReportMatch(file,if (i == 1) "Banff sunrise.mp4" else name)
        }
        val report = ReportCheck(rows,4,0)
        render(width,844,screenshot, content = {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,scale)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    PageHeader("Check a file report") {}
                    PortableMatches(report) {}
                }
            }
        })
    }

    @Test fun verificationReport() = renderAudit(392,1f,"snapshot-audit")

    @Test @Config(qualifiers = "w320dp-h844dp-xxhdpi")
    fun compactVerificationReport() = renderAudit(320,1.7f,"snapshot-audit-large-text")

    private fun renderAudit(width: Int, scale: Float, screenshot: String) {
        val app = RuntimeEnvironment.getApplication() as CoveApp
        val results = listOf(AuditResult.VERIFIED,AuditResult.MISSING,AuditResult.FAILED,AuditResult.VERIFIED)
        val rows = listOf("River.jpg","Valley.mp4","Lake.png","Island.png").mapIndexed { n, name ->
            AuditFile(n,name,"cove-media-" + n.toString().repeat(32) + ".zip",1234567L,"f".repeat(64),results[n])
        }
        val report = SnapshotAudit("cove-snapshot-20261231-153028-760fa9c2.zip",0L,rows,4)
        render(width,844,screenshot, content = {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,scale)) {
                AuditContents(app,report,false,false,{},{},{})
            }
        })
    }

    @Test fun coverageScreen() = renderCoverage(392,1f,"snapshot-coverage")

    @Test @Config(qualifiers = "w320dp-h844dp-xxhdpi")
    fun compactCoverageScreen() = renderCoverage(320,1.7f,"snapshot-coverage-large-text")

    private fun renderCoverage(width: Int, scale: Float, screenshot: String) {
        val states = listOf(CoverageStatus.REPAIR,CoverageStatus.ABSENT,CoverageStatus.MATCH,CoverageStatus.MATCH)
        val rows = listOf("River.jpg","Valley.mp4","Lake.png","Island.png").mapIndexed { i, name ->
            val entry = LibraryEntry(i.toLong(),"content://example/$i",name,"image/png",1234567L,
                "hash$i","",123,"{}","{}",if (i == 0) "Missing" else "Verified")
            CoverageRow(entry,states[i])
        }
        val report = SnapshotCoverage("cove-snapshot-20261231-153028-760fa9c2.zip",rows,2)
        render(width,844,screenshot, content = {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,scale)) {
                CoverageContents(report) {}
            }
        })
    }

    @Test fun verificationHistory() {
        val checks = listOf(CheckRecord(1796041800000L,CheckKind.SNAPSHOT,CheckResult.PASSED,32,32),
            CheckRecord(1795955400000L,CheckKind.BATCH,CheckResult.PASSED,8,32),
            CheckRecord(1795869000000L,CheckKind.SNAPSHOT,CheckResult.ISSUES,30,32),
            CheckRecord(1795782600000L,CheckKind.ZIP,CheckResult.PASSED,30,30))
        render(392,844,"backup-check-history",content = { BackupHistoryContents(checks,false,{},{}) })
    }

    @Test fun snapshotSelection() {
        val choices = listOf(
            SnapshotChoice(0, "Morning at Lake Louise.jpg", "", "S. Patel", "Banff", 4281735, "a"),
            SnapshotChoice(1, "Summit trail.mp4", "", "J. Kim", "Banff", 167502102, "b"),
            SnapshotChoice(2, "Rain in the forest.flac", "", "Field recordings", "", 23614470, "c"),
            SnapshotChoice(3, "Fog over the valley.jpg", "", "S. Patel", "Jasper", 3201020, "d"),
            SnapshotChoice(4, "Glacier walk.mp4", "", "J. Kim", "Jasper", 98527011, "e")
        )
        render(392,844,"snapshot-files", content = { SnapshotContents(choices, {}) {} })
        render(392,844,"zip-browser", content = { SnapshotContents(choices, {}, fullZip = true) {} })
    }

    @Test fun phoneQualityChoices() = renderQuality(360,1.1f,2,"quality")

    @Test @Config(qualifiers = "w320dp-h820dp-xxhdpi")
    fun largeTextQualityChoices() = renderQuality(320,1.7f,4,"quality-large")

    @Test @Config(qualifiers = "w600dp-h640dp-xxhdpi")
    fun wideQualityChoices() = renderQuality(600,1f,1,"quality-wide")

    private fun renderQuality(width: Int, scale: Float, expectedRows: Int, name: String) {
        var height = 0f
        render(width,if (scale > 1.5f) 820 else 640,name,content = {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,scale)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Surface(Modifier.fillMaxSize(),color = androidx.compose.ui.graphics.Color.Black,
                        contentColor = androidx.compose.ui.graphics.Color.White) {
                        Column(Modifier.padding(22.dp)) {
                            Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height / density }) {
                                QualityChoices(false,Quality.BEST) {}
                            }
                            Spacer(Modifier.height(24.dp))
                            QualityChoices(true,Quality.HD) {}
                        }
                    }
                }
            }
        })
        val minimum = expectedRows * 48 + (expectedRows - 1) * 8
        val maxExtra = if (scale > 1.5f) 100f else 50f
        assertTrue("Unexpected quality control height $height", height in (minimum + 20f)..(minimum + maxExtra))
    }

    @Test fun videoFormats() {
        val formats = listOf(
            PreviewFormat(StreamChoice("1080", StreamKind.VIDEO, "1920×1080"), "MP4", "H.264", "", 64_000_000, true, 60),
            PreviewFormat(StreamChoice("720", StreamKind.MUXED, "1280×720"), "MP4", "H.264 / AAC", "", 39_000_000, false, 30),
            PreviewFormat(StreamChoice("480", StreamKind.MUXED, "854×480"), "WebM", "VP9 / Opus", "", 24_000_000, true, 30),
            PreviewFormat(StreamChoice("audio", StreamKind.AUDIO, "Audio · 128 kbps"), "M4A", "AAC", "en", 5_400_000, false, 0),
        )
        render(392, 844, "formats", content = { FormatChoices(formats, formats[1].choice, true) {} })
    }

    @Test fun themedLauncherIcon() {
        val app = RuntimeEnvironment.getApplication()
        val adaptive = app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        val glyph = checkNotNull(adaptive.monochrome).mutate()
        val size = 256
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(28, 70, 63) }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        glyph.setBounds(0, 0, size, size)
        glyph.setTint(android.graphics.Color.rgb(173, 240, 226))
        glyph.draw(canvas)
        writeScreenshot(bitmap, "themed-icon")
        bitmap.recycle()
    }

    private fun render(w: Int, h: Int, name: String, content: (@Composable () -> Unit)? = null,
        verify: (Bitmap) -> Unit = {}) {
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            val activity = controller.setup().get()
            if (content != null) activity.setContentView(ComposeView(activity).apply {
                setContent {
                    val theme = AppearanceSettings(Appearance.Light, false, false)
                    MaterialTheme(colorScheme = appearanceColors(theme, false)) {
                        Surface(Modifier.fillMaxSize(), color = colors.surface) {
                            Box(Modifier.fillMaxSize().padding(top = 24.dp)) { content() }
                        }
                    }
                }
            })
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
            writeScreenshot(bitmap, name)
            bitmap.recycle()
        }
    }

    private fun writeScreenshot(bitmap: Bitmap, name: String) {
        val file = File("build/screenshots/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
