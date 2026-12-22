/* One UI 8.5 / 9 home components for OneAEmu: unified adaptive device cards, filter bar, empty state and firmware library page.
 * GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.ui

import android.text.format.Formatter
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aemu.R
import app.aemu.core.Engine
import app.aemu.core.GuestImage
import app.aemu.core.ImportWarnings

/** Vendor accent gradient used on the One UI squircle device badge so TouchWiz, MIUI, Sense, Xperia, AOSP… stand out cleanly. */
internal fun skinColors(img: GuestImage): List<Color> {
    val skin = img.skin.lowercase()
    val s = (img.skin + " " + img.brand).lowercase()
    return when {
        skin == "wear" || skin.startsWith("wear ") -> listOf(Color(0xFFFFCA28), Color(0xFFC77800))
        skin.endsWith(" tv") -> listOf(Color(0xFFD65DB1), Color(0xFF6A1B6E))
        skin.startsWith("glass") -> listOf(Color(0xFF90A4AE), Color(0xFF37474F))
        skin == "desktop" -> listOf(Color(0xFF00ACC1), Color(0xFF1A237E))
        "miui" in s || "hyperos" in s -> listOf(Color(0xFFFF8A3D), Color(0xFFE2462E))
        "touchwiz" in s || "one ui" in s || "samsung" in s -> listOf(Color(0xFF387AFF), Color(0xFF1A46B8))
        "sense" in s || "htc" in s -> listOf(Color(0xFF6EC446), Color(0xFF2B7A30))
        "xperia" in s || "sony" in s -> listOf(Color(0xFF8E7CFF), Color(0xFF3B2A8F))
        "coloros" in s || "realme" in s || "oppo" in s -> listOf(Color(0xFF2FD6A7), Color(0xFF0E7C68))
        "xos" in s || "xui" in s || "hios" in s || "infinix" in s || "tecno" in s -> listOf(Color(0xFF39C8F0), Color(0xFF1765B5))
        "motoblur" in s || "motorola" in s -> listOf(Color(0xFF5C6BC0), Color(0xFF263238))
        "emui" in s || "huawei" in s || "honor" in s -> listOf(Color(0xFFFF5252), Color(0xFF9B0F1B))
        "funtouch" in s || "originos" in s || "vivo" in s -> listOf(Color(0xFF536DFE), Color(0xFF1A237E))
        "flyme" in s || "meizu" in s -> listOf(Color(0xFF4FC3F7), Color(0xFF01579B))
        "cyanogen" in s || "lineage" in s -> listOf(Color(0xFF9CCC65), Color(0xFF33691E))
        "lg" in s -> listOf(Color(0xFFE5486B), Color(0xFF8E1F3E))
        else -> listOf(Color(0xFF34C08E), Color(0xFF0B6E66))
    }
}

internal enum class HomeFilter { ALL, ACTIVE, BIT64, BIT32 }

/** One UI 8.5 / 9 pill filter strip: clean capsule chips sitting directly on the SESL canvas. */
@Composable
internal fun OneUiFilterBar(
    selected: HomeFilter,
    hasActive: Boolean,
    has64: Boolean,
    has32: Boolean,
    onSelect: (HomeFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val options = buildList {
        add(HomeFilter.ALL to stringResource(R.string.home_filter_all))
        if (hasActive) add(HomeFilter.ACTIVE to stringResource(R.string.home_filter_active))
        if (has64 && has32) {
            add(HomeFilter.BIT64 to stringResource(R.string.home_filter_64))
            add(HomeFilter.BIT32 to stringResource(R.string.home_filter_32))
        }
    }
    if (options.size <= 1) return
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((filter, label) in options) {
            val on = selected == filter
            Surface(
                onClick = { onSelect(filter) },
                shape = CircleShape,
                color = if (on) cs.primary else cs.surfaceContainer,
                contentColor = if (on) cs.onPrimary else cs.onSurface,
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (filter == HomeFilter.ACTIVE) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) Color.White else Color(0xFF34C759)))
                    }
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

