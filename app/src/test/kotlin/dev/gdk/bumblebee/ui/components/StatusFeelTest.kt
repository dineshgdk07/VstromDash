package dev.gdk.bumblebee.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusFeelTest {
    @Test
    fun savesConfirm() {
        assertEquals(StatusFeel.Confirm, statusFeel("Logged fill at 12400 km."))
        assertEquals(StatusFeel.Confirm, statusFeel("Updated fill at 12400 km."))
        assertEquals(StatusFeel.Confirm, statusFeel("Plan saved."))
        assertEquals(StatusFeel.Confirm, statusFeel("Saved Insurance."))
        assertEquals(StatusFeel.Confirm, statusFeel("Rider name saved."))
    }

    @Test
    fun refusalsReject() {
        assertEquals(StatusFeel.Reject, statusFeel("Need an odometer km."))
        assertEquals(StatusFeel.Reject, statusFeel("A plan needs km, days, or a due date."))
        assertEquals(StatusFeel.Reject, statusFeel("Add at least one emergency number first."))
    }

    @Test
    fun everythingElseIsQuiet() {
        assertEquals(StatusFeel.None, statusFeel(null))
        assertEquals(StatusFeel.None, statusFeel(""))
        assertEquals(StatusFeel.None, statusFeel("Scanning…"))
        assertEquals(StatusFeel.None, statusFeel("Connecting AA:BB"))
    }
}
