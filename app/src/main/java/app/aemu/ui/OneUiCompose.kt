/* Added for OneAEmu on 2026-12-16: the pieces that let Compose content sit inside the One UI (SESL) screens.
 * GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.remember
import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import app.aemu.R
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/** True under a SESL (AppCompat + OneUITheme) activity: SESL widgets can be inflated from its context. */
val LocalSeslHost = compositionLocalOf { false }

/** True whenever Compose widgets (dialogs, menus, sliders, text fields, list items) should use the One UI look. */
val LocalOneUiLook = compositionLocalOf { false }

/**
 * On large / landscape screens (GoogleBook, tablets, desktop windowing), start with the collapsing One UI app bar
 * collapsed so the extended title does not consume 30%+ of vertical space while keeping it expandable by scrolling.
 */
fun dev.oneuiproject.oneui.layout.ToolbarLayout.applyAdaptiveExpansion(activity: android.app.Activity) {
    val cfg = activity.resources.configuration
    val compactHeight = cfg.screenHeightDp < 620 || cfg.screenWidthDp >= 840
    if (compactHeight) setExpanded(false, false)
}

/** True inside a [SeslGroup]: the group shows the section title, so the content does not repeat it. */
val LocalInSeslGroup = compositionLocalOf { false }

/** One UI's list group: a small gray title, then the rows on a rounded card (SESL's background_color). */
@Composable
fun SeslGroup(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        if (title != null) Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 18.dp, bottom = 8.dp))
        // the card is drawn by hand, not by a Surface, so it hands its text colour down itself
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 6.dp, vertical = 8.dp), content = content)
        }
    }
}

/** SESL's own switch (androidx.appcompat.widget.SwitchCompat from sesl-appcompat) in a Compose row. */
@Composable
fun SeslSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val change by rememberUpdatedState(onCheckedChange)
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            androidx.appcompat.widget.SwitchCompat(ctx).apply {
                // tag = the state Compose last asked for; only a change away from it is the user's
                setOnCheckedChangeListener { v, on -> if (on != v.tag) change(on) }
            }
        },
        update = { v ->
            v.tag = checked
            if (v.isChecked != checked) v.isChecked = checked
            v.isEnabled = enabled
        },
    )
}

/** SESL's own checkbox (androidx.appcompat.widget.AppCompatCheckBox from sesl-appcompat) in Compose. */
@Composable
fun SeslCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val change by rememberUpdatedState(onCheckedChange)
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            androidx.appcompat.widget.AppCompatCheckBox(ctx).apply {
                setOnCheckedChangeListener { v, on -> if (on != v.tag) change?.invoke(on) }
            }
        },
        update = { v ->
            v.tag = checked
            if (v.isChecked != checked) v.isChecked = checked
            v.isEnabled = enabled
            v.isClickable = onCheckedChange != null
        },
    )
}

/** SESL's own radio button (androidx.appcompat.widget.AppCompatRadioButton from sesl-appcompat) in Compose. */
@Composable
fun SeslRadioButton(selected: Boolean, onClick: (() -> Unit)?, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val click by rememberUpdatedState(onClick)
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            androidx.appcompat.widget.AppCompatRadioButton(ctx).apply {
                setOnClickListener { click?.invoke() }
            }
        },
        update = { v ->
            if (v.isChecked != selected) v.isChecked = selected
            v.isEnabled = enabled
            v.isClickable = onClick != null
        },
    )
}

/**
 * SESL's own animated circular spinner ([androidx.appcompat.widget.SeslProgressBar] with Samsung One UI's
 * dual-color 4-dot `@drawable/sesl_progress` animation) in Compose.
 */
