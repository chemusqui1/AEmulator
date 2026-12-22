/* Added for OneAEmu on 2026-12-16: One UI look for the Compose text fields, sliders and pop-up menus used across the
 * app's screens. GPL-3.0; see NOTICE.md. */
package app.aemu.ui.sesl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import app.aemu.ui.LocalOneUiLook
import app.aemu.ui.LocalSeslHost
import app.aemu.ui.SeslCheckbox
import app.aemu.ui.SeslRadioButton
import app.aemu.ui.SeslSwitch
import androidx.compose.material3.Checkbox as M3Checkbox
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu as M3DropdownMenu
import androidx.compose.material3.DropdownMenuItem as M3DropdownMenuItem
import androidx.compose.material3.OutlinedTextField as M3OutlinedTextField
import androidx.compose.material3.RadioButton as M3RadioButton
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider as M3Slider
import androidx.compose.material3.Switch as M3Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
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
    if (LocalSeslHost.current || LocalOneUiLook.current) {
        // One UI form field: the label always sits above in small grey type (so an empty field never looks filled in
        // with its own label), then the text over a line, with the hint inside while it is empty
        val c = MaterialTheme.colorScheme
        androidx.compose.foundation.layout.Column(modifier) {
            if (label != null) Box(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp)) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides if (isError) c.error else c.onSurfaceVariant,
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                ) { label() }
            }
            M3TextField(
                value, onValueChange, Modifier.fillMaxWidth(), enabled, readOnly, textStyle, null, placeholder, leadingIcon, trailingIcon,
                prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
                maxLines, minLines, interactionSource, shape = RectangleShape, colors = colors ?: seslFieldColors(),
            )
        }
    } else M3OutlinedTextField(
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
    if (!(LocalSeslHost.current || LocalOneUiLook.current)) return M3Slider(value, onValueChange, modifier, enabled, valueRange, steps,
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
    val sesl = LocalSeslHost.current || LocalOneUiLook.current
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
    val sesl = LocalSeslHost.current || LocalOneUiLook.current
    // One UI pop-up menus are text only, with roomier rows
    M3DropdownMenuItem(
        if (sesl) ({ androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.bodyLarge) { text() } }) else text, onClick, if (sesl) modifier.height(52.dp) else modifier,
        leadingIcon = if (sesl) null else leadingIcon, trailingIcon = trailingIcon, enabled = enabled, colors = colors,
        contentPadding = if (sesl) PaddingValues(horizontal = 24.dp) else contentPadding,
        interactionSource = interactionSource,
    )
}


/**
 * Material 3's ListItem lets a wide trailing part (a value button) take the whole row and squeeze the title into a
 * column of single letters. In the One UI screens: title and summary first, the trailing part at most 45% of the row.
 */
@Composable
fun ListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    overlineContent: @Composable (() -> Unit)? = null,
    supportingContent: @Composable (() -> Unit)? = null,
    leadingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
    colors: androidx.compose.material3.ListItemColors = androidx.compose.material3.ListItemDefaults.colors(),
    tonalElevation: Dp = androidx.compose.material3.ListItemDefaults.Elevation,
    shadowElevation: Dp = androidx.compose.material3.ListItemDefaults.Elevation,
) {
    if (!(LocalSeslHost.current || LocalOneUiLook.current)) return androidx.compose.material3.ListItem(headlineContent, modifier, overlineContent,
        supportingContent, leadingContent, trailingContent, colors, tonalElevation, shadowElevation)
    val c = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.background(colors.containerColor)) {
        val maxTrailing = maxWidth * 0.45f
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (leadingContent != null) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides c.onSurfaceVariant) { leadingContent() }
                androidx.compose.foundation.layout.Spacer(Modifier.size(16.dp))
            }
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                if (overlineContent != null) androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides c.onSurfaceVariant,
                    LocalTextStyle provides MaterialTheme.typography.labelSmall) { overlineContent() }
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides c.onSurface,
                    LocalTextStyle provides MaterialTheme.typography.bodyLarge) { headlineContent() }
                if (supportingContent != null) androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides c.onSurfaceVariant,
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium) { supportingContent() }
            }
            if (trailingContent != null) {
                androidx.compose.foundation.layout.Spacer(Modifier.size(12.dp))
                Box(Modifier.widthIn(max = maxTrailing)) {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides c.onSurfaceVariant) { trailingContent() }
                }
            }
        }
    }
}

