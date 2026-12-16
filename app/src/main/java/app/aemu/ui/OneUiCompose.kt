/* Added for OneAEmu on 2026-12-16: the pieces that let Compose content sit inside the One UI (SESL) screens.
 * GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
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
 * [items]: rows to tap ([onItem]); [input]: the starting text of a single-line box, handed to [onPositive].
 */
@Composable
fun SeslDialog(
    title: CharSequence?,
    message: CharSequence? = null,
    positive: String? = null,
    negative: String? = null,
    destructive: Boolean = false,
    items: List<CharSequence>? = null,
    checkedItem: Int = -1,
    input: String? = null,
    inputHint: String? = null,
    onItem: (Int) -> Unit = {},
    onPositive: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val pos by rememberUpdatedState(onPositive)
    val item by rememberUpdatedState(onItem)
    androidx.compose.runtime.DisposableEffect(Unit) {
        var box: android.widget.EditText? = null
        val b = androidx.appcompat.app.AlertDialog.Builder(ctx)
        if (title != null) b.setTitle(title)
        if (message != null) b.setMessage(message)
        if (items != null) {
            val arr = items.toTypedArray()
            if (checkedItem >= 0) b.setSingleChoiceItems(arr, checkedItem) { _, i -> item(i) } else b.setItems(arr) { _, i -> item(i) }
        }
        if (input != null) {
            box = androidx.appcompat.widget.AppCompatEditText(ctx).apply {
                setText(input); setSelection(input.length); isSingleLine = true; hint = inputHint
            }
            val pad = (24 * ctx.resources.displayMetrics.density).toInt()
            b.setView(android.widget.FrameLayout(ctx).apply { setPadding(pad, pad / 3, pad, 0); addView(box) })
        }
        if (positive != null) b.setPositiveButton(positive) { _, _ -> pos(box?.text?.toString() ?: "") }
        if (negative != null) b.setNegativeButton(negative) { _, _ -> dismiss() }
        b.setOnCancelListener { dismiss() }
        val d = b.create()
        if (input != null) d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        if (destructive) d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setTextColor(0xFFE63E3E.toInt())
        onDispose { d.setOnCancelListener(null); d.dismiss() }
    }
}
