package dev.gdk.bumblebee.ui.sharecard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import dev.gdk.bumblebee.ride.PlotPoint
import java.util.Locale

/**
 * The all-time map as a share card. [tracks] are already trimmed of their first and last
 * 500 m and placed in one unit square (TrackPlot.forShare), so home is never on the card.
 * No map tiles are drawn: the lines alone are the picture.
 */
data class TerritoryCard(
    val tracks: List<List<PlotPoint>>,
    /** Label and value pairs under the map, at most four. */
    val stats: List<Pair<String, String>>,
)

/** A 4:5 poster: every road ridden as one glowing web, with the territory numbers under it. */
object TerritoryPainter {
    private const val W = 1080
    private const val H = 1350
    private const val ACCENT = 0xFFFAC816.toInt()
    private const val BASE = 0xFF0B0B0E.toInt()
    private const val MUTED = 0xFF9C9A92.toInt()

    fun paint(context: Context, card: TerritoryCard): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val fonts = ShareText.fonts(context)
        c.drawColor(BASE)
        // A square box, since the tracks sit in a unit square.
        val side = 820f
        val map = RectF((W - side) / 2f, 210f, (W + side) / 2f, 210f + side)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), Paint().apply {
            shader = RadialGradient(map.centerX(), map.centerY(), 760f, intArrayOf(0xFF2A2208.toInt(), BASE), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        })
        ShareTextures.grain(c, RectF(0f, 0f, W.toFloat(), H.toFloat()), 0.35f)

        val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; color = MUTED; typeface = fonts.body; letterSpacing = 0.3f }
        center(c, "MY TERRITORY", 110f, label)
        val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 64f; color = ACCENT; typeface = fonts.display }
        center(c, "EVERY ROAD I'VE RIDDEN", 175f, title)

        routes(c, map, card.tracks)

        val key = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; color = MUTED; typeface = fonts.body; letterSpacing = 0.2f }
        val value = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 46f; color = Color.WHITE; typeface = fonts.display }
        val cells = card.stats.take(4)
        val colW = (W - 160f) / 2f
        val top = map.bottom + 50f
        cells.forEachIndexed { i, (k, v) ->
            val x = 80f + (i % 2) * colW
            val rowY = top + (i / 2) * 100f
            c.drawText(k.uppercase(Locale.ENGLISH), x, rowY, key)
            c.drawText(ShareText.fit(value, v, colW - 30f, 28f), x, rowY + 50f, value)
        }
        val mark = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 34f; color = ACCENT; typeface = fonts.display; letterSpacing = 0.08f }
        center(c, "BUMBLEBEE", H - 40f, mark)
        return bmp
    }

    private fun routes(c: Canvas, box: RectF, tracks: List<List<PlotPoint>>) {
        val paths = tracks.filter { it.size >= 2 }.map { track ->
            Path().apply {
                track.forEachIndexed { i, p ->
                    val x = box.left + p.x * box.width()
                    val y = box.top + p.y * box.height()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
        }
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 14f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(46, 250, 200, 22)
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = ACCENT
        }
        paths.forEach { c.drawPath(it, glow) }
        paths.forEach { c.drawPath(it, line) }
    }

    private fun center(c: Canvas, s: String, y: Float, p: TextPaint) {
        val w = p.measureText(s) - p.letterSpacing * p.textSize
        c.drawText(s, W / 2f - w / 2f, y, p)
    }
}