@Composable
fun SeslProgressSpinner(modifier: Modifier = Modifier, tint: androidx.compose.ui.graphics.Color? = null) {
    val hostIsSesl = LocalSeslHost.current
    AndroidView(
        modifier = modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp),
        factory = { ctx ->
            val themed = if (hostIsSesl) ctx else androidx.appcompat.view.ContextThemeWrapper(ctx, R.style.Theme_OneAEmu)
            androidx.appcompat.widget.SeslProgressBar(themed, null, android.R.attr.progressBarStyle).apply {
                isIndeterminate = true
                minWidth = 0
                minHeight = 0
                maxWidth = Int.MAX_VALUE
                maxHeight = Int.MAX_VALUE
            }
        },
        update = { v ->
            v.indeterminateTintList = tint?.let { android.content.res.ColorStateList.valueOf(it.toArgb()) }
        },
    )
}

/** What the One UI VM settings screen and the settings content share: the tab's category, Save and whether it may. */
internal class VmSettingsEmbed {
    var category by mutableStateOf(SettingsCategory.SCREEN)
    var canSave by mutableStateOf(true)
    var save: () -> Unit = {}
}

/**
 * A SESL (AppCompat) AlertDialog shown from Compose while this is in the composition: One UI's dialog with its
 * buttons, list rows or a text box. Leaving the composition closes it; Back / outside touches call [onDismiss].
 * [items]: rows to tap ([onItem]); with [checkedItem] and [positive] they are radio rows and [onItem] gets the
 * choice when the positive button is pressed. [input]: the starting text of a single-line box, handed to
 * [onPositive]. [onNegative] defaults to [onDismiss]; [cancelable] false ignores Back and outside touches.
 */
@Composable
fun SeslDialog(
    title: CharSequence?,
    message: CharSequence? = null,
    positive: String? = null,
    negative: String? = null,
    neutral: String? = null,
    destructive: Boolean = false,
    cancelable: Boolean = true,
    items: List<CharSequence>? = null,
    checkedItem: Int = -1,
    input: String? = null,
    inputHint: String? = null,
    onItem: (Int) -> Unit = {},
    onPositive: (String) -> Unit = {},
    onNegative: (() -> Unit)? = null,
    onNeutral: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val pos by rememberUpdatedState(onPositive)
    val item by rememberUpdatedState(onItem)
    val neg by rememberUpdatedState(onNegative ?: onDismiss)
    val neu by rememberUpdatedState(onNeutral)
    androidx.compose.runtime.DisposableEffect(Unit) {
        var box: android.widget.EditText? = null
        var sel = checkedItem
        val b = androidx.appcompat.app.AlertDialog.Builder(ctx)
        if (title != null) b.setTitle(title)
        if (message != null && items != null && checkedItem >= 0) {
            // AlertDialog shows either a message or a list, never both: text and SESL radio buttons in one view
            val dp = ctx.resources.displayMetrics.density
            val group = android.widget.RadioGroup(ctx)
            items.forEachIndexed { i, label ->
                group.addView(androidx.appcompat.widget.AppCompatRadioButton(ctx).apply {
                    id = android.view.View.generateViewId(); text = label; textSize = 16f
                    minHeight = (48 * dp).toInt(); isChecked = i == checkedItem
                    setOnCheckedChangeListener { _, on -> if (on) { sel = i; if (positive == null) item(i) } }
                })
            }
            val body = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding((24 * dp).toInt(), (4 * dp).toInt(), (24 * dp).toInt(), 0)
                addView(android.widget.TextView(ctx).apply {
                    text = message; textSize = 15f
                    setTextColor(com.google.android.material.color.MaterialColors.getColor(ctx, android.R.attr.textColorSecondary, 0xFF848487.toInt()))
                    setPadding(0, 0, 0, (8 * dp).toInt())
                })
                addView(group)
            }
            b.setView(android.widget.ScrollView(ctx).apply { addView(body) })
        } else if (message != null) b.setMessage(message)
        if (items != null && !(message != null && checkedItem >= 0)) {
            val arr = items.toTypedArray()
            when {
                checkedItem >= 0 && positive != null -> b.setSingleChoiceItems(arr, checkedItem) { _, i -> sel = i }
                checkedItem >= 0 -> b.setSingleChoiceItems(arr, checkedItem) { _, i -> item(i) }
                else -> b.setItems(arr) { _, i -> item(i) }
            }
        }
        if (input != null) {
            box = androidx.appcompat.widget.AppCompatEditText(ctx).apply {
                setText(input); setSelection(input.length); isSingleLine = true; hint = inputHint
            }
            val pad = (24 * ctx.resources.displayMetrics.density).toInt()
            b.setView(android.widget.FrameLayout(ctx).apply { setPadding(pad, pad / 3, pad, 0); addView(box) })
        }
        if (positive != null) b.setPositiveButton(positive) { _, _ ->
            if (items != null && checkedItem >= 0) item(sel)
            pos(box?.text?.toString() ?: "")
        }
        if (negative != null) b.setNegativeButton(negative) { _, _ -> neg() }
        if (neutral != null) b.setNeutralButton(neutral) { _, _ -> neu() }
        b.setCancelable(cancelable)
        b.setOnCancelListener { dismiss() }
        val d = b.create()
        if (input != null) d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        if (destructive) d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setTextColor(0xFFE63E3E.toInt())
        onDispose { d.setOnCancelListener(null); d.dismiss() }
    }
}

