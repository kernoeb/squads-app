package com.squads.app.ui.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.squads.app.R
import com.squads.app.data.calendar.DeviceCalendarSync
import com.squads.app.data.toDateTimeString
import com.squads.app.viewmodel.CalendarSyncViewModel
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@Composable
fun CalendarSyncSection(viewModel: CalendarSyncViewModel = hiltViewModel()) {
    val enabled by viewModel.enabled.collectAsState()
    val lastSyncAt by viewModel.lastSyncAt.collectAsState()
    val lastError by viewModel.lastError.collectAsState()
    var permissionRefused by remember { mutableStateOf(false) }
    val accountName = stringResource(R.string.calendar_account_name)

    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            permissionRefused = !result.values.all { it }
            if (!permissionRefused) viewModel.enable()
        }

    Column(modifier = Modifier.padding(horizontal = 24.dp)) {
        Text(
            "Calendar",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Sync to device calendar", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text =
                        when {
                            !enabled -> "Adds your meetings to a read-only calendar that other apps can show."
                            lastSyncAt == null -> "Waiting for the first sync."
                            else -> "Last sync: ${lastSyncAt?.toLocalDateTime()?.toDateTimeString()}"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(16.dp))
            Switch(
                checked = enabled,
                onCheckedChange = { checked ->
                    when {
                        !checked -> viewModel.disable()
                        viewModel.hasPermission() -> viewModel.enable()
                        else -> permissionLauncher.launch(DeviceCalendarSync.PERMISSIONS)
                    }
                },
            )
        }
        if (enabled) {
            Spacer(Modifier.height(8.dp))
            Text(
                "In Google Calendar, go to Settings > Manage accounts and turn on $accountName.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val error =
            when {
                permissionRefused && !enabled -> "Calendar access was refused. Allow it in the Android settings for Squads."
                enabled -> lastError
                else -> null
            }
        if (error != null) {
            Spacer(Modifier.height(4.dp))
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

private fun Long.toLocalDateTime(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(this), ZoneId.systemDefault())
