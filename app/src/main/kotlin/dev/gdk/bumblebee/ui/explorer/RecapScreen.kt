package dev.gdk.bumblebee.ui.explorer

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.Spacer
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.ride.GpsFix
import dev.gdk.bumblebee.ride.ShareCardModel
import dev.gdk.bumblebee.ride.TrackPlot
import dev.gdk.bumblebee.ui.components.ChunkyButton
import dev.gdk.bumblebee.ui.components.ChunkyIconButton
import dev.gdk.bumblebee.ui.components.ChunkyStyle
import dev.gdk.bumblebee.ui.components.EmptyState
import dev.gdk.bumblebee.ui.components.LiveNumber
import dev.gdk.bumblebee.ui.components.MotionSpecs
import dev.gdk.bumblebee.ui.components.rememberPlayOnce
import dev.gdk.bumblebee.ui.components.routeDrawOn
import dev.gdk.bumblebee.ui.components.meterFill
import dev.gdk.bumblebee.ui.components.rememberMeter
import dev.gdk.bumblebee.ui.ride.formatClock
import dev.gdk.bumblebee.ui.ride.formatKm
import dev.gdk.bumblebee.ui.sharecard.ShareCardGallery
import dev.gdk.bumblebee.ui.sharecard.ShareCardPainter
import dev.gdk.bumblebee.ui.theme.BumblebeeTheme
import dev.gdk.bumblebee.ui.theme.Canvas
import dev.gdk.bumblebee.ui.theme.NumberLarge
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.Surface as CardSurface
import dev.gdk.bumblebee.ui.theme.ShapeLg
import dev.gdk.bumblebee.ui.theme.TextPrimary
import dev.gdk.bumblebee.ui.theme.TextSecondary
import dev.gdk.bumblebee.ui.theme.Stroke as StrokeColor
import dev.gdk.bumblebee.ui.theme.ShapePill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import kotlinx.coroutines.flow.drop

@Composable
fun RecapScreen(period: RecapPeriod, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as DashApp
    val model: RecapViewModel = viewModel(
        key = "recap-${period.id}",
        factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return RecapViewModel(app, period) as T
            }
        },
    )
    val state by model.ui.collectAsStateWithLifecycle()
    RecapBody(state = state, onBack = onBack)
}

@Composable
private fun RecapBody(state: RecapUi, onBack: () -> Unit) {
    // Bumped by the Share button; the pager answers by moving to the share card.
    var shareNonce by remember { mutableIntStateOf(0) }
    val canShare = state.loaded && state.pages.lastOrNull() is RecapPage.Share
    Column(
        Modifier
            .fillMaxSize()
            .padding(top = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChunkyIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack,
                contentDescription = "Back",
            )
            Spacer(Modifier.weight(1f))
            if (canShare) {
                ChunkyIconButton(
                    icon = Icons.Rounded.Share,
                    onClick = { shareNonce++ },
                    contentDescription = "Share ${state.period.label} recap",
                )
            }
        }
        when {
            !state.loaded -> Unit
            state.pages.isEmpty() -> EmptyState(
                headline = "NO RIDES IN ${state.period.label.uppercase()}",
                subtitle = "The road's not going to ride itself.",
                primaryLabel = "Back",
                onPrimary = onBack,
            )
            else -> RecapPager(state, shareNonce)
        }
    }
}

@Composable
private fun ColumnScope.RecapPager(state: RecapUi, shareNonce: Int) {
    val pagerState = rememberPagerState { state.pages.size }
    LaunchedEffect(shareNonce) {
        if (shareNonce > 0) pagerState.animateScrollToPage(state.pages.lastIndex)
    }
    // A light tick as each page settles, and a firmer one on the closing card.
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.drop(1).collect { page ->
            haptic.performHapticFeedback(
                if (page == state.pages.lastIndex) HapticFeedbackType.Confirm else HapticFeedbackType.SegmentTick,
            )
        }
    }
    RecapProgress(count = state.pages.size, current = pagerState.settledPage)
    VerticalPager(
        state = pagerState,
        modifier = Modifier.weight(1f).padding(top = 12.dp),
        pageSpacing = 12.dp,
    ) { index ->
        val page = state.pages[index]
        // A page's entrance waits until it has settled, not while it is half swiped in.
        val active = pagerState.settledPage == index
        if (page is RecapPage.Share) {
            SharePage(state.period, state.card, active)
        } else {
            FactPage(
                fact = factFor(page),
                label = state.period.label,
                position = "${index + 1} / ${state.pages.size}",
                more = index < state.pages.lastIndex,
                active = active,
            )
        }
    }
}

