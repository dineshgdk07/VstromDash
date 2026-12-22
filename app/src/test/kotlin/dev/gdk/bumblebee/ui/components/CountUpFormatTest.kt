package dev.gdk.bumblebee.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CountUpFormatTest {
    @Test
    fun endsOnTheExactText() {
        assertEquals("20,644 km", CountUpFormat.at("20,644 km", 1f))
        assertEquals("₹4.43", CountUpFormat.at("₹4.43", 1f))
    }

    @Test
    fun startsAtZeroInTheSamePattern() {
        assertEquals("0 km", CountUpFormat.at("20,644 km", 0f))
        assertEquals("₹0.00", CountUpFormat.at("₹4.43", 0f))
        assertEquals("0.0 km", CountUpFormat.at("32.4 km", 0f))
    }

    @Test
    fun keepsGroupingWhileCounting() {
        assertEquals("10,322 km", CountUpFormat.at("20,644 km", 0.5f))
        assertEquals("16.2 km", CountUpFormat.at("32.4 km", 0.5f))
        assertEquals("₹2.22", CountUpFormat.at("₹4.43", 0.5f))
        // Indian grouping stays as the target wrote it.
        assertEquals("50,000", CountUpFormat.at("1,00,000", 0.5f))
        assertEquals("5", CountUpFormat.at("1,00,000", 0.00005f))
    }

    @Test
    fun leavesTimesAndMixedTextAlone() {
        assertFalse(CountUpFormat.countable("1h 02m"))
        assertFalse(CountUpFormat.countable("12:34"))
        assertFalse(CountUpFormat.countable("—"))
        assertTrue(CountUpFormat.countable("Top 78 km/h"))
        assertEquals("1h 02m", CountUpFormat.at("1h 02m", 0.3f))
    }
}
