/* Modified for AEmulator Sunset through 2026-10-02: catalog, experimental
 * unlock, active-guest Open and temporary long-press LPM boot.
 * Modified for AEmulator Plus, 2026-11-01: press-and-hold reordering and folders in the library.
 * Redesigned for OneAEmu, 2026-12-22: unified One UI 8.5 / 9 adaptive home screen (SESL). GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.aemu.AppPrefs
import app.aemu.BuildConfig
import app.aemu.R
import app.aemu.core.Engine
import app.aemu.core.GuestImage
import app.aemu.core.ImportWarnings
import app.aemu.core.userMessageOrNull
import app.aemu.importer.PartitionChooser
import app.aemu.importer.PartitionPrompt
import app.aemu.ui.sesl.AlertDialog
import app.aemu.ui.sesl.Checkbox
import app.aemu.ui.sesl.OutlinedTextField
import app.aemu.ui.sesl.RadioButton
import app.aemu.update.AppUpdateManager
import app.aemu.update.ReleaseInfo
import app.aemu.update.UpdateState
import dev.oneuiproject.oneui.layout.ToolbarLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val ACTION_BOOT = "app.aemu.BOOT"

/** Intent extras: path of a file to import right away (the catalog download), and whether to delete it afterwards. */
const val EXTRA_IMPORT = "import"
const val EXTRA_IMPORT_DELETE = "import_delete"

class MainActivity : AppCompatActivity() {
    private val shell = LibraryShell()
    private val model: LibraryModel by viewModels()
    private lateinit var toolbar: ToolbarLayout

    /** Language this activity was created with: a change means its string resources are stale and need context recreation. */
    private var style = ""
    private fun styleOf(c: Context) = AppPrefs.language(c) + "/" + AppPrefs.theme(c)

