package com.example.ui.theme

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.ui.unit.dp

/**
 * Central visual scales for the Daleel Al-Arqam Compose UI.
 * Migrate screen-level literals to these values in the shared-components and screen phases.
 */
object DaleelSpacing {
    val none = 0.dp
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 40.dp
    val xxxl = 48.dp
    val section = 56.dp
    val page = 64.dp
}

object DaleelCorners {
    val extraSmall = 4.dp
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val extraLarge = 24.dp
}

object DaleelElevation {
    val flat = 0.dp
    val subtle = 1.dp
    val raised = 3.dp
    val overlay = 6.dp
}

object DaleelControlSize {
    val minimumTouchTarget = 48.dp
    val iconButton = 48.dp
    val button = 48.dp
    val prominentButton = 56.dp
    val textField = 56.dp
    val standardIcon = 20.dp
    val largeIcon = 24.dp
}

object DaleelMotion {
    const val immediateFeedbackMillis = 150
    const val standardMillis = 200
    const val emphasizedMillis = 250
    const val navigationMillis = 300

    val standardEasing: Easing = FastOutSlowInEasing
    val decelerateEasing: Easing = LinearOutSlowInEasing
    val accelerateEasing: Easing = FastOutLinearInEasing
}
