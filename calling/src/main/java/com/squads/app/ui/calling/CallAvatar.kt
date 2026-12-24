package com.squads.app.ui.calling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp

val LocalCallAvatar = staticCompositionLocalOf<@Composable (String, Dp, String?) -> Unit> { error("Missing avatar renderer") }

@Composable
internal fun Avatar(
    name: String,
    size: Dp,
    userId: String?,
) = LocalCallAvatar.current(name, size, userId)