    override fun attachBaseContext(base: Context) {
        style = styleOf(base)
        super.attachBaseContext(AppPrefs.wrap(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        askPermissions()
        handleView(intent)
        setContentView(R.layout.activity_library)
        toolbar = findViewById(R.id.toolbar_layout)
        toolbar.applyAdaptiveExpansion(this)
        // Back exits search first, or moves the task to the background while any VM is running
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (shell.searching) {
                    toolbar.endSearchMode()
                    return
                }
                if (app.aemu.core.TabRegistry.live(applicationContext).isNotEmpty()) moveTaskToBack(true)
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        findViewById<ComposeView>(R.id.library_content).setContent {
            CompositionLocalProvider(LocalSeslHost provides true, LocalOneUiLook provides true) {
                AemuTheme { HomeWithTabs(model, shell) }
            }
        }
        lifecycleScope.launch {
            snapshotFlow { shell.subtitle }.collect { sub ->
                toolbar.setSubtitle(sub.ifEmpty { null })
            }
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_library, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean = when (item.itemId) {
        R.id.menu_search -> {
            toolbar.startSearchMode(object : ToolbarLayout.SearchModeListener {
                override fun onQueryTextSubmit(query: String?): Boolean = true
                override fun onQueryTextChange(newText: String?): Boolean {
                    shell.query = newText.orEmpty()
                    return true
                }
                override fun onSearchModeToggle(searchView: SearchView, isActive: Boolean) {
                    searchView.queryHint = getString(R.string.home_search_hint)
                    shell.searching = isActive
                    if (!isActive) shell.query = ""
                }
            })
            true
        }
        R.id.menu_add -> {
            val acts = shell.addActions
            if (acts.isNotEmpty()) {
                val anchor = findViewById<android.view.View>(R.id.menu_add) ?: findViewById(R.id.library_content)
                PopupMenu(this, anchor).apply {
                    acts.forEachIndexed { i, (label, _) -> menu.add(0, i, i, label) }
                    setOnMenuItemClickListener { acts[it.itemId].second(); true }
                }.show()
            }
            true
        }
        R.id.menu_catalog -> { startActivity(Intent(this, RomCatalogActivity::class.java)); true }
        R.id.menu_help -> { shell.help = true; true }
        R.id.menu_settings -> { startActivity(Intent(this, AppSettingsActivity::class.java)); true }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleView(intent)
        if (styleOf(applicationContext) != style) recreate()
    }

    override fun onResume() {
        super.onResume()
        if (styleOf(applicationContext) != style) { recreate(); return }
        VmSettingsActivity.Pending.take()?.let { (img, s, name) -> model.updateSettings(img, s, name) }
        model.refresh()
    }

    private fun handleView(i: Intent?) {
        if (i?.action == Intent.ACTION_VIEW) {
            val u = i.data
            if (u != null) {
                model.import(u)
            } else {
                val p = i.getStringExtra("path") ?: i.getStringExtra("file")
                if (p != null) model.import(android.net.Uri.fromFile(java.io.File(p)))
            }
        }
        val importPath = i?.getStringExtra(EXTRA_IMPORT)
        if (importPath != null) {
            val delete = i.getBooleanExtra(EXTRA_IMPORT_DELETE, false)
            // consumed: a recreated activity (rotation, language change) must not start the same import again
            i.removeExtra(EXTRA_IMPORT)
            i.removeExtra(EXTRA_IMPORT_DELETE)
            model.import(android.net.Uri.fromFile(java.io.File(importPath)), delete)
        }
        // shortcuts and automation: am start -a app.aemu.BOOT --es id <image>
        if (i?.action == ACTION_BOOT) i.getStringExtra("id")?.let { VmActivity.start(this, it, i.getBooleanExtra("recovery", false)) }
    }

    private fun askPermissions() {
        val want = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT <= 32) want += Manifest.permission.WRITE_EXTERNAL_STORAGE
        val need = want.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }
}

/**
 * State bridged between the SESL [ToolbarLayout] (View world) and the Compose home library.
 */
class LibraryShell {
    val helpState = mutableStateOf(false)
    var help by helpState
    val searchingState = mutableStateOf(false)
    var searching by searchingState
    val queryState = mutableStateOf("")
    var query by queryState
    var subtitle by mutableStateOf("")
    /** What the app bar's "+" offers (label, action). */
    var addActions: List<Pair<String, () -> Unit>> = emptyList()
}

/** The library with the tab bar above it (the bar is only there while a machine is open). */
@Composable
private fun HomeWithTabs(model: LibraryModel, shell: LibraryShell) {
    val tabs by rememberVmTabs()
    val interop = rememberNestedScrollInteropConnection()
    Column(Modifier.fillMaxSize().nestedScroll(interop)) {
        if (tabs.isNotEmpty()) VmTabStrip(tabs = tabs, current = null, topInset = false)
        Box(Modifier.weight(1f).fillMaxWidth()) { Library(model, shell) }
    }
}

@Composable
fun Library(model: LibraryModel, shell: LibraryShell) {
    val images by model.images.collectAsState()
    val imp by model.import.collectAsState()
    val romNote by model.romNote.collectAsState()
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var activeVmIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                activeVmIds = withContext(Dispatchers.IO) { app.aemu.core.VmSlots.snapshot(ctx).ids }
                delay(1000)
            }
        }
    }

    val pick = rememberFilePicker(multiple = true) { uris -> if (uris.isNotEmpty()) model.import(uris) }
    var settingsFor by remember { mutableStateOf<GuestImage?>(null) }
    var deleteFor by remember { mutableStateOf<GuestImage?>(null) }
    var resetFor by remember { mutableStateOf<GuestImage?>(null) }
    var renameFor by remember { mutableStateOf<GuestImage?>(null) }
    var help by shell.helpState
    var library by remember { mutableStateOf(false) }
    var containerFrom by remember { mutableStateOf<GuestImage?>(null) }
    var filter by remember { mutableStateOf(HomeFilter.ALL) }

    val hasActive = activeVmIds.isNotEmpty()
    val has64 = remember(images) { images.any { it.effective().engine == Engine.N64 } }
    val has32 = remember(images) { images.any { it.effective().engine != Engine.N64 } }
    LaunchedEffect(hasActive, has64, has32) {
        if (filter == HomeFilter.ACTIVE && !hasActive) filter = HomeFilter.ALL
        if ((filter == HomeFilter.BIT64 || filter == HomeFilter.BIT32) && !(has64 && has32)) filter = HomeFilter.ALL
    }

    val subtitleText = when {
        images.isEmpty() -> ""
        activeVmIds.isNotEmpty() -> ctx.resources.getQuantityString(R.plurals.home_subtitle_active, activeVmIds.size, activeVmIds.size, images.size)
        else -> ctx.resources.getQuantityString(R.plurals.home_subtitle_total, images.size, images.size)
    }