/**
 * Material 3's AlertDialog, or in the One UI screens a dialog with the look of SESL's own (AppCompat) one: a 26dp
 * rounded card, the title on the left, the content, then the buttons side by side in plain bold type with a thin
 * line between them. For dialogs whose content is Compose (fields, lists), which SESL's dialog cannot hold.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    if (!(LocalSeslHost.current || LocalOneUiLook.current)) return androidx.compose.material3.AlertDialog(onDismissRequest, confirmButton, modifier,
        dismissButton, icon, title, text, properties = properties)
    val c = MaterialTheme.colorScheme
    val wideProps = DialogProperties(
        dismissOnBackPress = properties.dismissOnBackPress,
        dismissOnClickOutside = properties.dismissOnClickOutside,
        securePolicy = properties.securePolicy,
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = properties.decorFitsSystemWindows,
    )
    androidx.compose.ui.window.Dialog(onDismissRequest, properties = wideProps) {
        androidx.compose.material3.Surface(
            modifier.padding(horizontal = 24.dp, vertical = 24.dp).widthIn(max = 520.dp).fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp),
            color = c.surfaceContainerHigh, contentColor = c.onSurface,
        ) {
            androidx.compose.foundation.layout.Column(Modifier.padding(top = 24.dp, bottom = 8.dp)) {
                if (title != null) Box(Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp)) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.titleLarge.copy(
                        fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { title() }
                }
                if (text != null) Box(Modifier.weight(1f, fill = false).padding(horizontal = 24.dp)) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyLarge) { text() }
                }
                // SESL's buttons: plain, bold, the colour of the text, side by side
                MaterialTheme(colorScheme = c.copy(primary = c.onSurface), typography = MaterialTheme.typography.copy(
                    labelLarge = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))) {
                    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(52.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (dismissButton != null) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { dismissButton() }
                            Box(Modifier.width(1.dp).height(20.dp).background(c.outlineVariant))
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { confirmButton() }
                    }
                }
            }
        }
    }
}

/** Drop-in Switch: uses SESL's native SwitchCompat under AppCompat One UI hosts, and Material 3 elsewhere. */
@Composable
fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: SwitchColors = SwitchDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
) {
    if (LocalSeslHost.current && onCheckedChange != null && thumbContent == null) {
        SeslSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = modifier)
    } else {
        M3Switch(checked, onCheckedChange, modifier, thumbContent, enabled, colors, interactionSource)
    }
}

/** Drop-in Checkbox: uses SESL's native AppCompatCheckBox under AppCompat One UI hosts, and Material 3 elsewhere. */
@Composable
fun Checkbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: CheckboxColors = CheckboxDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
) {
    if (LocalSeslHost.current) {
        SeslCheckbox(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = modifier)
    } else {
        M3Checkbox(checked, onCheckedChange, modifier, enabled, colors, interactionSource)
    }
}

/** Drop-in RadioButton: uses SESL's native AppCompatRadioButton under AppCompat One UI hosts, and Material 3 elsewhere. */
@Composable
fun RadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: RadioButtonColors = RadioButtonDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
) {
    if (LocalSeslHost.current) {
        SeslRadioButton(selected = selected, onClick = onClick, enabled = enabled, modifier = modifier)
    } else {
        M3RadioButton(selected, onClick, modifier, enabled, colors, interactionSource)
    }
}

/**
 * Drop-in FilterChip styled as a Samsung One UI 8.5 / 9 capsule pill (full CircleShape, no boxy M3 outline,
 * primary fill when selected, subtle surfaceContainerHighest fill when unselected).
 */
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape? = null,
    colors: androidx.compose.material3.SelectableChipColors? = null,
    elevation: androidx.compose.material3.SelectableChipElevation? = androidx.compose.material3.FilterChipDefaults.filterChipElevation(),
    border: BorderStroke? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    val sesl = LocalSeslHost.current || LocalOneUiLook.current
    val c = MaterialTheme.colorScheme
    androidx.compose.material3.FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = shape ?: if (sesl) CircleShape else androidx.compose.material3.FilterChipDefaults.shape,
        colors = colors ?: if (sesl) androidx.compose.material3.FilterChipDefaults.filterChipColors(
            containerColor = c.surfaceContainerHighest,
            labelColor = c.onSurface,
            iconColor = c.onSurfaceVariant,
            selectedContainerColor = c.primary,
            selectedLabelColor = c.onPrimary,
            selectedLeadingIconColor = c.onPrimary,
            selectedTrailingIconColor = c.onPrimary,
        ) else androidx.compose.material3.FilterChipDefaults.filterChipColors(),
        elevation = elevation,
        border = border ?: if (sesl) null else androidx.compose.material3.FilterChipDefaults.filterChipBorder(enabled, selected),
        interactionSource = interactionSource,
    )
}

/**
 * Drop-in CircularProgressIndicator: renders Samsung One UI's native animated 4-dot spinner
 * ([androidx.appcompat.widget.SeslProgressBar]) when running under One UI.
 */
@Composable
fun CircularProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = androidx.compose.material3.ProgressIndicatorDefaults.circularColor,
    strokeWidth: Dp = androidx.compose.material3.ProgressIndicatorDefaults.CircularStrokeWidth,
    trackColor: Color = androidx.compose.material3.ProgressIndicatorDefaults.circularIndeterminateTrackColor,
    strokeCap: androidx.compose.ui.graphics.StrokeCap = androidx.compose.material3.ProgressIndicatorDefaults.CircularIndeterminateStrokeCap,
    gapSize: Dp = androidx.compose.material3.ProgressIndicatorDefaults.CircularIndicatorTrackGapSize,
) {
    if (LocalSeslHost.current || LocalOneUiLook.current) {
        val defaultColor = androidx.compose.material3.ProgressIndicatorDefaults.circularColor
        val customTint = color.takeIf { it != defaultColor && it != MaterialTheme.colorScheme.primary }
        app.aemu.ui.SeslProgressSpinner(modifier = modifier, tint = customTint)
    } else {
        androidx.compose.material3.CircularProgressIndicator(modifier, color, strokeWidth, trackColor, strokeCap, gapSize)
    }
}
