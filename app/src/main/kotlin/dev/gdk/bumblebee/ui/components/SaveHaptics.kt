package dev.gdk.bumblebee.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/**
 * Plays one haptic each time [status] changes to a save or a refusal. The value already
 * showing when the screen opens is skipped, so coming back to a screen never buzzes.
 */
@Composable
fun StatusHaptics(status: String?) {
    val haptic = LocalHapticFeedback.current
    val current = rememberUpdatedState(status)
    LaunchedEffect(Unit) {
        snapshotFlow { current.value }
            .distinctUntilChanged()
            .drop(1)
            .collect { value ->
                when (statusFeel(value)) {
                    StatusFeel.Confirm -> haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    StatusFeel.Reject -> haptic.performHapticFeedback(HapticFeedbackType.Reject)
                    StatusFeel.None -> Unit
                }
            }
    }
}
