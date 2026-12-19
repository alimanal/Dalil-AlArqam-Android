package com.example.ui.theme

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.ui.unit.dp

/** Centralized design scales for spacing, corners, elevation, controls, and motion. */
object DaleelSpacing {
    val none = 0.dp
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 40.dp
    val huge = 48.dp

}

object DaleelCorners {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp

}

object DaleelElevation {
    val flat = 0.dp
    val low = 1.dp
    val medium = 3.dp
    val high = 6.dp

}

object DaleelControlSize {
    val button = 48.dp
    val buttonLarge = 56.dp
    val input = 56.dp
    val touchTarget = 48.dp
    val iconButton = 48.dp
    val standardIcon = 20.dp
    val largeIcon = 24.dp

}

object DaleelMotion {
    const val fast = 150
    const val medium = 250
    const val slow = 300


    val standardEasing: Easing = FastOutSlowInEasing
    val decelerateEasing: Easing = LinearOutSlowInEasing
    val accelerateEasing: Easing = FastOutLinearInEasing
}