    val arranger = remember { LibraryArranger(ctx) }
    arranger.images = images
    arranger.systemsFirst = false
    val drag = remember { LibraryDragState() }
    val dragKey = drag.key
    val rows = arranger.rows(collapse = if (dragKey != null && arranger.layout().isFolder(dragKey)) dragKey else null)
    val haptic = LocalHapticFeedback.current
    var moveFor by remember { mutableStateOf<GuestImage?>(null) }
    var newFolderOpen by remember { mutableStateOf(false) }
    var newFolderRom by remember { mutableStateOf<String?>(null) }
    var renameFolderId by remember { mutableStateOf<String?>(null) }
    fun openNewFolder(rom: String? = null) { newFolderRom = rom; newFolderOpen = true }
    fun toggleFolder(id: String) {
        val l = arranger.layout()
        val f = l.folders[id] ?: return
        arranger.update(l.setOpen(id, !f.open)); arranger.commit()
    }
    fun deleteFolder(id: String) { arranger.update(arranger.layout().deleteFolder(id)); arranger.commit() }

    val scope = rememberCoroutineScope()
    var updateState by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        if (AppPrefs.autoCheckUpdates(ctx)) {
            val now = System.currentTimeMillis()
            if (now - AppPrefs.lastUpdateCheck(ctx) > 3600_000L) {
                AppPrefs.setLastUpdateCheck(ctx, now)
                val res = AppUpdateManager.checkLatestRelease()
                res.getOrNull()?.let { rel ->
                    if (AppUpdateManager.isNewerVersion(rel.versionName, BuildConfig.VERSION_NAME)) {
                        updateState = UpdateState.Available(rel)
                    }
                }
            }
        }
    }

    fun startDownload(rel: ReleaseInfo) {
        updateState = UpdateState.Downloading(rel, 0f, 0L, rel.sizeBytes)
        downloadJob = scope.launch {
            try {
                val file = AppUpdateManager.downloadApk(ctx, rel) { progress, downloaded, total ->
                    updateState = UpdateState.Downloading(rel, progress, downloaded, total)
                }
                updateState = UpdateState.ReadyToInstall(rel, file)
                AppUpdateManager.installApk(ctx, file)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    updateState = UpdateState.Error(e.userMessageOrNull(ctx) ?: ctx.getString(R.string.update_download_failed_generic))
                }
            }
        }
    }

    val addActions = listOf(
        stringResource(R.string.add_import) to { pick.launch(arrayOf("*/*")) },
        stringResource(R.string.lib_title) to { library = true },
        stringResource(R.string.folder_new) to { openNewFolder() },
    )
    SideEffect {
        shell.addActions = addActions
        shell.subtitle = subtitleText
    }

    val query = shell.query.trim()
    val filteredActive = query.isNotEmpty() || filter != HomeFilter.ALL
    val filteredImages = remember(images, activeVmIds, filter, query) {
        if (!filteredActive) emptyList()
        else images.filter { img ->
            val matchFilter = when (filter) {
                HomeFilter.ALL -> true
                HomeFilter.ACTIVE -> img.id in activeVmIds
                HomeFilter.BIT64 -> img.effective().engine == Engine.N64
                HomeFilter.BIT32 -> img.effective().engine != Engine.N64
            }
            if (!matchFilter) return@filter false
            if (query.isEmpty()) return@filter true
            val q = query.lowercase()
            img.name.lowercase().contains(q) ||
                img.skin.lowercase().contains(q) ||
                img.brand.lowercase().contains(q) ||
                img.release.lowercase().contains(q) ||
                "api ${img.api}".contains(q)
        }
    }

    val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    val gridState = rememberLazyGridState()
    val keepForCard = with(LocalDensity.current) { 56.dp.toPx() }
    val controller = remember(gridState, arranger, drag, keepForCard) {
        LibraryDragController(drag, gridState.dragHost(), arranger, keepForCard)
    }
    LibraryDragAutoScroll(controller)

    BoxWithConstraints(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val columns = when {
            maxWidth >= 960.dp -> 3
            maxWidth >= 600.dp -> 2
            else -> 1
        }
        val wide = columns >= 2
        val extraWide = columns >= 3
        val hPad = when {
            extraWide -> 28.dp
            wide -> 22.dp
            else -> 16.dp
        }
        val gap = when {
            extraWide -> 16.dp
            wide -> 14.dp
            else -> 12.dp
        }

        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columns),
            modifier = Modifier
                .widthIn(max = 1240.dp)
                .fillMaxSize()
                .then(
                    if (!filteredActive) Modifier.libraryDragGesture(controller) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    } else Modifier
                ),
            contentPadding = PaddingValues(start = hPad, end = hPad, top = 8.dp, bottom = 72.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            item(span = full) { StorageAccessCard() }
            item(span = full) {
                if (!imp.active) FirmwareFolderCard(onImport = { f -> model.import(android.net.Uri.fromFile(f)) })
            }
            item(span = full) {
                AnimatedVisibility(imp.active || imp.error != null || imp.done != null) {
                    ImportCard(imp, onCancel = model::cancelImport, onDismiss = model::dismissImport)
                }
            }
            if (images.isNotEmpty()) {
                item(span = full) {
                    OneUiFilterBar(
                        selected = filter,
                        hasActive = hasActive,
                        has64 = has64,
                        has32 = has32,
                        onSelect = { filter = it },
                    )
                }
            }
            if (images.isEmpty() && !imp.active) {
                item(span = full) {
                    OneUiEmptyState(
                        onImport = { pick.launch(arrayOf("*/*")) },
                        onCatalog = { ctx.startActivity(Intent(ctx, RomCatalogActivity::class.java)) },
                        onHelp = { help = true },
                    )
                }
            } else if (filteredActive) {
                if (filteredImages.isEmpty()) {
                    item(span = full) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                stringResource(R.string.home_no_matches),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    items(filteredImages.size, key = { filteredImages[it].id }) { i ->
                        val img = filteredImages[i]
                        OneUiVmCard(
                            img = img,
                            baseName = images.firstOrNull { it.id == img.baseId }?.name,
                            wide = wide,
                            inFolder = false,
                            modifier = Modifier.animateItem(),
                            active = img.id in activeVmIds,
                            onStart = { VmActivity.start(ctx, img.id) },
                            onLowPowerStart = { VmActivity.start(ctx, img.id, lowPower = true) },
                            onSettings = { settingsFor = img },
                            onRename = { renameFor = img },
                            onNewMachine = { containerFrom = img },
                            onReset = { resetFor = img },
                            onDelete = { deleteFor = img },
                            onMoveToFolder = { moveFor = img },
                        )
                    }
                }
            } else {
                items(
                    rows.size,
                    key = { rows[it].key },
                    span = { i -> if (rows[i] is FolderRow) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                ) { i ->
                    when (val row = rows[i]) {
                        is FolderRow -> FolderHeader(
                            row.folder,
                            hovered = drag.hoverFolder == row.id,
                            modifier = (if (drag.key == row.id) Modifier else Modifier.animateItem())
                                .libraryDragVisual(controller, row.id, lockX = columns == 1),
                            onToggle = { toggleFolder(row.id) },
                            onRename = { renameFolderId = row.id },
                            onDelete = { deleteFolder(row.id) },
                        )
                        is RomRow -> {
                            val img = row.img
                            OneUiVmCard(
                                img = img,
                                baseName = images.firstOrNull { it.id == img.baseId }?.name,
                                wide = wide,
                                inFolder = row.folderId != null,
                                modifier = (if (drag.key == img.id) Modifier else Modifier.animateItem())
                                    .libraryDragVisual(controller, img.id, lockX = columns == 1)
                                    .then(if (columns == 1 && row.folderId != null) Modifier.padding(start = 16.dp) else Modifier),
                                active = img.id in activeVmIds,
                                onStart = { VmActivity.start(ctx, img.id) },
                                onLowPowerStart = { VmActivity.start(ctx, img.id, lowPower = true) },
                                onSettings = { settingsFor = img },
                                onRename = { renameFor = img },
                                onNewMachine = { containerFrom = img },
                                onReset = { resetFor = img },
                                onDelete = { deleteFor = img },
                                onMoveToFolder = { moveFor = img },
                            )
                        }
                    }
                }
            }
        }
    }

    settingsFor?.let { img ->
        LaunchedEffect(img) { VmSettingsActivity.start(ctx, img); settingsFor = null }
    }
    imp.choice?.let { c ->
        PartitionChoiceDialog(c, onPick = model::answerChoice, onCancel = { model.answerChoice(PartitionChooser.CANCEL) })
    }
    imp.dualSimAsk?.let { img ->
        val sim1 = img.settings.sim.operator.ifBlank { "SIM 1" }
        val sim2 = img.settings.sim2.operator.ifBlank { "SIM 2" }
        SeslDialog(
            title = stringResource(R.string.ac_dual_title),
            message = stringResource(R.string.ac_dual_text, img.name, sim1, sim2),
            positive = stringResource(R.string.ac_dual_two),
            negative = stringResource(R.string.ac_dual_one),
            cancelable = false,
            onPositive = { model.answerDualSim(true) },
            onNegative = { model.answerDualSim(false) },
            onDismiss = { model.answerDualSim(true) },
        )
    }
    resetFor?.let { img ->
        SeslDialog(
            title = stringResource(R.string.reset_title, img.name),
            message = stringResource(R.string.reset_text),
            positive = stringResource(R.string.reset_data),
            negative = stringResource(R.string.cancel),
            destructive = true,
            onPositive = {
                resetFor = null
                if (model.vmRunning(img)) android.widget.Toast.makeText(ctx, R.string.reset_running, android.widget.Toast.LENGTH_LONG).show()
                else model.resetData(img)
            },
            onDismiss = { resetFor = null },
        )
    }
    deleteFor?.let { img ->
        SeslDialog(
            title = stringResource(R.string.delete_title, img.name),
            message = stringResource(R.string.delete_text, Formatter.formatShortFileSize(ctx, img.sizeBytes)),
            positive = stringResource(R.string.delete),
            negative = stringResource(R.string.cancel),
            destructive = true,
            onPositive = {
                deleteFor = null
                if (model.vmRunning(img)) android.widget.Toast.makeText(ctx, R.string.reset_running, android.widget.Toast.LENGTH_LONG).show()
                else model.delete(img)
            },
            onDismiss = { deleteFor = null },
        )
    }
    renameFor?.let { img ->
        SeslDialog(
            title = stringResource(R.string.name),
            input = img.name,
            positive = stringResource(R.string.save),
            negative = stringResource(R.string.cancel),
            onPositive = { name -> model.rename(img, name.trim().ifEmpty { img.name }); renameFor = null },
            onDismiss = { renameFor = null },
        )
    }
    if (newFolderOpen) FolderNameDialog(
        R.string.folder_new,
        "",
        onDismiss = { newFolderOpen = false; newFolderRom = null },
        onConfirm = { name ->
            arranger.update(arranger.layout().createFolder(LibLayout.newFolderId(), name, newFolderRom)); arranger.commit()
            newFolderOpen = false; newFolderRom = null
        },
    )
    renameFolderId?.let { id ->
        arranger.layout().folders[id]?.let { f ->
            FolderNameDialog(
                R.string.folder_rename,
                f.name,
                onDismiss = { renameFolderId = null },
                onConfirm = { name -> arranger.update(arranger.layout().renameFolder(id, name)); arranger.commit(); renameFolderId = null },
            )
        }
    }
    moveFor?.let { img ->
        MoveToFolderDialog(
            img,
            arranger.layout(),
            onDismiss = { moveFor = null },
            onPick = { folder ->
                val l = arranger.layout()
                arranger.update(if (folder == null) l.takeOut(img.id) else l.setOpen(folder, true).moveRomToFolder(img.id, folder))
                arranger.commit(); moveFor = null
            },
            onNew = { openNewFolder(img.id); moveFor = null },
        )
    }
    if (help) HelpDialog(onDismiss = { help = false })
    romNote?.let { note ->
        AlertDialog(
            onDismissRequest = model::dismissRomNote,
            title = { Text(stringResource(R.string.vm_rom_note)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(note) } },
            confirmButton = { TextButton(onClick = model::dismissRomNote) { Text(stringResource(R.string.ok)) } },
        )
    }
    if (library) LibrarySheet(
        images.filter { it.baseId.isEmpty() },
        onDismiss = { library = false },
        onImportFile = { library = false; pick.launch(arrayOf("*/*")) },
        onImportFolder = { f -> library = false; model.import(android.net.Uri.fromFile(f)) },
        onNewMachine = { library = false; containerFrom = it },
    )
    containerFrom?.let { src ->
        ContainerDialog(
            src,
            images,
            onDismiss = { containerFrom = null },
            onCreate = { from, name, copy, settings -> containerFrom = null; model.clone(from, name, copy, settings) },
        )
    }

    PhantomProcessWarning()

    UpdateDialog(
        state = updateState,
        onDismiss = { updateState = UpdateState.Idle },
        onStartDownload = ::startDownload,
        onCancelDownload = {
            downloadJob?.cancel()
            updateState = UpdateState.Idle
        },
        onInstall = { file -> AppUpdateManager.installApk(ctx, file) },
        onOpenUrl = { url -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } },
    )
}

