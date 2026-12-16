/* Added for OneAEmu on 2026-12-16: One UI look for the Compose text fields, sliders and pop-up menus used across the
 * app's screens. GPL-3.0; see NOTICE.md. */
package app.aemu.ui.sesl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import app.aemu.ui.LocalSeslHost
import androidx.compose.material3.DropdownMenu as M3DropdownMenu
import androidx.compose.material3.DropdownMenuItem as M3DropdownMenuItem
import androidx.compose.material3.OutlinedTextField as M3OutlinedTextField
import androidx.compose.material3.Slider as M3Slider
import androidx.compose.material3.TextField as M3TextField

/*
 * Drop-in replacements, same names and parameters as Material 3: a file imports these instead of the material3 ones.
 * Outside the One UI screens (the VM window, its dialogs) they are exactly the Material 3 widgets.
 * Inside them (LocalSeslHost):
 *  - text fields are One UI edit texts: no outline box, a line under the text that turns the accent colour when focused;
 *  - sliders are SESL seek bars: a thin rounded track and a round thumb, no stop dots;
 *  - pop-up menus are One UI pop-ups: large rounded corners, the raised surface colour, text only.
 */

@Composable
private fun seslFieldColors(): TextFieldColors {
    val c = MaterialTheme.colorScheme
    return TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent, errorContainerColor = Color.Transparent,
        focusedIndicatorColor = c.primary, unfocusedIndicatorColor = c.outlineVariant,
        focusedLabelColor = c.primary, unfocusedLabelColor = c.onSurfaceVariant,
    )
}

@Composable
fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape? = null,
    colors: TextFieldColors? = null,
) {
    if (LocalSeslHost.current) M3TextField(
        value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
        prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
        maxLines, minLines, interactionSource, shape = RectangleShape, colors = colors ?: seslFieldColors(),
    ) else M3OutlinedTextField(
        value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
        prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
        maxLines, minLines, interactionSource, shape = shape ?: OutlinedTextFieldDefaults.shape,
        colors = colors ?: OutlinedTextFieldDefaults.colors(),
    )
}

@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    if (!LocalSeslHost.current) return M3Slider(value, onValueChange, modifier, enabled, valueRange, steps,
        onValueChangeFinished, colors, interactionSource)
    val c = MaterialTheme.colorScheme
    val active = if (enabled) c.primary else c.onSurface.copy(alpha = 0.38f)
    val inactive = c.outlineVariant
    M3Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, interactionSource = interactionSource, steps = steps,
        valueRange = valueRange,
        thumb = { Box(Modifier.size(22.dp).clip(CircleShape).background(active)) },
        track = { state ->
            val span = state.valueRange.endInclusive - state.valueRange.start
            val f = if (span <= 0f) 0f else ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(inactive)) {
                Box(Modifier.fillMaxWidth(f).height(5.dp).clip(RoundedCornerShape(50)).background(active))
            }
        },
    )
}

@Composable
fun DropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    scrollState: ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    shape: Shape? = null,
    containerColor: Color? = null,
    tonalElevation: Dp = MenuDefaults.TonalElevation,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sesl = LocalSeslHost.current
    M3DropdownMenu(
        expanded, onDismissRequest, modifier, offset, scrollState, properties,
        shape = shape ?: if (sesl) RoundedCornerShape(26.dp) else MenuDefaults.shape,
        containerColor = containerColor ?: if (sesl) MaterialTheme.colorScheme.surfaceContainerHigh else MenuDefaults.containerColor,
        tonalElevation = if (sesl) 0.dp else tonalElevation, shadowElevation = shadowElevation, border = border,
        content = content,
    )
}

@Composable
fun DropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors = MenuDefaults.itemColors(),
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
    interactionSource: MutableInteractionSource? = null,
) {
    val sesl = LocalSeslHost.current
    // One UI pop-up menus are text only, with roomier rows
    M3DropdownMenuItem(
        if (sesl) ({ androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.bodyLarge) { text() } }) else text, onClick, if (sesl) modifier.height(52.dp) else modifier,
        leadingIcon = if (sesl) null else leadingIcon, trailingIcon = trailingIcon, enabled = enabled, colors = colors,
        contentPadding = if (sesl) PaddingValues(horizontal = 24.dp) else contentPadding,
        interactionSource = interactionSource,
    )
}