/**
 * A full-screen One UI page shown from Compose: the big centered title of an expanded SESL app bar that scrolls
 * away, and a small bar with Back and the title that fades in once it has. For pickers that were bottom sheets.
 */
@Composable
fun SeslFullScreen(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onBack, properties = androidx.compose.ui.window.DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val scroll = androidx.compose.foundation.rememberScrollState()
        val density = androidx.compose.ui.platform.LocalDensity.current
        // like SESL's expanded app bar: the big title, then the bar with Back below it; once both have scrolled
        // away, a pinned bar with Back and the small title takes their place
        val headerPx = with(density) { 256.dp.toPx() }
        val onBg = MaterialTheme.colorScheme.onBackground
        val back = androidx.compose.ui.res.painterResource(androidx.appcompat.R.drawable.sesl_ic_ab_back_light)
        @Composable
        fun BackButton() = androidx.compose.material3.IconButton(onClick = onBack) {
            androidx.compose.material3.Icon(back, stringResource(R.string.back), Modifier.size(24.dp), tint = onBg)
        }
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 600.dp
            val titleHeight = if (wide) 120.dp else 200.dp
            val wideHeaderPx = with(density) { (titleHeight + 56.dp).toPx() }
            Column(Modifier.fillMaxSize().verticalScroll(scroll).statusBarsPadding().navigationBarsPadding().imePadding(),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(titleHeight),
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Text(title, fontSize = if (wide) 28.sp else 32.sp, lineHeight = if (wide) 36.sp else 40.sp,
                        fontWeight = FontWeight.SemiBold, color = onBg,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp)
                            .graphicsLayer { alpha = (1f - scroll.value / (wideHeaderPx * 0.6f)).coerceIn(0f, 1f) })
                }
                Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { BackButton() }
                Column(Modifier.then(if (wide) Modifier.widthIn(max = 860.dp) else Modifier)
                    .fillMaxWidth().padding(horizontal = if (wide) 24.dp else 10.dp)) { content() }
            }
            val pinned = ((scroll.value - wideHeaderPx * 0.8f) / (wideHeaderPx * 0.2f)).coerceIn(0f, 1f)
            if (pinned > 0f) Row(Modifier.fillMaxWidth().graphicsLayer { alpha = pinned }
                .background(MaterialTheme.colorScheme.background).statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                BackButton()
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = onBg,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        }
    }
}

/**
 * One UI's own pop-up menu (SESL PopupMenu) for a Compose button: while [expanded] it shows [items] (label, action)
 * under a one-pixel anchor placed by [modifier] (put it at the button's bottom end). Items from [dividerBefore] on are
 * a second group, set apart by a divider. Each action closes the menu itself; a touch outside calls [onDismiss].
 */