/**
 * Unified One UI 8.5 / 9 virtual machine card:
 * - 26dp rounded SESL card surface (#FCFCFF light / #17171A dark)
 * - 52dp One UI squircle device badge with vendor skin gradient, Android version and live running dot
 * - Clean One UI typography hierarchy (device title, skin/API/engine summary, resolution & storage)
 * - Pill Start/Open button (long-press for low-power LPM boot), quick Settings button on wide screens,
 *   and native SESL PopupMenu for management actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OneUiVmCard(
    img: GuestImage,
    baseName: String?,
    wide: Boolean,
    inFolder: Boolean,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onStart: () -> Unit,
    onLowPowerStart: () -> Unit,
    onSettings: () -> Unit,
    onRename: () -> Unit,
    onNewMachine: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    onMoveToFolder: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.985f else 1f,
        spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
        label = "ouiCardScale",
    )
    var menu by remember { mutableStateOf(false) }
    val gradient = remember(img.skin, img.brand) { skinColors(img) }
    val releaseShort = img.release.substringBefore(' ').take(5)
    val engineTag = if (img.effective().engine == Engine.N64) "64-bit" else "32-bit"
    val cleanTitle = img.name.removeSuffix(" · ${img.skin}").trim().ifEmpty { img.name }
    val warning = remember(img.warnings) { ImportWarnings.visible(img.warnings).firstOrNull() }
    val border = when {
        active -> BorderStroke(1.5.dp, cs.primary.copy(alpha = 0.7f))
        inFolder -> BorderStroke(1.dp, cs.primary.copy(alpha = 0.28f))
        else -> null
    }

    Surface(
        onClick = onStart,
        interactionSource = press,
        shape = RoundedCornerShape(26.dp),
        color = cs.surfaceContainer,
        contentColor = cs.onSurface,
        border = border,
        modifier = modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale },
    ) {
        Column(Modifier.padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // One UI 8.5 squircle icon badge (52dp, 18dp corner)
                Box(Modifier.size(52.dp)) {
                    Box(
                        Modifier.matchParentSize()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(gradient)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                releaseShort,
                                color = Color.White,
                                fontSize = if (releaseShort.length > 4) 13.sp else 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                            Text(
                                "API ${img.api}",
                                color = Color.White.copy(alpha = 0.84f),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 11.sp,
                                maxLines = 1,
                            )
                        }
                    }
                    if (active) {
                        Box(
                            Modifier.align(Alignment.TopEnd)
                                .size(13.dp)
                                .clip(CircleShape)
                                .background(cs.surfaceContainer)
                                .padding(2.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF34C759)),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        cleanTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${LibraryLabels.compactSkin(img.skin)} · $engineTag",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Rounded.MoreVert, stringResource(R.string.menu), tint = cs.onSurfaceVariant)
                    }
                    SeslPopup(
                        expanded = menu,
                        onDismiss = { menu = false },
                        items = buildList {
                            add(stringResource(R.string.settings) to { menu = false; onSettings() })
                            add(stringResource(R.string.rename) to { menu = false; onRename() })
                            add(stringResource(R.string.new_machine) to { menu = false; onNewMachine() })
                            if (onMoveToFolder != null) add(stringResource(R.string.folder_move) to { menu = false; onMoveToFolder() })
                            add(stringResource(R.string.reset_data) to { menu = false; onReset() })
                            add(stringResource(R.string.delete) to { menu = false; onDelete() })
                        },
                        modifier = Modifier.align(Alignment.BottomEnd),
                        dividerBefore = if (onMoveToFolder != null) 4 else 3,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Technical specs row (clean One UI secondary caption)
            val specs = listOfNotNull(
                "${img.settings.width}×${img.settings.height}",
                Formatter.formatShortFileSize(ctx, img.sizeBytes),
                if (img.lastBootMs > 0) "${img.lastBootMs / 1000} s" else null,
            ).joinToString(" · ")
            Text(
                specs,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (baseName != null) {
                Text(
                    stringResource(R.string.container_of, baseName),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (warning != null) {
                Text(
                    "⚠ " + ImportWarnings.text(ctx, warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(
                modifier = Modifier.padding(end = 6.dp),
                color = cs.outlineVariant.copy(alpha = 0.55f),
            )
            Spacer(Modifier.height(10.dp))

            // Bottom action row: One UI pill Start/Open button + Settings quick icon
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val lowPowerLabel = stringResource(R.string.lpm_start)
                Surface(
                    shape = CircleShape,
                    color = if (active) cs.primary else cs.primaryContainer,
                    contentColor = if (active) cs.onPrimary else cs.onPrimaryContainer,
                    modifier = Modifier.height(38.dp).clip(CircleShape).combinedClickable(
                        role = Role.Button,
                        onClick = onStart,
                        onLongClickLabel = if (!active) lowPowerLabel else null,
                        onLongClick = if (!active) onLowPowerStart else null,
                    ),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                        Text(
                            stringResource(if (active) R.string.open_vm else R.string.start),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (wide) {
                    TextButton(
                        onClick = onSettings,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Tune, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings), style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    IconButton(onClick = onSettings, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Rounded.Tune, stringResource(R.string.settings), tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/** One UI 8.5 / 9 empty library state: clean circular icon, clear messaging and adaptive pill actions. */