@Composable
private fun ContainerDialog(
    src: GuestImage,
    images: List<GuestImage>,
    onDismiss: () -> Unit,
    onCreate: (GuestImage, String, Boolean, app.aemu.core.VmSettings) -> Unit,
) {
    val from = remember(src.id) { src }
    var name by remember(from) { mutableStateOf("${from.name} (${images.count { it.baseId == from.id || it.baseId == from.baseId.ifEmpty { "-" } } + 2})") }
    var copy by remember { mutableStateOf(false) }
    var preset by remember { mutableStateOf(1) } // 0: Perf, 1: Balanced, 2: Lite
    var settings by remember(from) { mutableStateOf(from.settings) }
    val has32 = app.aemu.core.CpuInfo.hasAArch32
    val cs = MaterialTheme.colorScheme

    fun applyPreset(p: Int) {
        preset = p
        settings = when (p) {
            0 -> settings.copy(gpu = true, hwui = true, jit = true, lowRam = false, native32 = has32)
            1 -> settings.copy(gpu = true, hwui = true, jit = true, lowRam = false, native32 = false)
            else -> settings.copy(gpu = false, hwui = false, jit = true, lowRam = true, width = 480, height = 800, native32 = false)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.ContentCopy, null, tint = cs.primary) },
        title = { Text(stringResource(R.string.vmos_add_title), style = LocalTextStyle.current) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(stringResource(R.string.section_systems), style = MaterialTheme.typography.labelMedium, color = cs.primary)
                        Text("${from.name} · ${from.displayVersion}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(from.skin, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(stringResource(R.string.vmos_preset_title), style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                val presets = listOf(
                    0 to stringResource(R.string.vmos_preset_perf),
                    1 to stringResource(R.string.vmos_preset_balanced),
                    2 to stringResource(R.string.vmos_preset_lite),
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((idx, label) in presets) {
                        val on = preset == idx
                        Surface(
                            onClick = { applyPreset(idx) },
                            shape = CircleShape,
                            color = if (on) cs.primary else cs.surfaceContainerHighest,
                            contentColor = if (on) cs.onPrimary else cs.onSurface,
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (idx == 0) {
                                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                }
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { copy = !copy }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(copy, { copy = it })
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.container_copy_data), style = MaterialTheme.typography.bodyMedium)
                }

                if (has32) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable {
                            settings = settings.copy(native32 = !settings.native32)
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(settings.native32, { settings = settings.copy(native32 = it) })
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.vs_native32), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.vs_native32_sub), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                    }
                }

                Text(stringResource(R.string.container_hint), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(from, name.trim().ifEmpty { from.name }, copy, settings) }) {
                Text(stringResource(R.string.container_create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** All-files access banner: guest shared folder at Internal storage/AEmulator. */
@Composable
private fun StorageAccessCard() {
    if (Build.VERSION.SDK_INT < 30) return
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(android.os.Environment.isExternalStorageManager()) }
    val life = LocalLifecycleOwner.current
    DisposableEffect(life) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) granted = android.os.Environment.isExternalStorageManager()
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }
    var ignored by remember { mutableStateOf(AppPrefs.storageWarningIgnored(ctx)) }
    var confirmIgnore by rememberSaveable { mutableStateOf(false) }
    if (granted || ignored) return
    if (confirmIgnore) {
        SeslDialog(
            title = stringResource(R.string.storage_ignore_title),
            message = stringResource(R.string.storage_ignore_text),
            positive = stringResource(R.string.phantom_ignore),
            negative = stringResource(R.string.cancel),
            onPositive = { AppPrefs.setStorageWarningIgnored(ctx, true); confirmIgnore = false; ignored = true },
            onDismiss = { confirmIgnore = false },
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(stringResource(R.string.storage_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.storage_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { confirmIgnore = true }) { Text(stringResource(R.string.phantom_ignore)) }
                Button(
                    shape = CircleShape,
                    onClick = {
                        runCatching {
                            ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                android.net.Uri.parse("package:${ctx.packageName}")))
                        }.onFailure { ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    },
                ) { Text(stringResource(R.string.allow)) }
            }
        }
    }
}

