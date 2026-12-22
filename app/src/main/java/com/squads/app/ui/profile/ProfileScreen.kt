package com.squads.app.ui.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.squads.app.data.graphProfilePhotoUrl
import com.squads.app.ui.components.Avatar
import com.squads.app.ui.components.TenantRow
import com.squads.app.viewmodel.AuthViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    authViewModel: AuthViewModel,
    onBack: () -> Unit,
) {
    val userName by authViewModel.userName.collectAsState()
    val homeUserId by authViewModel.homeUserId.collectAsState()
    val myUserId by authViewModel.myUserId.collectAsState()
    val tenants by authViewModel.tenants.collectAsState()
    val activeTenantId by authViewModel.activeTenantId.collectAsState()
    val homeTenantId by authViewModel.homeTenantId.collectAsState()
    val photoUrl = (homeUserId ?: myUserId)?.let { graphProfilePhotoUrl(it) }
    val context = LocalContext.current
    val versionName = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
        )

        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Avatar(name = userName ?: "User", size = 80.dp, photoUrl = photoUrl)

                Spacer(Modifier.height(16.dp))

                Text(
                    text = userName ?: "User",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = if (authViewModel.isDemoMode) "Demo mode" else "Signed in",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            Spacer(Modifier.height(24.dp))

            Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                Text(
                    "App",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                Text("Version $versionName", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Squads for Android",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (tenants.isNotEmpty()) {
                val effectiveActiveId = activeTenantId ?: homeTenantId ?: tenants.firstOrNull { !it.isGuest }?.id
                Spacer(Modifier.height(24.dp))
                Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                    Text(
                        "Organizations",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                    tenants.forEach { tenant ->
                        TenantRow(
                            tenant = tenant,
                            isSelected = tenant.id.equals(effectiveActiveId, ignoreCase = true),
                            onClick = { authViewModel.switchTenant(tenant) },
                            modifier = Modifier.padding(vertical = 10.dp),
                        )
                    }
                }
            }

            if (!authViewModel.isDemoMode) {
                Spacer(Modifier.height(24.dp))
                PushSettingsSection()
                Spacer(Modifier.height(24.dp))
                CalendarSyncSection()
            }
        }

        OutlinedButton(
            onClick = { authViewModel.logout() },
            modifier = Modifier.fillMaxWidth().padding(24.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
            Spacer(Modifier.padding(horizontal = 4.dp))
            Text("Sign out", modifier = Modifier.padding(vertical = 8.dp))
        }
    }
}
