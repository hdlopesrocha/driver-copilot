package com.roadcopilot.design

import androidx.compose.runtime.staticCompositionLocalOf

/** Maps UI text to the active application language; defaults to identity (original text). */
val LocalAppLocalizer = staticCompositionLocalOf<(String) -> String> { { it } }
