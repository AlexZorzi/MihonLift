package com.owlynights.mihonlift.ui.more

import androidx.compose.material.icons.outlined.Download
import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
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
    onModels: () -> Unit,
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
            title = stringResource(R.string.setting_auto_upscale),
            subtitle = stringResource(R.string.more_auto_upscale_summary),
            checked = s.autoUpscaleNewDownloads,
            icon = Icons.Outlined.Sync,
        ) { v ->
            if (v) askNotifications()
            scope.launch { container.settings.setAutoUpscale(v) }
        }
        HorizontalDivider()
        TextPreference(stringResource(R.string.queue_title), icon = Icons.Outlined.Upload, onClick = onQueue)
        TextPreference(stringResource(R.string.storage_title), icon = Icons.Outlined.Storage, onClick = onStorage)
        HorizontalDivider()
        TextPreference(stringResource(R.string.settings_title), icon = Icons.Outlined.Settings, onClick = onSettings)
        TextPreference(stringResource(R.string.models_title), subtitle = stringResource(R.string.more_models_summary), icon = Icons.Outlined.Download, onClick = onModels)
        TextPreference(stringResource(R.string.engine_test_title), subtitle = stringResource(R.string.more_engine_test_summary), icon = Icons.Outlined.Memory, onClick = onEngine)
        com.owlynights.mihonlift.ui.update.UpdatePreference()
        TextPreference(stringResource(R.string.logs_title), subtitle = stringResource(R.string.more_logs_summary), icon = Icons.Outlined.BugReport, onClick = onLogs)
        TextPreference(stringResource(R.string.about_title), icon = Icons.Outlined.Info, onClick = onAbout)
    }
}
