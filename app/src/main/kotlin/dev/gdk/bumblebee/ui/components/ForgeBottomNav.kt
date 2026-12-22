package dev.gdk.bumblebee.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gdk.bumblebee.ui.theme.Canvas
import dev.gdk.bumblebee.ui.theme.Danger
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.ShapePill
import dev.gdk.bumblebee.ui.theme.TextPrimary
import dev.gdk.bumblebee.ui.theme.TextSecondary

sealed interface ForgeNavBadge {
    data object None : ForgeNavBadge
    data object Dot : ForgeNavBadge
    data class Count(val value: Int) : ForgeNavBadge
}

data class ForgeNavItem(
    val icon: ImageVector,
    val label: String,
    val selected: Boolean = false,
    val badge: ForgeNavBadge = ForgeNavBadge.None,
)

/** Five-slot bottom navigation (§4.15). Ref: `home.jpeg`. */
@Composable
fun ForgeBottomNav(
    items: List<ForgeNavItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // A lime frame behind the selected tab slides to the next one on a firm spring, with a light
    // tick; drawn behind the row, so the slide never re-lays out the bar.
    val selected = items.indexOfFirst { it.selected }
    val moving = motionAnimationsEnabled()
    val slot = remember { Animatable(selected.coerceAtLeast(0).toFloat()) }
    LaunchedEffect(selected, moving) {
        if (selected < 0) return@LaunchedEffect
        if (moving) slot.animateTo(selected.toFloat(), MotionSpecs.slide()) else slot.snapTo(selected.toFloat())
    }
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(72.dp)
            .background(Canvas)
            .drawBehind {
                if (selected < 0 || items.isEmpty()) return@drawBehind
                val w = size.width / items.size
                val inset = 6.dp.toPx()
                val corner = CornerRadius(14.dp.toPx())
                val topLeft = Offset(slot.value * w + inset, inset)
                val box = Size(w - inset * 2, size.height - inset * 2)
                drawRoundRect(Lime.copy(alpha = 0.10f), topLeft, box, corner)
                drawRoundRect(Lime.copy(alpha = 0.55f), topLeft, box, corner, style = Stroke(1.dp.toPx()))
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, item ->
            ForgeBottomNavSlot(
                item = item,
                onClick = {
                    if (!item.selected) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    onItemClick(index)
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ForgeBottomNavSlot(
    item: ForgeNavItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (item.selected) Lime else TextSecondary
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                item.icon,
                contentDescription = item.label,
                tint = tint,
                modifier = Modifier.size(26.dp),
            )
            when (val badge = item.badge) {
                ForgeNavBadge.None -> Unit
                ForgeNavBadge.Dot -> {
                    Box(
                        Modifier
                            .offset(x = 4.dp, y = (-2).dp)
                            .size(8.dp)
                            .background(Danger, CircleShape),
                    )
                }
                is ForgeNavBadge.Count -> {
                    Text(
                        text = badge.value.coerceAtMost(99).toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextPrimary,
                        modifier = Modifier
                            .offset(x = 10.dp, y = (-6).dp)
                            .background(Danger, ShapePill)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Text(
            text = item.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
