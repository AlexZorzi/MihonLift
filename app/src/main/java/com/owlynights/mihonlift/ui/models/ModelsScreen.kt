package com.owlynights.mihonlift.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.R
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.engine.ModelDownloadWorker
import com.owlynights.mihonlift.engine.ModelStore
import com.owlynights.mihonlift.engine.UpscaleModel
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.PreferenceHeader
import com.owlynights.mihonlift.ui.components.SwitchPreference
import com.owlynights.mihonlift.ui.components.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Built-in and downloadable models: download, cancel, delete. */
@Composable
fun ModelsScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    // Re-read what is installed whenever a download finishes or a model is deleted.
    val version by ModelStore.version.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<UpscaleModel?>(null) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    val downloadable = UpscaleModel.entries.filter { !it.builtIn && ModelStore.isDownloadable(context, it.id) }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.models_title)) }, navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.models_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SwitchPreference(
                stringResource(R.string.models_wifi_only),
                checked = settings.modelsWifiOnly,
                icon = Icons.Outlined.Wifi,
            ) { scope.launch { container.settings.setModelsWifiOnly(it) } }

            PreferenceHeader(stringResource(R.string.models_section_builtin))
            UpscaleModel.entries.filter { it.builtIn }.forEach { m ->
                ModelRow(m, stringResource(R.string.models_builtin), progress = null) {
                    Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(12.dp))
                }
            }

            PreferenceHeader(stringResource(R.string.models_section_downloadable))
            var anyInstalled = false
            downloadable.forEach { m ->
                val info by remember(m) { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ModelStore.workName(m.id)) }
                    .collectAsStateWithLifecycle(initialValue = emptyList())
                val progressMap by ModelStore.progress.collectAsStateWithLifecycle()
                val installed = remember(m, version) { ModelStore.isInstalled(context, m.id) }
                val size = remember(m, version) { ModelStore.downloadSize(context, m.id) }
                val used = remember(m, version) { ModelStore.installedBytes(context, m.id) }
                if (installed) anyInstalled = true
                val work = info.firstOrNull()
                val p = progressMap[m.id]
                val waiting = work?.state == WorkInfo.State.ENQUEUED || work?.state == WorkInfo.State.BLOCKED
                val running = p != null || work?.state == WorkInfo.State.RUNNING
                val status = when {
                    p != null -> stringResource(R.string.models_downloading, formatBytes(p.done), formatBytes(p.total))
                    running -> stringResource(R.string.models_downloading, formatBytes(0), formatBytes(size))
                    waiting -> stringResource(if (settings.modelsWifiOnly) R.string.models_waiting_wifi else R.string.models_waiting_network)
                    installed -> stringResource(R.string.models_downloaded, formatBytes(used))
                    work?.state == WorkInfo.State.FAILED ->
                        stringResource(R.string.models_failed, work.outputData.getString(ModelDownloadWorker.KEY_ERROR).orEmpty()) +
                            " · " + stringResource(R.string.models_size, formatBytes(size))
                    else -> stringResource(R.string.models_size, formatBytes(size))
                }
                ModelRow(m, status, progress = p?.let { if (it.total > 0) it.done.toFloat() / it.total else 0f } ?: if (running) -1f else null) {
                    when {
                        running || waiting -> IconButton(onClick = { ModelStore.cancel(context, m.id) }) {
                            Icon(Icons.Outlined.Close, stringResource(R.string.action_cancel))
                        }
                        installed -> IconButton(onClick = { confirmDelete = m }) {
                            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.action_delete))
                        }
                        else -> IconButton(onClick = { download(context, m, settings.modelsWifiOnly) }) {
                            Icon(Icons.Outlined.Download, stringResource(R.string.models_download))
                        }
                    }
                }
            }
            if (anyInstalled) {
                TextButton(onClick = { confirmDeleteAll = true }, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.models_delete_all))
                }
            }
            Spacer(Modifier.padding(8.dp))
        }
    }

    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.models_delete_title, m.label)) },
            text = { Text(stringResource(R.string.models_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch { withContext(Dispatchers.IO) { ModelStore.delete(context, m.id) } }
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text(stringResource(R.string.models_delete_all)) },
            text = { Text(stringResource(R.string.models_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAll = false
                    scope.launch { withContext(Dispatchers.IO) { ModelStore.deleteAll(context) } }
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * Queues [model]'s download. MangaJaNai is for black-and-white pages and hands color pages to
 * IllustrationJaNai denoise, so that one comes with it.
 */
fun download(context: android.content.Context, model: UpscaleModel, wifiOnly: Boolean) {
    ModelStore.enqueue(context, model.id, wifiOnly)
    if (model == UpscaleModel.MANGAJANAI && !UpscaleModel.ILLUSTRATIONJANAI.isAvailable(context)) {
        ModelStore.enqueue(context, UpscaleModel.ILLUSTRATIONJANAI.id, wifiOnly)
    }
}

@Composable
private fun ModelRow(model: UpscaleModel, status: String, progress: Float?, action: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(model.label, style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(model.descriptionRes), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (model == UpscaleModel.MANGAJANAI) {
                Text(stringResource(R.string.models_mangajanai_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = cs.primary)
            when {
                progress == null -> Unit
                progress < 0f -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                else -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        action()
    }
}