/** Thin segments over the pages, lit up to the one showing, like a story. */
@Composable
private fun RecapProgress(count: Int, current: Int) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(count) { i ->
            val lit by rememberMeter(if (i <= current) 1f else 0f)
            Box(
                Modifier
                    .weight(1f)
                    .height(3.dp)
                    .background(StrokeColor, ShapePill)
                    .meterFill(Lime) { lit },
            )
        }
    }
}

/** One recap fact: an Anton title, one big number, and a few short lines under it. */
private data class RecapFact(
    val title: String,
    val number: String,
    val unit: String? = null,
    val lines: List<String> = emptyList(),
    val track: List<GpsFix> = emptyList(),
)

private fun factFor(page: RecapPage): RecapFact = when (page) {
    is RecapPage.Km -> RecapFact("Kilometres", kmText(page.km), "km", listOf(page.comparison))
    is RecapPage.Rides -> RecapFact(
        "Rides",
        page.count.toString(),
        lines = listOfNotNull(page.movingSec.takeIf { it > 0 }?.let { "${formatClock(it)} moving" }),
    )
    is RecapPage.Longest -> RecapFact(
        "Longest ride",
        formatKm(page.km),
        lines = listOfNotNull(page.label, page.movingSec.takeIf { it > 0 }?.let { "${formatClock(it)} moving" }),
        track = page.track,
    )
    is RecapPage.TopSpeed -> RecapFact("Top speed", page.kmh.toString(), "km/h")
    is RecapPage.BusiestMonth -> RecapFact("Busiest month", kmText(page.km), "km", listOf(page.label))
    is RecapPage.Repeat -> RecapFact(
        "Repeat route",
        page.runs.toString(),
        "runs",
        listOfNotNull(
            page.medianKm?.let { "Median ${"%.1f".format(it)} km" },
            page.litresEst?.let { "est. ${"%.1f".format(it)} L" },
        ),
    )
    is RecapPage.Fuel -> {
        val spend = page.rupees?.let { "₹${"%.0f".format(it)}" + if (page.spendPartial) " logged, partial" else " logged" }
        if (page.litres != null) {
            RecapFact(
                "Fuel",
                "%.0f".format(page.litres),
                if (page.litresPartial) "L est., partial" else "L est.",
                listOfNotNull(spend),
            )
        } else {
            RecapFact(
                "Fuel spend",
                "₹${"%.0f".format(page.rupees ?: 0.0)}",
                lines = listOf(if (page.spendPartial) "Rupees logged, partial" else "Rupees logged"),
            )
        }
    }
    RecapPage.Share -> RecapFact("", "")
}

