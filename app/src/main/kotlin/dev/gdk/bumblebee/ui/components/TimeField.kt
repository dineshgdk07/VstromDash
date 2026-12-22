package dev.gdk.bumblebee.ui.components

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.OnBlock
import dev.gdk.bumblebee.ui.theme.ShapeLg
import dev.gdk.bumblebee.ui.theme.ShapeSm
import dev.gdk.bumblebee.ui.theme.Stroke
import dev.gdk.bumblebee.ui.theme.Surface
import dev.gdk.bumblebee.ui.theme.SurfaceSunken
import dev.gdk.bumblebee.ui.theme.TextPrimary
import dev.gdk.bumblebee.ui.theme.TextSecondary
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Read-only time field that opens a Forge-themed clock picker; the partner of [DateField]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeField(
    label: String,
    value: LocalTime,
    onValueChange: (LocalTime) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val formatter = remember(is24Hour) { DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a") }

    Column(modifier) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = TextSecondary,
        )
        Box(
            modifier = Modifier
                .padding(top = 8.dp)
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .background(SurfaceSunken, ShapeSm)
                .border(1.dp, Stroke, ShapeSm)
                .clickable { open = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = value.format(formatter),
                style = MaterialTheme.typography.bodyLarge,
                color = TextPrimary,
            )
        }
    }

    if (open) {
        val state = rememberTimePickerState(
            initialHour = value.hour,
            initialMinute = value.minute,
            is24Hour = is24Hour,
        )
        val colors = TimePickerDefaults.colors(
            clockDialColor = SurfaceSunken,
            clockDialSelectedContentColor = OnBlock,
            clockDialUnselectedContentColor = TextPrimary,
            selectorColor = Lime,
            containerColor = Surface,
            periodSelectorBorderColor = Stroke,
            periodSelectorSelectedContainerColor = Lime,
            periodSelectorUnselectedContainerColor = SurfaceSunken,
            periodSelectorSelectedContentColor = OnBlock,
            periodSelectorUnselectedContentColor = TextSecondary,
            timeSelectorSelectedContainerColor = Lime,
            timeSelectorUnselectedContainerColor = SurfaceSunken,
            timeSelectorSelectedContentColor = OnBlock,
            timeSelectorUnselectedContentColor = TextPrimary,
        )
        Dialog(onDismissRequest = { open = false }) {
            Column(
                Modifier
                    .background(Surface, ShapeLg)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = label.uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                )
                TimePicker(state = state, colors = colors)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TimeDialogAction(label = "Cancel", color = TextSecondary, onClick = { open = false })
                    TimeDialogAction(
                        label = "Set",
                        color = Lime,
                        onClick = {
                            onValueChange(LocalTime.of(state.hour, state.minute))
                            open = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeDialogAction(
    label: String,
    color: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = color,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}
