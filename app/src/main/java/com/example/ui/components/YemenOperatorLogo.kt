package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.normalization.YemenOperator
import com.example.R

/**
 * Loads source-controlled operator artwork when available. Operators without
 * a bundled image still receive a readable, accessible brand mark in the same slot.
 */
@Composable
fun YemenOperatorLogo(
    operator: YemenOperator,
    modifier: Modifier = Modifier
) {
    val drawableId = when (operator) {
        YemenOperator.Y_TELECOM -> R.drawable.operator_y
        YemenOperator.SABAFON -> R.drawable.operator_sabafon
        YemenOperator.YOU -> R.drawable.operator_you
        YemenOperator.YEMEN_MOBILE -> R.drawable.operator_yemen_mobile
        YemenOperator.PUBLIC_TELECOM_FIXED -> R.drawable.operator_ptc
        YemenOperator.THURAYA -> R.drawable.operator_thuraya
        YemenOperator.TELEYEMEN_4G, YemenOperator.UNKNOWN -> 0
    }
    Surface(
        modifier = modifier
            .size(34.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = operator.arabicName
            },
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        if (drawableId != 0) {
            Image(
                painter = painterResource(drawableId),
                contentDescription = null,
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
