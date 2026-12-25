package com.zsz.studyassistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zsz.studyassistant.MainViewModel

@Composable
internal fun ThemePaletteSettings(vm: MainViewModel) {
    val s = LocalStrings.current
    val secondary = vm.secondaryTheme
    PalettePreview(secondary)
    Spacer(Modifier.height(12.dp))
    Text(s["settings.theme.color"], style = MaterialTheme.typography.titleMedium)
    ColorChoices(s["settings.theme.color"], vm.themeColor, vm.customColor, vm::updateThemeColor, vm::updateCustomColor)
    Spacer(Modifier.height(8.dp))
    SettingsSwitchRow(s["settings.theme.secondary"], s["settings.theme.secondaryHint"], secondary.enabled) {
        vm.updateSecondaryTheme(secondary.copy(enabled = it))
    }
    if (secondary.enabled) {
        ColorChoices(s["settings.theme.secondary"], secondary.color, secondary.customArgb,
            onSelect = { vm.updateSecondaryTheme(secondary.copy(color = it)) },
            onCustom = { vm.updateSecondaryTheme(secondary.copy(color = AppThemeColor.CUSTOM, customArgb = it)) })
        val main = vm.themeColor.swatch(vm.customColor)
        val accent = secondary.color.swatch(secondary.customArgb)
        remember(main, accent) { suggestedSecondary(main, accent) }?.let { choice ->
            TextButton(onClick = { vm.updateSecondaryTheme(secondary.copy(color = choice)) }) {
                ColorDot(choice.swatch, false)
                Spacer(Modifier.width(8.dp))
                Text(s.format("settings.theme.suggestion", "color" to s["theme.color.${choice.id}"]))
            }
        }
    }
}

/** Use the same foreground/background pairs as the actual controls and conversation. */
@Composable
private fun PalettePreview(bubbleTheme: SecondaryTheme) {
    val s = LocalStrings.current
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme, bubbleTheme) {
        conversationColors(scheme, scheme.surface.luminance() < .5f, bubbleTheme)
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        @Composable fun Sample(label: String, fill: Color, ink: Color) {
            Box(Modifier.weight(1f).fillMaxHeight().background(fill, smoothShape(10.dp))
                .padding(horizontal = 4.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(label, color = ink, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
        Sample(s["settings.theme.actions"], scheme.primary, scheme.onPrimary)
        Sample(s["settings.theme.question"], colors.user, colors.text)
        Sample(s["settings.theme.answer"], colors.assistant, colors.text)
    }
}

@Composable
private fun ColorChoices(
    title: String, current: AppThemeColor, customArgb: Int,
    onSelect: (AppThemeColor) -> Unit, onCustom: (Int) -> Unit
) {
    val s = LocalStrings.current
    var picker by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val presets = AppThemeColor.presets
            val perRow = if (maxWidth >= 48.dp * presets.size) presets.size else 4
            Column {
                for (row in presets.chunked(perRow)) {
                    Row(Modifier.fillMaxWidth()) {
                        for (color in row) {
                            val label = s["theme.color.${color.id}"]
                            Box(Modifier.weight(1f).height(48.dp).selectable(
                                selected = current == color, role = Role.RadioButton, onClick = { onSelect(color) }
                            ).semantics { contentDescription = "$title · $label" }, contentAlignment = Alignment.Center) {
                                ColorDot(color.swatch, current == color)
                            }
                        }
                    }
                }
            }
        }
        val custom = current == AppThemeColor.CUSTOM
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
            selected = custom, role = Role.RadioButton, onClick = { picker = true }
        ).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            ColorDot(Color(customArgb), custom)
            Text(s["settings.theme.custom"], Modifier.weight(1f).padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium)
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (picker) ThemeColorPickerDialog(
        title = "$title · ${s["settings.theme.custom"]}", initial = customArgb,
        onDismiss = { picker = false }, onConfirm = { onCustom(it); picker = false }
    )
}

@Composable
private fun ColorDot(color: Color, selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(36.dp)
        .then(if (selected) Modifier.border(2.dp, scheme.onSurface, CircleShape) else Modifier)
        .padding(4.dp).background(color, CircleShape).border(1.dp, scheme.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(10.dp).background(contrastForeground(color), CircleShape))
    }
}
