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
