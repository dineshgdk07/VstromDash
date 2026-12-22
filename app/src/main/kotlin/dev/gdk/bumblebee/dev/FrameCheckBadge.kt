package dev.gdk.bumblebee.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.gdk.bumblebee.ui.theme.Danger
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.ShapePill
import dev.gdk.bumblebee.ui.theme.Warning
import java.util.Locale

/** The frame counter's reading over the app, while it's on. Tap to start counting again. */
@Composable
fun FrameCheckBadge(modifier: Modifier = Modifier) {
    val stats by FrameCheck.stats.collectAsState()
    val tone = when {
        stats.frames < 30 -> Color.White
        stats.slowPercent < 2f -> Lime
        stats.slowPercent < 5f -> Warning
        else -> Danger
    }
    Text(
        String.format(
            Locale.US,
            "%.1f%% slow · worst %d ms · %,d frames",
            stats.slowPercent,
            stats.worstMs,
            stats.frames,
        ),
        style = MaterialTheme.typography.labelSmall,
        color = tone,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.72f), ShapePill)
            .clickable { FrameCheck.reset() }
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
