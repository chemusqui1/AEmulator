/* Added for OneAEmu on 2026-12-16: the pieces that let Compose content sit inside the One UI (SESL) screens.
 * GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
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

/** True inside a [SeslGroup]: the group shows the section title, so the content does not repeat it. */
val LocalInSeslGroup = compositionLocalOf { false }

/** One UI's list group: a small gray title, then the rows on a rounded card (SESL's background_color). */
@Composable
fun SeslGroup(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        if (title != null) Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 18.dp, bottom = 8.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 6.dp, vertical = 8.dp), content = content)
    }
}

/** SESL's own switch (androidx.appcompat.widget.SwitchCompat from sesl-appcompat) in a Compose row. */
@Composable
fun SeslSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val change by rememberUpdatedState(onCheckedChange)
    AndroidView(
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

/** What the One UI VM settings screen and the settings content share: the tab's category, Save and whether it may. */
internal class VmSettingsEmbed {
    var category by mutableStateOf(SettingsCategory.ALL)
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
        val headerPx = with(density) { 200.dp.toPx() }
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).statusBarsPadding().navigationBarsPadding()
                .padding(horizontal = 10.dp)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(256.dp).padding(top = 56.dp),
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Text(title, fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp)
                            .graphicsLayer { alpha = (1f - scroll.value / headerPx).coerceIn(0f, 1f) })
                }
                content()
            }
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background.copy(
                    alpha = (scroll.value / headerPx).coerceIn(0f, 1f)))
                .statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.IconButton(onClick = onBack) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack,
                        stringResource(R.string.back), tint = MaterialTheme.colorScheme.onBackground)
                }
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = ((scroll.value - headerPx * 0.7f) / (headerPx * 0.3f)).coerceIn(0f, 1f) })
            }
        }
        }
    }
}
