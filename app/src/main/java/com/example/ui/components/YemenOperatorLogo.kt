package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.normalization.YemenOperator

/**
 * Uses locally bundled official partner artwork when the build pipeline has
 * fetched it. Falls back to a compact text mark for local/offline source builds.
 */
@Composable
fun YemenOperatorLogo(
    operator: YemenOperator,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val drawableId = context.resources.getIdentifier(
        operator.logoAssetKey,
        "drawable",
        context.packageName
    )
    Surface(
        modifier = modifier.size(34.dp),
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        if (drawableId != 0) {
            Image(
                painter = painterResource(drawableId),
                contentDescription = operator.arabicName,
                modifier = Modifier.size(34.dp),
                contentScale = ContentScale.Fit
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text(
                text = when (operator) {
                    YemenOperator.Y_TELECOM -> "Y"
                    YemenOperator.SABAFON -> "S"
                    YemenOperator.YOU -> "YOU"
                    YemenOperator.YEMEN_MOBILE -> "YM"
                    YemenOperator.TELEYEMEN_4G -> "4G"
                    YemenOperator.PUBLIC_TELECOM_FIXED -> "PTC"
                    YemenOperator.THURAYA -> "THURAYA"
                    YemenOperator.UNKNOWN -> "?"
                },
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}
