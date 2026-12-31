// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Green40,
    primaryContainer = GreenContainer80,
    onPrimaryContainer = OnGreenContainer80,
    surfaceVariant = NeutralVariant90,
    error = Error40,
)

private val DarkColors = darkColorScheme(
    primary = Green80,
    primaryContainer = GreenContainer30,
    onPrimaryContainer = OnGreenContainer30,
    surfaceVariant = NeutralVariant30,
    error = Error80,
)

internal object ThemeTestOverrides {
    private val staticDarkState = androidx.compose.runtime.mutableStateOf(false)
    var staticDarkTheme: Boolean
        get() = staticDarkState.value
        set(value) { staticDarkState.value = value }
}

/**
 * ReadAloud Material 3 theme.
 *
 * Dynamic color is used on Android 12+ (API 31+); the static palette above is the
 * fallback for API 29-30. Light/dark follows the system setting (no manual override in MVP).
 */
@Composable
fun ReadAloudTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val staticOverride = ThemeTestOverrides.staticDarkTheme
    val effectiveDark = if (staticOverride) true else darkTheme
    val effectiveDynamic = dynamicColor && !staticOverride
    val colorScheme = when {
        effectiveDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (effectiveDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        effectiveDark -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = ReadAloudTypography,
        content = content,
    )
}