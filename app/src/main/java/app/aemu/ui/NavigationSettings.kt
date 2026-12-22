package app.aemu.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import app.aemu.ui.sesl.Checkbox
import app.aemu.ui.sesl.Slider
import app.aemu.ui.sesl.ListItem
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.aemu.R
import app.aemu.core.NavButton
import app.aemu.core.NavControls
import app.aemu.core.VmSettings

internal fun NavButton.labelRes(): Int = when (this) {
    NavButton.BACK -> R.string.back
    NavButton.HOME -> R.string.home
    NavButton.RECENTS -> R.string.recents
    NavButton.MENU -> R.string.menu
    NavButton.SEARCH -> R.string.nav_search
    NavButton.POWER -> R.string.nav_power
    NavButton.VOLUME_DOWN -> R.string.nav_volume_down
    NavButton.VOLUME_UP -> R.string.nav_volume_up
    NavButton.UP -> R.string.nav_up
    NavButton.DOWN -> R.string.nav_down
    NavButton.LEFT -> R.string.nav_left
    NavButton.RIGHT -> R.string.nav_right
    NavButton.CENTER -> R.string.nav_center
    NavButton.CALL -> R.string.nav_call
    NavButton.END_CALL -> R.string.nav_end_call
    NavButton.LOCK -> R.string.nav_lock
}

@Composable
internal fun NavigationSettings(s: VmSettings, preRelease: Boolean = false, xperiaPlay: Boolean = false, set: (VmSettings) -> Unit) {
    val buttons = NavControls.parse(s.navButtons) - NavButton.LOCK
    if (s.showNavBar && LocalSeslHost.current) {
        // One UI: the buttons are one row (the chosen ones as its summary) that opens a checkbox dialog, and the
        // order is a short list with up / down arrows
        var picking by remember { mutableStateOf(false) }
        val choices = NavButton.entries - NavButton.LOCK
        val labels = choices.associateWith { stringResource(it.labelRes()) }
        val names = choices.map { labels.getValue(it) }
        ListItem(
            headlineContent = { Text(stringResource(R.string.nav_buttons)) },
            supportingContent = { Text(buttons.joinToString(", ") { labels.getValue(it) }, color = MaterialTheme.colorScheme.primary) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable { picking = true },
        )
        if (picking) SeslMultiChoiceDialog(stringResource(R.string.nav_buttons), names, choices.map { it in buttons },
            stringResource(R.string.ok), stringResource(R.string.cancel), onDismiss = { picking = false },
            onDone = { ticks ->
                picking = false
                // keep the order of the buttons already chosen, new ones go at the end
                val chosen = choices.filterIndexed { i, _ -> ticks[i] }
                set(s.copy(navButtons = NavControls.encode(buttons.filter { it in chosen } + chosen.filter { it !in buttons })))
            })
        Text(stringResource(R.string.nav_order), style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        buttons.forEachIndexed { index, button ->
            fun move(to: Int) {
                val order = buttons.toMutableList()
                order.removeAt(index); order.add(to, button)
                set(s.copy(navButtons = NavControls.encode(order)))
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1}. ${labels.getValue(button)}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton({ move(index - 1) }, enabled = index > 0) {
                    Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.nav_earlier))
                }
                IconButton({ move(index + 1) }, enabled = index < buttons.lastIndex) {
                    Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.nav_later))
                }
            }
        }
        TextButton({ set(s.copy(navButtons = NavControls.DEFAULT_BUTTONS)) }, Modifier.padding(start = 4.dp)) { Text(stringResource(R.string.nav_reset)) }
    } else if (s.showNavBar) {
        Text(stringResource(R.string.nav_buttons), modifier = Modifier.padding(horizontal = 16.dp))
        (NavButton.entries - NavButton.LOCK).forEach { button ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(button in buttons, { on ->
                    set(s.copy(navButtons = NavControls.encode(if (on) buttons + button else buttons - button)))
                })
                Text(stringResource(button.labelRes()), modifier = Modifier.weight(1f))
            }
        }
        Text(stringResource(R.string.nav_order), modifier = Modifier.padding(horizontal = 16.dp))
        buttons.forEachIndexed { index, button ->
            fun move(to: Int) {
                val order = buttons.toMutableList()
                order.removeAt(index); order.add(to, button)
                set(s.copy(navButtons = NavControls.encode(order)))
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1}. ${stringResource(button.labelRes())}", Modifier.weight(1f))
                TextButton({ move(index - 1) }, enabled = index > 0) { Text(stringResource(R.string.nav_earlier)) }
                TextButton({ move(index + 1) }, enabled = index < buttons.lastIndex) { Text(stringResource(R.string.nav_later)) }
            }
        }
        TextButton({ set(s.copy(navButtons = NavControls.DEFAULT_BUTTONS)) }) { Text(stringResource(R.string.nav_reset)) }
    }
    Toggle(stringResource(R.string.nav_trackball), stringResource(R.string.nav_trackball_sub), s.trackball) { set(s.copy(trackball = it)) }
    if (s.trackball) {
        Toggle(stringResource(R.string.nav_dpad_mode), stringResource(R.string.nav_dpad_sub), s.trackballDpad) { set(s.copy(trackballDpad = it)) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.nav_sensitivity, s.trackballStepDp))
            Slider(s.trackballStepDp.toFloat(), { set(s.copy(trackballStepDp = it.toInt().coerceIn(4, 48))) }, valueRange = 4f..48f)
        }
    }
    // a pre-1.0 image has one combined keypad and keyboard window of its own, always on: neither input method applies
    if (!preRelease) {
        Toggle(stringResource(R.string.vi_mouse), stringResource(R.string.vi_mouse_sub), s.mouse) { set(s.copy(mouse = it)) }
        Toggle(stringResource(R.string.vi_keyboard), stringResource(R.string.vi_keyboard_sub), s.keyboard) { set(s.copy(keyboard = it)) }
        Toggle(stringResource(R.string.vi_keypad), stringResource(R.string.vi_keypad_sub), s.keypad) { set(s.copy(keypad = it)) }
        Toggle(stringResource(R.string.vi_spen), stringResource(R.string.vi_spen_sub), s.spen) { set(s.copy(spen = it)) }
        Toggle(stringResource(R.string.vi_gamepad), stringResource(R.string.vi_gamepad_sub), s.gamepad) { set(s.copy(gamepad = it)) }
        // only for an R800 machine (the caller decides: the app-wide defaults have no model and never pass it)
        if (xperiaPlay) Toggle(stringResource(R.string.vi_xperia_play), stringResource(R.string.vi_xperia_play_sub), s.xperiaPlay) { set(s.copy(xperiaPlay = it)) }
    }
}
