package com.squads.app.ui.chats

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.squads.app.R
import com.squads.app.data.SharedFile

/** A document shared in a message. Same look as in Squads for Mac. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileChip(
    file: SharedFile,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val accent = if (file.isBlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val shape = MaterialTheme.shapes.small
    Row(
        modifier =
            Modifier
                .padding(top = 8.dp, bottom = 2.dp)
                .clip(shape)
                .background(accent.copy(alpha = 0.06f))
                .border(1.dp, accent.copy(alpha = 0.22f), shape)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(if (file.isBlocked) R.drawable.ic_alert_triangle else fileIcon(file.kind)),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = accent,
        )
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                file.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (file.isBlocked) {
                Text(
                    "Blocked by security policy",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (file.kind.isNotEmpty()) {
            Text(
                file.kind.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

// A rough family, so a spreadsheet does not look like a video.
private fun fileIcon(kind: String): Int =
    when (kind) {
        "png", "jpg", "jpeg", "gif", "heic", "webp" -> R.drawable.ic_photo
        "pdf", "doc", "docx", "txt", "md" -> R.drawable.ic_file_text
        "zip", "7z", "rar", "gz" -> R.drawable.ic_file_zip
        "xlsx", "xls", "csv" -> R.drawable.ic_table
        "pptx", "ppt" -> R.drawable.ic_presentation
        "mp4", "mov", "avi" -> R.drawable.ic_movie
        "eml", "msg" -> R.drawable.ic_mail
        else -> R.drawable.ic_paperclip
    }