@Composable
fun SeslPopup(expanded: Boolean, onDismiss: () -> Unit, items: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier, dividerBefore: Int = -1) {
    var anchor by androidx.compose.runtime.remember { mutableStateOf<android.view.View?>(null) }
    AndroidView(factory = { android.view.View(it).also { v -> anchor = v } }, modifier = modifier.size(1.dp))
    val dismiss by rememberUpdatedState(onDismiss)
    val acts by rememberUpdatedState(items)
    androidx.compose.runtime.DisposableEffect(expanded, anchor) {
        val a = anchor
        if (!expanded || a == null) return@DisposableEffect onDispose {}
        val p = androidx.appcompat.widget.PopupMenu(a.context, a, android.view.Gravity.END)
        acts.forEachIndexed { i, (label, _) -> p.menu.add(if (dividerBefore in 0..i) 1 else 0, i, i, label) }
        androidx.core.view.MenuCompat.setGroupDividerEnabled(p.menu, true)
        p.setOnMenuItemClickListener { acts[it.itemId].second(); true }
        p.setOnDismissListener { dismiss() }
        p.show()
        onDispose { p.setOnDismissListener(null); p.dismiss() }
    }
}

/** A SESL dialog with a checkbox per item; [onDone] gets the ticks when the positive button is pressed. */
@Composable
fun SeslMultiChoiceDialog(title: String, items: List<String>, checked: List<Boolean>, positive: String, negative: String,
                          onDone: (List<Boolean>) -> Unit, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val done by rememberUpdatedState(onDone)
    val dismiss by rememberUpdatedState(onDismiss)
    androidx.compose.runtime.DisposableEffect(Unit) {
        val ticks = checked.toBooleanArray()
        val d = androidx.appcompat.app.AlertDialog.Builder(ctx)
            .setTitle(title)
            .setMultiChoiceItems(items.toTypedArray(), ticks) { _, i, on -> ticks[i] = on }
            .setPositiveButton(positive) { _, _ -> done(ticks.toList()) }
            .setNegativeButton(negative) { _, _ -> dismiss() }
            .setOnCancelListener { dismiss() }
            .create()
        d.show()
        onDispose { d.setOnCancelListener(null); d.dismiss() }
    }
}

/**
 * A setting's description. In the One UI screens a long one shows its first sentence (two lines at most) and an
 * info mark; touching it shows the whole text in a SESL dialog, as Samsung's own settings do. Elsewhere: the text.
 */
@Composable
fun SettingText(text: String) {
    if (!LocalSeslHost.current || text.length <= LONG_TEXT) { Text(text); return }
    var open by remember { mutableStateOf(false) }
    val cut = Regex("""\.(\s|$)""").find(text)?.range?.first
    val short = if (cut != null && cut in 20..LONG_TEXT) text.substring(0, cut + 1) else text
    Row(Modifier.clickable { open = true }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(short, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Info, null,
            Modifier.padding(start = 6.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
    }
    if (open) SeslDialog(null, message = text, positive = stringResource(R.string.ok), onPositive = { open = false }, onDismiss = { open = false })
}

private const val LONG_TEXT = 110

/**
 * A group of settings that in the One UI screens is one row (its [title] and a [summary] of what is set) opening
 * its own page, like Samsung's sub-settings. Elsewhere the settings are shown in place.
 */
@Composable
fun SeslSubPage(title: String, summary: String?, content: @Composable ColumnScope.() -> Unit) {
    if (!LocalSeslHost.current) { Column(content = content); return }
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        if (!summary.isNullOrEmpty()) Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
            maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
    if (open) SeslFullScreen(title, { open = false }) {
        androidx.compose.runtime.CompositionLocalProvider(LocalInSeslGroup provides true) { SeslGroup(null) { content() } }
    }
}
