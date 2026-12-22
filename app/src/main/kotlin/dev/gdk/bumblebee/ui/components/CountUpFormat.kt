package dev.gdk.bumblebee.ui.components

import kotlin.math.roundToLong

/**
 * Text for a count-up frame: the number in [target] scaled by [fraction], written into the same
 * pattern, so "20,644 km" passes through "8,950 km" and "₹4.43" through "₹2.10". Leading zeros
 * and the separators before them are dropped, except the one before a decimal point.
 */
object CountUpFormat {
    /** One plain number, maybe with a unit or currency around it: not a time, date or "1h 02m". */
    fun countable(text: String): Boolean {
        val first = text.indexOfFirst { it.isDigit() }
        if (first < 0) return false
        val mid = text.substring(first, text.indexOfLast { it.isDigit() } + 1)
        return mid.all { it.isDigit() || it == ',' || it == '.' || it == '\u00A0' } && mid.count { it == '.' } <= 1
    }

    fun at(target: String, fraction: Float): String {
        val digits = target.filter { it.isDigit() }
        if (fraction >= 1f || !countable(target) || digits.length > 17) return target
        val whole = digits.toLong()
        val now = (whole * fraction.coerceIn(0f, 1f).toDouble()).roundToLong()
        val fill = now.toString().padStart(digits.length, '0')
        var next = 0
        val out = StringBuilder(target.length)
        for (c in target) {
            if (c.isDigit()) out.append(fill[next++]) else out.append(c)
        }
        return trimLeadingZeros(out.toString())
    }

    private fun isSeparator(c: Char) = c == ',' || c == ' ' || c == '\u00A0'

    private fun trimLeadingZeros(s: String): String {
        val start = s.indexOfFirst { it.isDigit() }
        if (start < 0) return s
        var end = start
        while (end < s.length) {
            val c = s[end]
            if (isSeparator(c)) {
                end++
                continue
            }
            if (c != '0') break
            // A zero stays when it is the last digit before a decimal point or the end of the number.
            val after = s.substring(end + 1).firstOrNull { !isSeparator(it) }
            if (after == null || !after.isDigit()) break
            end++
        }
        return s.substring(0, start) + s.substring(end)
    }
}
