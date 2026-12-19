package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.normalization.YemenOperator

/**
 * Displays the bundled carrier artwork from drawable-nodpi.
 * Image resources are mapped explicitly; relying on a dynamically constructed
 * resource lookup made it too easy for the UI and caller overlay to diverge.
 */
@Composable
fun YemenOperatorLogo(
    operator: YemenOperator,
    modifier: Modifier = Modifier
) {
    val logoResource = when (operator) {
        YemenOperator.Y_TELECOM -> R.drawable.operator_y
        YemenOperator.SABAFON -> R.drawable.operator_sabafon
        YemenOperator.YOU -> R.drawable.operator_you
        YemenOperator.YEMEN_MOBILE -> R.drawable.operator_yemen_mobile
        YemenOperator.PUBLIC_TELECOM_FIXED -> R.drawable.operator_ptc
        YemenOperator.THURAYA -> R.drawable.operator_thuraya
        YemenOperator.TELEYEMEN_4G, YemenOperator.UNKNOWN -> null
    }

    Surface(
        modifier = modifier
            .size(width = 58.dp, height = 42.dp)
            .testTag("operator_logo_asset_${operator.name}")
            .semantics(mergeDescendants = true) {
                contentDescription = operator.arabicName
            },
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp
    ) {
        if (logoResource != null) {
            Image(
                painter = painterResource(logoResource),
                contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(3.dp),
                contentScale = ContentScale.Fit
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (operator == YemenOperator.TELEYEMEN_4G) "4G" else "—",
                    color = if (operator == YemenOperator.TELEYEMEN_4G) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Black,
                    fontSize = 14.sp,
                    maxLines = 1
                )
            }
        }
    }
}
