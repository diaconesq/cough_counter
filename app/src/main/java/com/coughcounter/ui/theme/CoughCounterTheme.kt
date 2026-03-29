package com.coughcounter.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Application-level Material3 theme wrapper.
 * Colour tokens will be refined in later waves; this provides a stable scaffold.
 */
@Composable
fun CoughCounterTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = lightColorScheme(),
        content = content,
    )
}
