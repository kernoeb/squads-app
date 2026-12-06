package com.squads.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.squads.app.data.PresenceAvailability

private val avatarColors =
    listOf(
        Color(0xFF6264A7), // Teams purple
        Color(0xFF0078D4), // Microsoft blue
        Color(0xFF00A4EF), // Lighter blue
        Color(0xFF7FBA00), // Green
        Color(0xFFFFB900), // Yellow
        Color(0xFFF25022), // Red
        Color(0xFF8661C5), // Purple
        Color(0xFF00B7C3), // Teal
    )

@Composable
fun Avatar(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    isGroup: Boolean = false,
    isBot: Boolean = false,
    photoUrl: String? = null,
    presence: PresenceAvailability? = null,
) {
    val shape = if (isGroup || isBot) MaterialTheme.shapes.medium else CircleShape

    // Unknown means Teams sent nothing, as for apps: a grey dot would wrongly read as Offline.
    if (presence != null && presence != PresenceAvailability.Unknown) {
        Box(modifier = modifier) {
            AvatarContent(photoUrl, name, size, shape, isBot = isBot)
            PresenceBadge(
                availability = presence,
                modifier = Modifier.align(Alignment.BottomEnd),
                size = (size.value * 0.3f).dp,
            )
        }
    } else {
        AvatarContent(photoUrl, name, size, shape, modifier, isBot = isBot)
    }
}

@Composable
private fun AvatarContent(
    photoUrl: String?,
    name: String,
    size: Dp,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
    isBot: Boolean = false,
) {
    if (photoUrl != null) {
        val bgModifier =
            if (isBot) {
                modifier
                    .size(size)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
                    .clip(shape)
            } else {
                modifier
                    .size(size)
                    .clip(shape)
            }
        // Initials under a plain AsyncImage, cheaper in long lists than a subcomposition per avatar.
        // Photos and bot icons can have transparent parts, so the initials go once the image loads.
        var loaded by remember(photoUrl) { mutableStateOf(false) }
        Box(bgModifier) {
            if (!loaded) InitialsAvatar(name, size, shape)
            AsyncImage(
                model = photoUrl,
                contentDescription = name,
                contentScale = if (isBot) ContentScale.Inside else ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = { loaded = true },
            )
        }
    } else {
        InitialsAvatar(name, size, shape, modifier)
    }
}

@Composable
fun InitialsAvatar(
    name: String,
    size: Dp,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
) {
    val initials =
        remember(name) {
            name
                .split(" ")
                .take(2)
                .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                .joinToString("")
                .ifEmpty { "?" }
        }

    val color = remember(name) { avatarColors[name.hashCode().mod(avatarColors.size)] }

    Box(
        modifier =
            modifier
                .size(size)
                .clip(shape)
                .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = Color.White,
            fontSize = (size.value * 0.38f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun GroupAvatar(
    names: List<String>,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    photoUrls: List<String?> = emptyList(),
) {
    val shape = MaterialTheme.shapes.medium
    val halfWidth = size / 2

    Box(
        modifier =
            modifier
                .size(size)
                .clip(shape),
    ) {
        Row {
            AvatarHalf(photoUrls.getOrNull(0), names.getOrElse(0) { "?" }, size, halfWidth, Alignment.CenterStart)
            AvatarHalf(photoUrls.getOrNull(1), names.getOrElse(1) { "?" }, size, halfWidth, Alignment.CenterEnd)
        }
    }
}

@Composable
private fun AvatarHalf(
    photoUrl: String?,
    name: String,
    size: Dp,
    width: Dp,
    alignment: Alignment,
) {
    Box(modifier = Modifier.width(width).size(size)) {
        if (photoUrl != null) {
            var loaded by remember(photoUrl) { mutableStateOf(false) }
            if (!loaded) AvatarHalfFallback(name, size)
            AsyncImage(
                model = photoUrl,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
                alignment = alignment,
                onSuccess = { loaded = true },
            )
        } else {
            AvatarHalfFallback(name, size)
        }
    }
}

@Composable
private fun AvatarHalfFallback(
    name: String,
    size: Dp,
) {
    val initials = remember(name) { name.take(1).uppercase() }
    val color = remember(name) { avatarColors[name.hashCode().mod(avatarColors.size)] }
    Box(
        modifier = Modifier.size(size).background(color),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = Color.White,
            fontSize = (size.value * 0.32f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
