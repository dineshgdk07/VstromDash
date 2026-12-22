package dev.gdk.bumblebee.ui.cockpit.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gdk.bumblebee.R
import dev.gdk.bumblebee.ble.ConnectionState
import dev.gdk.bumblebee.ui.cockpit.ReadinessScore
import dev.gdk.bumblebee.ui.components.ConnectingScan
import dev.gdk.bumblebee.ui.components.LinkStartUp
import dev.gdk.bumblebee.ui.components.lightPass
import dev.gdk.bumblebee.ui.components.rememberLinkStartUp
import dev.gdk.bumblebee.ui.theme.BlockYellow
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.OnBlock
import dev.gdk.bumblebee.ui.theme.ShapeLg
import dev.gdk.bumblebee.ui.theme.ShapePill
import dev.gdk.bumblebee.ui.theme.Surface
import dev.gdk.bumblebee.ui.theme.TextPrimary

/** Yellow band holds name, connection and bike art side by side; the verdict sits in a short strip under it. */
@Composable
fun BikeHeroCard(
    model: String,
    connection: ConnectionState,
    verdict: String,
    score: ReadinessScore,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val startUp = rememberLinkStartUp(connection)
    Column(
        modifier
            .fillMaxWidth()
            .clip(ShapeLg)
            .background(Surface)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onOpen,
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(136.dp)
                .background(BlockYellow)
                .lightPass { startUp.lightPass },
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = model,
                    style = MaterialTheme.typography.titleMedium,
                    color = OnBlock,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                ConnectionChip(connection, startUp)
            }
            Image(
                painter = painterResource(dev.gdk.bumblebee.bike.CurrentBike.variant.image),
                contentDescription = model,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .weight(1.25f)
                    .fillMaxHeight(),
            )
        }
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = verdict,
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
                    .graphicsLayer {
                        alpha = startUp.verdictAlpha
                        translationY = (1f - startUp.verdictAlpha) * 8.dp.toPx()
                    },
            )
            ReadinessRadial(score = score, compact = true, sweepScale = { startUp.ringScale })
        }
    }
}

/** On the yellow band: a dark filled pill when connected, a dark outline otherwise. */
@Composable
private fun ConnectionChip(connection: ConnectionState, startUp: LinkStartUp, modifier: Modifier = Modifier) {
    val ready = connection is ConnectionState.Ready
    val connecting = connection == ConnectionState.Connecting || connection == ConnectionState.Discovering
    val label = when {
        ready -> "Connected"
        connecting -> "Connecting"
        else -> "Not connected"
    }
    Row(
        modifier
            .graphicsLayer {
                rotationX = startUp.chipFlip
                cameraDistance = 12f * density
            }
            .then(if (ready) Modifier.background(OnBlock, ShapePill) else Modifier.border(1.dp, OnBlock, ShapePill))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (connecting) ConnectingScan(ink = OnBlock)
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = if (ready) Lime else OnBlock,
            maxLines = 1,
        )
    }
}