/** Which of several images of one partition to import; the first option (slot "a", or no slot) is preselected. */
@Composable
private fun PartitionChoiceDialog(prompt: PartitionPrompt, onPick: (Int) -> Unit, onCancel: () -> Unit) {
    if (LocalSeslHost.current) return androidx.compose.runtime.key(prompt) {
        SeslDialog(
            title = stringResource(R.string.imp_choice_title, prompt.partition),
            message = stringResource(R.string.imp_choice_text, prompt.partition, prompt.index, prompt.total),
            items = prompt.options,
            checkedItem = 0,
            cancelable = false,
            positive = stringResource(R.string.imp_choice_ok),
            negative = stringResource(R.string.imp_choice_cancel),
            onItem = onPick,
            onNegative = onCancel,
            onDismiss = onCancel,
        )
    }
    var selected by remember(prompt) { mutableStateOf(0) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.imp_choice_title, prompt.partition)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.imp_choice_text, prompt.partition, prompt.index, prompt.total), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                prompt.options.forEachIndexed { i, option ->
                    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { selected = i }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected == i, onClick = { selected = i })
                        Spacer(Modifier.width(8.dp))
                        Text(option, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onPick(selected) }) { Text(stringResource(R.string.imp_choice_ok)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.imp_choice_cancel)) } },
    )
}

