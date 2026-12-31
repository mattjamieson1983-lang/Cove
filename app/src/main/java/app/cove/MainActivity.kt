package app.cove

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val light = lightColorScheme(
    primary = Color(0xFF006B61), onPrimary = Color.White,
    primaryContainer = Color(0xFFDBF3EC), onPrimaryContainer = Color(0xFF005C52),
    secondaryContainer = Color(0xFFE2F2EB), onSecondaryContainer = Color(0xFF105F55),
    background = Color(0xFFF8FAF7), surface = Color(0xFFF8FAF7),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F4F1),
    surfaceContainer = Color(0xFFEBF2EE), surfaceContainerHigh = Color(0xFFE4EEEA),
    onSurface = Color(0xFF152C2B), onSurfaceVariant = Color(0xFF536764),
    outline = Color(0xFF7B908B), outlineVariant = Color(0xFFD0DCD7)
)
private val dark = darkColorScheme(
    primary = Color(0xFF81DAC6), onPrimary = Color(0xFF003830),
    primaryContainer = Color(0xFF17443E), onPrimaryContainer = Color(0xFFADF0E2),
    secondaryContainer = Color(0xFF20453F), onSecondaryContainer = Color(0xFFB2F0E3),
    background = Color(0xFF101918), surface = Color(0xFF101918),
    surfaceContainerLowest = Color(0xFF192422), surfaceContainerLow = Color(0xFF1B2927),
    surfaceContainer = Color(0xFF22312F), surfaceContainerHigh = Color(0xFF283C39),
    onSurface = Color(0xFFECF5F1), onSurfaceVariant = Color(0xFFB0C7C0),
    outline = Color(0xFF91A6A1), outlineVariant = Color(0xFF39514E)
)
val colors: ColorScheme @Composable get() = MaterialTheme.colorScheme
val softCorners = RoundedCornerShape(18.dp)
const val SITES = "https://gdl-org.github.io/docs/supportedsites.html"

class MainActivity : ComponentActivity() {
    private val incoming = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) readShare(intent)
        enableEdgeToEdge()
        setContent {
            val share by incoming.collectAsStateWithLifecycle()
            Cove(application as CoveApp, share, { incoming.value = null }) { isDark ->
                val style = if (isDark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readShare(intent)
    }

    private fun readShare(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND) {
            incoming.value = extractLink(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
                ?: ""
        }
    }
}

fun Context.message(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

fun Context.view(uri: String, type: String? = null) {
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            if (type == null) data = Uri.parse(uri)
            else {
                setDataAndType(Uri.parse(uri), type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        startActivity(intent)
    } catch (e: Exception) {
        message("Couldn’t open this item. Check that it exists and a viewer is installed.")
    }
}

enum class Appearance { System, Light, Dark }
data class AppearanceSettings(
    val mode: Appearance,
    val wallpaperColors: Boolean,
    val oledBlack: Boolean
)

@Composable
internal fun appearanceColors(settings: AppearanceSettings, isDark: Boolean): ColorScheme {
    val context = LocalContext.current
    val scheme = if (settings.wallpaperColors && Build.VERSION.SDK_INT >= 31) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (isDark) dark else light
    }
    if (!isDark || !settings.oledBlack) return scheme
    return scheme.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF101010),
        surfaceContainer = Color(0xFF171717),
        surfaceContainerHigh = Color(0xFF202020),
        surfaceContainerHighest = Color(0xFF2B2B2B)
    )
}