@Composable
internal fun OneUiEmptyState(
    onImport: () -> Unit,
    onCatalog: () -> Unit,
    onHelp: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 460.dp
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(shape = CircleShape, color = cs.primaryContainer, modifier = Modifier.size(84.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Android, null, Modifier.size(42.dp), tint = cs.onPrimaryContainer)
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.empty_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.empty_text),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 420.dp),
            )
            Spacer(Modifier.height(22.dp))
            if (compact) {
                Column(
                    modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Button(
                        onClick = onImport,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.add_import), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = onCatalog,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.List, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.catalog_title), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onImport, shape = CircleShape, modifier = Modifier.height(46.dp)) {
                        Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.add_import), maxLines = 1, softWrap = false)
                    }
                    FilledTonalButton(onClick = onCatalog, shape = CircleShape, modifier = Modifier.height(46.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.List, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.catalog_title), maxLines = 1, softWrap = false)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onHelp) { Text(stringResource(R.string.empty_help)) }
        }
    }
}

/**
 * The firmware library as a full-screen One UI page: import a file, make a new container from any imported
 * firmware, or pick an archive sitting in Internal storage/aemulator/firmware.
 */
@Composable
fun LibrarySheet(
    firmwares: List<GuestImage>,
    onDismiss: () -> Unit,
    onImportFile: () -> Unit,
    onImportFolder: (java.io.File) -> Unit,
    onNewMachine: (GuestImage) -> Unit,
) {
    var files by remember { mutableStateOf(emptyList<java.io.File>()) }
    DisposableEffect(Unit) {
        val t = Thread { files = app.aemu.core.FirmwareFolder.list() }.apply { start() }
        onDispose { t.interrupt() }
    }
    SeslLibraryPage(firmwares, files, onDismiss, onImportFile, onImportFolder, onNewMachine)
}

@Composable
private fun SeslLibraryPage(
    firmwares: List<GuestImage>,
    files: List<java.io.File>,
    onDismiss: () -> Unit,
    onImportFile: () -> Unit,
    onImportFolder: (java.io.File) -> Unit,
    onNewMachine: (GuestImage) -> Unit,
) {
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun Row2(
        title: String,
        summary: String?,
        onClick: (() -> Unit)?,
        leading: @Composable (() -> Unit)? = null,
        trailing: @Composable (() -> Unit)? = null,
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            leading?.invoke()
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (summary != null) Text(summary, style = MaterialTheme.typography.bodyMedium, color = sub)
            }
            trailing?.invoke()
        }
    }
    @Composable
    fun Divider() = HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    SeslFullScreen(stringResource(R.string.vmos_add_title), onBack = onDismiss) {
        Text(
            stringResource(R.string.add_container_sub),
            style = MaterialTheme.typography.bodyMedium,
            color = sub,
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp),
        )
        SeslGroup(null) {
            Row2(
                stringResource(R.string.add_import),
                stringResource(R.string.add_import_sub),
                onImportFile,
                leading = { Icon(Icons.Rounded.FileOpen, null, tint = MaterialTheme.colorScheme.primary) },
            )
        }
        SeslGroup(stringResource(R.string.vmos_tab_roms)) {
            if (firmwares.isEmpty()) Row2(stringResource(R.string.lib_empty), null, null)
            firmwares.forEachIndexed { i, fw ->
                if (i > 0) Divider()
                Row2(
                    fw.name,
                    "${fw.displayVersion} · ${fw.skin}",
                    { onNewMachine(fw) },
                    leading = {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(skinColors(fw))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                fw.release.substringBefore(' ').split('.').take(2).joinToString("."),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    },
                    trailing = { TextButton(onClick = { onNewMachine(fw) }) { Text(stringResource(R.string.container_create)) } },
                )
            }
        }
        if (files.isNotEmpty()) SeslGroup(stringResource(R.string.fw_folder_title)) {
            files.take(12).forEachIndexed { i, f ->
                if (i > 0) Divider()
                Row2(
                    f.name,
                    "${f.length() / 1_048_576} MB",
                    { onImportFolder(f) },
                    leading = { Icon(Icons.Rounded.Inventory2, null, tint = MaterialTheme.colorScheme.primary) },
                    trailing = { TextButton(onClick = { onImportFolder(f) }) { Text(stringResource(R.string.fw_folder_import)) } },
                )
            }
        }
    }
}
