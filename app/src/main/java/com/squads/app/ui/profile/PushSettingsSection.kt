package com.squads.app.ui.profile

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.squads.app.data.push.TrouterPushService
import com.squads.app.viewmodel.PushSettingsViewModel

@Composable
fun PushSettingsSection(viewModel: PushSettingsViewModel = hiltViewModel()) {
    val enabled by viewModel.enabled.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val context = LocalContext.current
    var permissionRefused by remember { mutableStateOf(false) }

    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionRefused = !granted
            if (granted) viewModel.enable()
        }

    Column(modifier = Modifier.padding(horizontal = 24.dp)) {
        Text(
            "Instant Push",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Background push service", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text =
                        when {
                            !enabled -> "Off. Messages arrive only while the app is open."
                            isConnected -> "Connected. Instant chat alerts active in background."
                            else -> "Connecting in background…"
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
                        viewModel.hasNotificationPermission() -> viewModel.enable()
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else -> viewModel.enable()
                    }
                },
            )
        }
        if (permissionRefused && !enabled) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Notification permission was refused. Allow it in Android settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (enabled) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    shape = MaterialTheme.shapes.medium,
                    onClick = {
                        runCatching { context.startActivity(TrouterPushService.getStatusChannelSettingsIntent(context)) }
                    },
                ) {
                    Text("Hide status icon")
                }
                if (!viewModel.isIgnoringBatteryOptimizations()) {
                    OutlinedButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        },
                    ) {
                        Text("Battery settings")
                    }
                }
            }
        }
    }
}