@Composable
private fun ImportCard(s: ImportState, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = if (s.error != null) cs.errorContainer else cs.surfaceContainer),
        shape = RoundedCornerShape(26.dp),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.active) {
                    CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp, strokeCap = StrokeCap.Round)
                } else {
                    Icon(
                        if (s.error != null) Icons.Rounded.Warning else Icons.Rounded.Android,
                        null,
                        tint = if (s.error != null) cs.error else cs.primary,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            s.error != null -> stringResource(R.string.import_failed)
                            s.active -> stringResource(R.string.import_running)
                            else -> stringResource(R.string.import_done)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(s.file, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(12.dp))
            when {
                s.error != null -> Text(s.error, style = MaterialTheme.typography.bodyMedium)
                s.active -> {
                    if (s.progress in 0f..1f) {
                        LinearProgressIndicator(
                            progress = { s.progress },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                            strokeCap = StrokeCap.Round,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                            strokeCap = StrokeCap.Round,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val stepLines = s.step.split('\n', limit = 2)
                    Text(stepLines[0], style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (stepLines.size > 1) Text(stepLines[1], style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1)
                }
                s.done != null -> {
                    Text("${s.done.name} · ${s.done.displayVersion} · ${s.done.skin}", style = MaterialTheme.typography.bodyMedium)
                    ImportWarnings.visible(s.done.warnings).forEach {
                        Text("• " + ImportWarnings.text(ctx, it), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (s.active) TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                else TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
            }
        }
    }
}

/** Firmware found in Internal storage/aemulator/firmware, rescanned whenever the screen comes back. */
@Composable
private fun FirmwareFolderCard(onImport: (java.io.File) -> Unit) {
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(emptyList<java.io.File>()) }
    val life = LocalLifecycleOwner.current
    DisposableEffect(life) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) Thread { files = app.aemu.core.FirmwareFolder.list() }.start()
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }
    if (files.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column {
                Text(stringResource(R.string.fw_folder_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("aemulator/firmware", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (f in files.take(8)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Formatter.formatShortFileSize(ctx, f.length()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = { onImport(f) }, shape = CircleShape) {
                        Text(stringResource(R.string.fw_folder_import))
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpDialog(onDismiss: () -> Unit) {
    SeslDialog(
        title = stringResource(R.string.help_title),
        message = stringResource(R.string.help_text),
        positive = stringResource(R.string.ok),
        onPositive = { onDismiss() },
        onDismiss = onDismiss,
    )
}