@Composable
private fun FactPage(fact: RecapFact, label: String, position: String, more: Boolean, active: Boolean) {
    // The same dark card and accent as the Cockpit: accent title, light figures. The first time a
    // page settles, its card wipes up from the bottom and the words fade in behind it.
    val wipe by rememberPlayOnce(key = fact.title, durationMs = 520, ready = active)
    Column(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val h = size.height * wipe
                val r = 20.dp.toPx()
                drawRoundRect(CardSurface, Offset(0f, size.height - h), Size(size.width, h), CornerRadius(r, r))
            }
            .graphicsLayer { alpha = ((wipe - 0.35f) / 0.65f).coerceIn(0f, 1f) }
            .padding(24.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        Text(fact.title.uppercase(), style = MaterialTheme.typography.headlineMedium, color = Lime)
        Spacer(Modifier.weight(1f))
        LiveNumber(fact.number, style = giantNumber(fact.number), color = TextPrimary, start = active)
        fact.unit?.let { Text(it, style = MaterialTheme.typography.titleLarge, color = TextSecondary) }
        fact.lines.forEachIndexed { i, line ->
            Text(
                line,
                style = MaterialTheme.typography.bodyLarge,
                color = TextPrimary,
                modifier = Modifier.padding(top = if (i == 0) 16.dp else 4.dp),
            )
        }
        if (fact.track.size >= 2) TrackSketch(fact.track, active)
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (more) {
                Text("Swipe up", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            }
            Spacer(Modifier.weight(1f))
            Text(position, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        }
    }
}

/** Biggest size that keeps the number on one line across a phone-width card. */
private fun giantNumber(text: String): TextStyle {
    val size = when {
        text.length <= 3 -> 136
        text.length <= 5 -> 112
        text.length <= 7 -> 84
        else -> 64
    }
    return NumberLarge.copy(fontSize = size.sp, lineHeight = (size * 1.05f).sp)
}

@Composable
private fun TrackSketch(track: List<GpsFix>, active: Boolean) {
    val points = remember(track) { TrackPlot.normalize(track) }
    if (points.size < 2) return
    val drawn by rememberPlayOnce(key = track.size to track.firstOrNull()?.ts, durationMs = MotionSpecs.DRAW_ON_MS, ready = active)
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(160.dp)
            .padding(top = 8.dp)
            .routeDrawOn(color = Lime, width = 3.dp, progress = { drawn }, head = TextPrimary) { size ->
                Path().apply {
                    points.forEachIndexed { index, point ->
                        val x = point.x * size.width
                        val y = point.y * size.height
                        if (index == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
            },
    )
}

@Composable
private fun SharePage(period: RecapPeriod, card: ShareCardModel?, active: Boolean) {
    // The closing card lands like a stamp: a touch large, settling into place.
    val stamp by rememberPlayOnce(key = "stamp", durationMs = 360, ready = active)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bitmap by produceState<Bitmap?>(null, card) {
        val model = card ?: return@produceState
        value = withContext(Dispatchers.Default) {
            ShareCardPainter.paint(context, model, photo = null, tiles = null)
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image == null) {
                Text("Drawing…", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            } else {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = "${period.label} recap card",
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        val k = 1.08f - 0.08f * stamp
                        scaleX = k
                        scaleY = k
                    },
                    contentScale = ContentScale.Fit,
                )
            }
        }
        ChunkyButton(
            text = "Share",
            onClick = {
                val image = bitmap
                val sentence = card?.sentence.orEmpty()
                if (image == null) {
                    shareRecapText(context, sentence)
                } else {
                    val file = ShareCardPainter.writePng(context, image, period.id)
                    shareRecapImage(context, file, sentence)
                }
            },
            style = ChunkyStyle.Lime,
        )
        ChunkyButton(
            text = "Save to gallery",
            onClick = {
                val image = bitmap ?: return@ChunkyButton
                scope.launch {
                    withContext(Dispatchers.IO) {
                        ShareCardGallery.savePng(context, image, "bumblebee-${period.id}-recap.png")
                    }
                }
            },
            style = ChunkyStyle.Outline,
        )
    }
}

private fun shareRecapText(context: Context, sentence: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Bumblebee recap")
        putExtra(Intent.EXTRA_TEXT, sentence)
    }
    context.startActivity(Intent.createChooser(send, "Share recap"))
}

private fun shareRecapImage(context: Context, file: java.io.File, sentence: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_SUBJECT, "Bumblebee recap")
        putExtra(Intent.EXTRA_TEXT, sentence)
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri("recap-card.png", uri)
    }
    context.startActivity(Intent.createChooser(send, "Share recap"))
}

@Preview
@Composable
private fun RecapPreview() {
    BumblebeeTheme {
        Column(Modifier.background(Canvas)) {
            RecapBody(
                state = RecapUi(
                    period = RecapPeriod.Year(2026),
                    loaded = true,
                    pages = listOf(
                        RecapPage.Km(4_400.0, "That's Chennai → Delhi ×2.0"),
                        RecapPage.Rides(40, 86_400),
                        RecapPage.TopSpeed(117),
                    ),
                ),
                onBack = {},
            )
        }
    }
}
