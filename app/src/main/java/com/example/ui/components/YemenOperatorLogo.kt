package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.normalization.YemenOperator

/**
 * Crisp, density-independent operator wordmarks.
 *
 * The former bundled JPEGs were only 24–144 px wide and blurred when rendered
 * on modern high-density displays. Until approved source vector artwork is
 * available for every carrier, render clear native text marks instead of
 * enlarging low-resolution bitmaps.
 */
@Composable
fun YemenOperatorLogo(
    operator: YemenOperator,
    modifier: Modifier = Modifier
) {
    val (mark, brandColor, markSize) = when (operator) {
        YemenOperator.Y_TELECOM -> Triple("Y", Color(0xFF0879B9), 15.sp)
        YemenOperator.SABAFON -> Triple("سبأفون", Color(0xFF155A9A), 10.sp)
        YemenOperator.YOU -> Triple("YOU", Color(0xFF171717), 14.sp)
        YemenOperator.YEMEN_MOBILE -> Triple("YM", Color(0xFFB52B42), 14.sp)
        YemenOperator.PUBLIC_TELECOM_FIXED -> Triple("YT", Color(0xFF1766A5), 14.sp)
        YemenOperator.THURAYA -> Triple("THURAYA", Color(0xFF234B80), 8.sp)
        YemenOperator.TELEYEMEN_4G -> Triple("4G", Color(0xFF18845A), 14.sp)
        YemenOperator.UNKNOWN -> Triple("—", MaterialTheme.colorScheme.onSurfaceVariant, 12.sp)
    }

    Surface(
        modifier = modifier
            .size(width = 58.dp, height = 42.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = operator.arabicName
            },
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        contentColor = brandColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = mark,
                color = brandColor,
                fontWeight = FontWeight.Black,
                fontSize = markSize,
                maxLines = 1,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}
