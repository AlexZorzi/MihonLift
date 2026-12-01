package com.owlynights.mihonlift.ui.settings

import androidx.compose.material.icons.outlined.Download
import com.owlynights.mihonlift.engine.ModelStore
import androidx.compose.ui.res.pluralStringResource
import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterStatus
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.PreferenceHeader
import com.owlynights.mihonlift.ui.components.TextPreference
import com.owlynights.mihonlift.ui.components.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StorageScreen(container: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val chapters by container.db.chapters().observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val s by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val snackbar = remember { SnackbarHostState() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Strings read outside composition (callbacks, lambdas) come from here: follows the app language.
    val res = androidx.compose.ui.platform.LocalResources.current
    var usage by remember { mutableStateOf<Long?>(null) }
    var where by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmRestoreAll by remember { mutableStateOf(false) }
    var confirmPurge by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }

    LaunchedEffect(refreshKey) {
        usage = null
        withContext(Dispatchers.IO) {
            val b = container.backupStore()
            where = when (b) {
                null -> res.getString(R.string.storage_not_accessible)
                is com.owlynights.mihonlift.storage.SafBackupStore -> res.getString(R.string.storage_location_next_to_downloads, com.owlynights.mihonlift.storage.BackupStore.DIR_NAME)
                else -> b.description
            }
            usage = runCatching { b?.usage() ?: 0L }.getOrDefault(0L)
        }
    }

    val done = chapters.filter { it.status == ChapterStatus.DONE }
    val before = done.sumOf { it.bytesBefore }
    val after = done.sumOf { it.bytesAfter }
    val withBackup = chapters.filter { it.hasBackup }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.storage_title)) }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            PreferenceHeader(stringResource(R.string.tab_library))
            TextPreference(
                stringResource(R.string.storage_upscaled_chapters),
                stringResource(R.string.storage_upscaled_summary, done.size, chapters.size, pluralStringResource(R.plurals.page_count, done.sumOf { it.pagesDone }, done.sumOf { it.pagesDone }), formatBytes(before), formatBytes(after)),
                Icons.Outlined.Storage,
            )

            PreferenceHeader(stringResource(R.string.storage_backups_header))
            TextPreference(stringResource(R.string.storage_location), where, Icons.Outlined.Folder)
            TextPreference(
                stringResource(R.string.storage_space_used),
                usage?.let { formatBytes(it) + " · " + pluralStringResource(R.plurals.storage_restorable, withBackup.size, withBackup.size) } ?: stringResource(R.string.storage_calculating),
                Icons.Outlined.Storage,
                trailing = if (usage == null) ({ CircularProgressIndicator(Modifier.padding(4.dp)) }) else null,
            )
            TextPreference(
                stringResource(R.string.manga_restore_all),
                stringResource(R.string.storage_restore_all_summary),
                Icons.Outlined.Restore,
                enabled = withBackup.isNotEmpty() && !busy,
                onClick = { confirmRestoreAll = true },
            )
            TextPreference(
                stringResource(R.string.storage_purge),
                if (s.backupRetentionDays > 0) pluralStringResource(R.plurals.storage_purge_summary, s.backupRetentionDays, s.backupRetentionDays) else stringResource(R.string.storage_purge_unset),
                Icons.Outlined.DeleteSweep,
                enabled = s.backupRetentionDays > 0 && !busy,
                onClick = { confirmPurge = true },
            )
            PreferenceHeader(stringResource(R.string.storage_app_header))
            // MangaJaNai's per-height models (about 35 MB each, more with the NPU version).
            var modelBytes by remember { mutableStateOf(-1L) }
            LaunchedEffect(Unit) { modelBytes = withContext(Dispatchers.IO) { ModelStore.downloadedBytes(container.context) } }
            if (modelBytes > 0) {
                TextPreference(
                    stringResource(R.string.storage_downloaded_models),
                    stringResource(R.string.storage_downloaded_models_summary, formatBytes(modelBytes)),
                    Icons.Outlined.Download,
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            ModelStore.deleteAll(container.context)
                            modelBytes = 0
                            snackbar.showSnackbar(res.getString(R.string.storage_models_deleted))
                        }
                    },
                )
            }
            TextPreference(stringResource(R.string.storage_clear_cache), stringResource(R.string.storage_clear_cache_summary), Icons.Outlined.CleaningServices, onClick = {
                scope.launch(Dispatchers.IO) {
                    container.context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                    snackbar.showSnackbar(res.getString(R.string.storage_cache_cleared))
                }
            })
        }
    }

    if (confirmRestoreAll) {
        AlertDialog(
            onDismissRequest = { confirmRestoreAll = false },
            title = { Text(stringResource(R.string.storage_restore_all_title)) },
            text = { Text(pluralStringResource(R.plurals.storage_restore_all_text, withBackup.size, withBackup.size)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestoreAll = false
                    busy = true
                    scope.launch {
                        val r = container.restore(withBackup)
                        busy = false
                        refreshKey++
                        snackbar.showSnackbar(if (r.failed == 0) res.getQuantityString(R.plurals.chapters_restored, r.chapters, r.chapters) else res.getString(R.string.restore_partial, r.chapters, r.failed, r.firstError ?: ""))
                    }
                }) { Text(stringResource(R.string.action_restore)) }
            },
            dismissButton = { TextButton(onClick = { confirmRestoreAll = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (confirmPurge) {
        AlertDialog(
            onDismissRequest = { confirmPurge = false },
            title = { Text(stringResource(R.string.storage_purge_title)) },
            text = { Text(pluralStringResource(R.plurals.storage_purge_text, s.backupRetentionDays, s.backupRetentionDays)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmPurge = false
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val cutoff = System.currentTimeMillis() - s.backupRetentionDays * 24L * 3600 * 1000
                        val n = runCatching { container.backupStore()?.deleteOlderThan(cutoff) ?: 0 }.getOrDefault(0)
                        busy = false
                        refreshKey++
                        snackbar.showSnackbar(res.getQuantityString(R.plurals.storage_backups_deleted, n, n))
                    }
                }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmPurge = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
