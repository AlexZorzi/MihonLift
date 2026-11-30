package com.owlynights.mihonlift.ui.more

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.ui.components.SwitchPreference
import com.owlynights.mihonlift.ui.components.TextPreference
import com.owlynights.mihonlift.ui.components.rememberNotificationPermissionRequest
import kotlinx.coroutines.launch

@Composable
fun MoreScreen(
    container: AppContainer,
    modifier: Modifier,
    onSettings: () -> Unit,
    onStorage: () -> Unit,
    onEngine: () -> Unit,
    onAbout: () -> Unit,
    onLogs: () -> Unit,
    onQueue: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val s by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val askNotifications = rememberNotificationPermissionRequest()
    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp))
                Text("MihonLift", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            }
        }
        HorizontalDivider()
        SwitchPreference(
            title = "Auto-upscale new downloads",
            subtitle = "Queue chapters as soon as Mihon finishes downloading them, with progress in a notification",
            checked = s.autoUpscaleNewDownloads,
            icon = Icons.Outlined.Sync,
        ) { v ->
            if (v) askNotifications()
            scope.launch { container.settings.setAutoUpscale(v) }
        }
        HorizontalDivider()
        TextPreference("Upscale queue", icon = Icons.Outlined.Upload, onClick = onQueue)
        TextPreference("Storage & backups", icon = Icons.Outlined.Storage, onClick = onStorage)
        HorizontalDivider()
        TextPreference("Settings", icon = Icons.Outlined.Settings, onClick = onSettings)
        TextPreference("Engine test", subtitle = "Upscale a single picture to check speed and quality", icon = Icons.Outlined.Memory, onClick = onEngine)
        com.owlynights.mihonlift.ui.update.UpdatePreference()
        TextPreference("Logs and bug reports", subtitle = "Export the app log or report a problem on GitHub", icon = Icons.Outlined.BugReport, onClick = onLogs)
        TextPreference("About", icon = Icons.Outlined.Info, onClick = onAbout)
    }
}
