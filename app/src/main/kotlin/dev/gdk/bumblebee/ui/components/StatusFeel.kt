package dev.gdk.bumblebee.ui.components

/** What a status line means for the hand: a firm confirm, a short reject, or nothing. */
internal enum class StatusFeel { Confirm, Reject, None }

/** Pure so it can be tested: saves read as Saved, Logged, Updated or "… saved."; refusals start with Need. */
internal fun statusFeel(status: String?): StatusFeel {
    val s = status?.trim().orEmpty()
    if (s.isEmpty()) return StatusFeel.None
    val confirm = listOf("Saved", "Logged", "Updated", "Plan saved", "Deleted", "Removed")
    val reject = listOf("Need ", "A plan needs", "That date and time is still to come", "Add at least one")
    return when {
        reject.any { s.startsWith(it) } -> StatusFeel.Reject
        confirm.any { s.startsWith(it) } || s.contains(" saved.") -> StatusFeel.Confirm
        else -> StatusFeel.None
    }
}