private enum class Page { HOME, HISTORY, LIBRARY, SUBSCRIPTIONS, SETTINGS, SAVED, BACKUPS }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Cove(app: CoveApp, shared: String?, consume: () -> Unit, setBars: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { app.getSharedPreferences("options", Context.MODE_PRIVATE) }
    var theme by remember {
        mutableStateOf(AppearanceSettings(
            Appearance.valueOf(prefs.getString("theme", "System")!!),
            prefs.getBoolean("wallpaperColors", false),
            prefs.getBoolean("oledBlack", false)
        ))
    }
    val isDark = theme.mode == Appearance.Dark || theme.mode == Appearance.System && isSystemInDarkTheme()
    LaunchedEffect(isDark) { setBars(isDark) }
    var options by remember {
        val previous = Options(Media.valueOf(prefs.getString("media", "ALL")!!),
            prefs.getInt("limit", 0), prefs.getBoolean("bySite", true),
            Backend.valueOf(prefs.getString("backend", "AUTO")!!))
        mutableStateOf(prefs.getString("defaults", null)?.let(Options::read) ?: previous)
    }
    val rows by app.downloads.items.collectAsStateWithLifecycle()
    val bookmarks by app.downloads.bookmarks.collectAsStateWithLifecycle()
    val providerEndpoint by app.engine.cyberdropEndpoint.collectAsStateWithLifecycle(app.engine.cyberdropCredentials().endpoint)
    val cyberdropConfigured = providerEndpoint.isNotEmpty()
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var backupIds by rememberSaveable { mutableStateOf(longArrayOf()) }
    var link by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf("") }
    var showOptions by rememberSaveable { mutableStateOf(false) }
    var showBatch by rememberSaveable { mutableStateOf(false) }
    var showLibrary by rememberSaveable { mutableStateOf(false) }
    var previewUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var previewFromLibrary by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable { mutableStateOf<Long?>(null) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val enqueue = { urls: List<String>, settings: Options ->
        DownloadService.enqueue(context, urls, settings)
        if (!settings.unmetered && Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked", false) &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("asked", true).apply()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    fun forLink(url: String) = app.subscriptions.optionsFor(url) ?: options
    val startDownload = start@{ url: String ->
        val options = forLink(url)
        focus.clearFocus()
        if (options.backend == Backend.CYBERDROP && !cyberdropConfigured) {
            error = CYBERDROP_SETUP
            return@start
        }
        enqueue(listOf(url), options)
        link = ""
        error = ""
    }
    val currentUrl = {
        val text = link.trim()
        extractLink(text)?.takeIf { !text.any(Char::isWhitespace) }.also {
            if (it == null) error = "Enter one HTTP or HTTPS link."
        }
    }
    val clipboardLink = {
        val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
        extractLink(clip?.getItemAt(0)?.text?.toString().orEmpty())
    }
    val clearHistory = { cancelledOnly: Boolean ->
        scope.launch {
            try {
                withContext(Dispatchers.IO) { app.downloads.clearFinished(cancelledOnly) }
            } catch (_: android.database.sqlite.SQLiteException) {
                context.message("Couldn’t clear download history. Try again.")
            }
        }
        Unit
    }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            when (key) {
                "defaults" -> options = Options.read(source.getString(key, "{}")!!)
                "theme", "wallpaperColors", "oledBlack" -> theme = AppearanceSettings(
                    Appearance.valueOf(source.getString("theme", "System")!!),
                    source.getBoolean("wallpaperColors", false), source.getBoolean("oledBlack", false))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LaunchedEffect(shared) {
        if (shared != null) {
            page = Page.HOME
            selection = null
            showOptions = false
            showBatch = false
            showLibrary = false
            previewUrl = null
            previewFromLibrary = false
            link = shared
            error = if (shared.isEmpty()) "No gallery link in the shared text." else ""
            consume()
        }
    }
    BackHandler(page != Page.HOME && !showOptions && !showBatch && !showLibrary && previewUrl == null && selection == null) {
        page = if (page == Page.BACKUPS) Page.LIBRARY else Page.HOME
    }
    MaterialTheme(colorScheme = appearanceColors(theme, isDark)) {
        Surface(Modifier.fillMaxSize(), color = colors.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.widthIn(max = 700.dp).weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
                    when (page) {
                        Page.HOME -> Home(link, error, forLink(link), rows,
                            edit = { link = it; error = "" },
                            paste = {
                                val pasted = clipboardLink()
                                if (pasted == null) error = "No gallery link on the clipboard."
                                else { link = pasted; error = "" }
                            }, downloadClipboard = {
                                val pasted = clipboardLink()
                                if (pasted == null) error = "No gallery link on the clipboard."
                                else startDownload(pasted)
                            },
                            configure = { focus.clearFocus(); showOptions = true },
                            preview = { currentUrl()?.let { focus.clearFocus(); previewFromLibrary = false; previewUrl = it } },
                            batch = { focus.clearFocus(); showBatch = true },
                            browseLibrary = if (cyberdropConfigured) ({ focus.clearFocus(); showLibrary = true }) else null,
                            saved = { focus.clearFocus(); page = Page.SAVED },
                            settings = { page = Page.SETTINGS },
                            history = { page = Page.HISTORY },
                            select = { selection = it },
                            clearRecent = { clearHistory(false) },
                            download = { currentUrl()?.let(startDownload) })
                        Page.HISTORY -> History(rows, { page = Page.HOME }, { selection = it },
                            retryFailed = { DownloadService.retry(context) }, clearCancelled = { clearHistory(true) })
                        Page.LIBRARY -> LibraryScreen(app, { page = Page.HOME }, link) {
                            backupIds = it.toLongArray()
                            page = Page.BACKUPS
                        }
                        Page.SUBSCRIPTIONS -> SubscriptionsScreen(app, link, forLink(link))
                        Page.BACKUPS -> Backups(app, { page = Page.LIBRARY }, backupIds.toSet())
                        Page.SETTINGS -> Settings(app.engine, options, theme, {
                            theme = it
                            prefs.edit().putString("theme", it.mode.name)
                                .putBoolean("wallpaperColors", it.wallpaperColors)
                                .putBoolean("oledBlack", it.oledBlack).apply()
                        }, { showOptions = true }, { page = Page.HOME }, backup = {
                            backupIds = longArrayOf()
                            page = Page.BACKUPS
                        })
                        Page.SAVED -> SavedScreen(bookmarks, { page = Page.HOME }, {
                            enqueue(listOf(it.url), it.options)
                            page = Page.HISTORY
                        }, { app.downloads.removeBookmark(it.id) })
                    }
                }
                if (page != Page.BACKUPS && WindowInsets.ime.getBottom(LocalDensity.current) == 0) {
                    NavigationBar(containerColor = if (theme.oledBlack && isDark) colors.surface else colors.surfaceContainer,
                        windowInsets = WindowInsets(0,0,0,0)) {
                        val narrow = LocalConfiguration.current.screenWidthDp < 380
                        val tabs = listOf(
                            Triple(Page.HOME, "Home", Icons.Outlined.Home),
                            Triple(Page.HISTORY, "Downloads", Icons.Outlined.Download),
                            Triple(Page.LIBRARY, "Library", Icons.Outlined.Collections),
                            Triple(Page.SUBSCRIPTIONS, "Subscriptions", Icons.Outlined.Subscriptions),
                            Triple(Page.SETTINGS, "Settings", Icons.Outlined.Settings)
                        )
                        tabs.forEach { (target, label, icon) ->
                            val current = target == page || (page == Page.SAVED && target == Page.HOME)
                            NavigationBarItem(current, { focus.clearFocus(); page = target },
                                icon = { Icon(icon, label) }, alwaysShowLabel = !narrow,
                                label = { Text(when(target) {
                                    Page.SUBSCRIPTIONS -> "Sources"
                                    Page.HISTORY -> "Queue"
                                    else -> label
                                }, fontSize = 11.sp, maxLines = 1) })
                        }
                    }
                }
            }
        }
        if (showOptions) OptionsSheet(if (page == Page.HOME) forLink(link) else options, { showOptions = false }, aria2Available = app.engine.hasAria2,
            cyberdropConfigured = cyberdropConfigured, siteUrl = if (page == Page.HOME) extractLink(link) else null) {
            if (page == Page.HOME && app.subscriptions.optionsFor(link) != null) {
                showOptions = false
                return@OptionsSheet
            }
            options = it
            prefs.edit().putString("defaults", it.json().toString()).apply()
            showOptions = false
        }
        if (showBatch) BatchSheet(options, { showBatch = false }, app.engine.hasAria2, cyberdropConfigured) { urls, settings ->
            enqueue(urls, settings)
            showBatch = false
            page = Page.HISTORY
        }
        if (showLibrary) CyberdropLibrarySheet(app.engine, { showLibrary = false }) {
            showLibrary = false
            previewFromLibrary = true
            previewUrl = it.url
        }
        previewUrl?.let { url ->
            val previewOptions = if (previewFromLibrary && options.backend != Backend.CYBERDROP) {
                options.copy(media = Media.ALL, backend = Backend.CYBERDROP, quality = Quality.BEST, subtitles = "",
                    stream = null, selected = emptySet(), cbz = false, aria2 = false, recording = false, recordSeconds = 0)
            } else if (previewFromLibrary) options else forLink(url)
            PreviewSheet(url, previewOptions, app.engine, { previewUrl = null }, download = {
                enqueue(listOf(url), it)
                link = ""
                previewUrl = null
            }, save = { title, settings ->
                app.downloads.bookmark(url, title, settings)
                link = ""
                previewUrl = null
                page = Page.SAVED
            })
        }
        rows.firstOrNull { it.id == selection }?.let { item ->
            Details(item, app.downloads, { selection = null }) {
                if (item.phase == Phase.COMPLETE) enqueue(listOf(item.url), item.options.copy(skipExisting = false, scheduled = 0))
                else DownloadService.retry(context, setOf(item.id))
                selection = null
            }
        }
    }
}

@Composable
private fun Home(
    link: String, error: String, options: Options, rows: List<Transfer>,
    edit: (String) -> Unit, paste: () -> Unit, downloadClipboard: () -> Unit, configure: () -> Unit,
    preview: () -> Unit, batch: () -> Unit, saved: () -> Unit, browseLibrary: (() -> Unit)?,
    settings: () -> Unit, history: () -> Unit, select: (Long) -> Unit,
    clearRecent: () -> Unit, download: () -> Unit
) {
    val context = LocalContext.current
    var showClearHistory by rememberSaveable { mutableStateOf(false) }
    val hasFinished = rows.any { !it.phase.active }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
        item {
            Row(Modifier.fillMaxWidth().height(80.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_cove), null, Modifier.size(38.dp))
                Spacer(Modifier.width(10.dp))
                Text("Cove", fontSize = 29.sp, letterSpacing = (-1).sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                IconButton(settings, colors = IconButtonDefaults.iconButtonColors(containerColor = colors.surfaceContainer)) {
                    Icon(Icons.Outlined.Settings, "Settings")
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Media link", Modifier.weight(1f))
                TextButton({ context.view(SITES) }, contentPadding = PaddingValues(4.dp)) {
                    Text("Supported sites", fontSize = 13.sp)
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Rounded.NorthEast, null, Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(link, { edit(it.take(8192)) },
                Modifier.fillMaxWidth().heightIn(min = 62.dp),
                placeholder = { Text("Enter a URL", color = colors.onSurfaceVariant) },
                singleLine = true, isError = error.isNotEmpty(), shape = softCorners,
                textStyle = TextStyle(fontSize = 16.sp, color = colors.onSurface),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { download() }),
                leadingIcon = { Icon(Icons.Rounded.Link, null, tint = colors.onSurfaceVariant) },
                trailingIcon = {
                    if (link.isEmpty()) {
                        FilledTonalButton(paste, Modifier.padding(end = 10.dp), contentPadding = PaddingValues(horizontal = 14.dp)) {
                            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Paste", fontWeight = FontWeight.SemiBold)
                        }
                    } else IconButton({ edit("") }) { Icon(Icons.Rounded.Close, "Clear link") }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedBorderColor = colors.outlineVariant,
                    focusedContainerColor = colors.surfaceContainerLowest,
                    unfocusedContainerColor = colors.surfaceContainerLowest
                ))
            if (error.isNotEmpty()) Text(error, Modifier.padding(top = 6.dp), color = colors.error, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            OptionRow(Icons.Rounded.Tune, "Download options", options.summary, configure)
            Spacer(Modifier.height(14.dp))
            val action = when {
                options.isRecording -> "Record stream"
                options.backend == Backend.CYBERDROP -> "Import collection"
                else -> "Download"
            }
            ActionButton(action, if (options.isRecording) Icons.Rounded.FiberManualRecord else Icons.Rounded.FileDownload, download)
            if (link.isEmpty()) {
                TextButton(downloadClipboard, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Icon(Icons.Rounded.Bolt, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download clipboard link")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (link.isNotEmpty()) TextButton(preview) { Text("Preview") }
                TextButton(batch) { Text("Batch links") }
                TextButton(saved) { Text("Saved for later") }
            }
            if (browseLibrary != null) TextButton(browseLibrary, Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(19.dp))
                Spacer(Modifier.width(6.dp))
                Text("Browse Cyberdrop-DL library")
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Recent downloads", Modifier.weight(1f))
                TextButton(history, contentPadding = PaddingValues(4.dp)) {
                    Text("View all")
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(17.dp))
                }
            }
            if (hasFinished) {
                TextButton({ showClearHistory = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                    Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Clear recent downloads")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (rows.isEmpty()) EmptyHistory()
        }
        val recent = rows.sortedWith(urgentFirst).take(3)
        items(recent.size, key = { recent[it].id }) { index ->
            TransferRow(recent[index]) { select(recent[index].id) }
        }
    }
    if (showClearHistory && hasFinished) {
        AlertDialog(
            onDismissRequest = { showClearHistory = false },
            title = { Text("Clear download history?") },
            text = { Text("Remove finished entries and their partial downloads. Saved media stays in its folders.") },
            dismissButton = { TextButton({ showClearHistory = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton({
                    showClearHistory = false
                    clearRecent()
                }, colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                    Text("Clear history")
                }
            }
        )
    }
}

@Composable
fun SectionTitle(label: String, modifier: Modifier = Modifier) {
    Text(label, modifier, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.SemiBold)
}

@Composable
fun ActionButton(label: String, icon: ImageVector, click: () -> Unit, enabled: Boolean = true) {
    Button(click, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = softCorners, enabled = enabled) {
        Icon(icon, null, Modifier.size(23.dp))
        Spacer(Modifier.width(9.dp))
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun OptionRow(icon: ImageVector, title: String, subtitle: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(softCorners).clickable(onClick = click)
        .padding(horizontal = 5.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(43.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = colors.onPrimaryContainer)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 16.sp)
            Text(subtitle, fontSize = 14.sp, color = colors.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable
fun PageHeader(title: String, back: () -> Unit) {
    Row(Modifier.height(76.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, Modifier.padding(start = 6.dp), fontSize = 25.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = (-.6).sp)
    }
}
