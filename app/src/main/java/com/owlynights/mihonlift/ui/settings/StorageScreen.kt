package com.owlynights.mihonlift.ui.settings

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
            where = b?.description ?: "Not accessible"
            usage = runCatching { b?.usage() ?: 0L }.getOrDefault(0L)
        }
    }

    val done = chapters.filter { it.status == ChapterStatus.DONE }
    val before = done.sumOf { it.bytesBefore }
    val after = done.sumOf { it.bytesAfter }
    val withBackup = chapters.filter { it.hasBackup }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Storage & backups") }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            PreferenceHeader("Library")
            TextPreference(
                "Upscaled chapters",
                "${done.size} of ${chapters.size} · ${done.sumOf { it.pagesDone }} pages · ${formatBytes(before)} → ${formatBytes(after)}",
                Icons.Outlined.Storage,
            )

            PreferenceHeader("Backups of originals")
            TextPreference("Location", where, Icons.Outlined.Folder)
            TextPreference(
                "Space used",
                usage?.let { "${formatBytes(it)} · ${withBackup.size} chapter(s) restorable" } ?: "Calculating…",
                Icons.Outlined.Storage,
                trailing = if (usage == null) ({ CircularProgressIndicator(Modifier.padding(4.dp)) }) else null,
            )
            TextPreference(
                "Restore all originals",
                "Copy every backed-up original back into Mihon's downloads",
                Icons.Outlined.Restore,
                enabled = withBackup.isNotEmpty() && !busy,
                onClick = { confirmRestoreAll = true },
            )
            TextPreference(
                "Delete old backups",
                if (s.backupRetentionDays > 0) "Delete backups older than ${s.backupRetentionDays} days now" else "Set a retention period in Settings › Backups first",
                Icons.Outlined.DeleteSweep,
                enabled = s.backupRetentionDays > 0 && !busy,
                onClick = { confirmPurge = true },
            )
            PreferenceHeader("App")
            TextPreference("Clear cache", "Covers and temporary files", Icons.Outlined.CleaningServices, onClick = {
                scope.launch(Dispatchers.IO) {
                    container.context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                    snackbar.showSnackbar("Cache cleared")
                }
            })
        }
    }

    if (confirmRestoreAll) {
        AlertDialog(
            onDismissRequest = { confirmRestoreAll = false },
            title = { Text("Restore all originals?") },
            text = { Text("${withBackup.size} chapter(s) get their original pages back, and their backups are removed.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestoreAll = false
                    busy = true
                    scope.launch {
                        val r = container.restore(withBackup)
                        busy = false
                        refreshKey++
                        snackbar.showSnackbar(if (r.failed == 0) "${r.chapters} chapter(s) restored" else "${r.chapters} restored, ${r.failed} failed: ${r.firstError}")
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { confirmRestoreAll = false }) { Text("Cancel") } },
        )
    }
    if (confirmPurge) {
        AlertDialog(
            onDismissRequest = { confirmPurge = false },
            title = { Text("Delete old backups?") },
            text = { Text("Originals backed up more than ${s.backupRetentionDays} days ago are deleted for good.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmPurge = false
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val cutoff = System.currentTimeMillis() - s.backupRetentionDays * 24L * 3600 * 1000
                        val n = runCatching { container.backupStore()?.deleteOlderThan(cutoff) ?: 0 }.getOrDefault(0)
                        busy = false
                        refreshKey++
                        snackbar.showSnackbar("$n chapter backup(s) deleted")
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmPurge = false }) { Text("Cancel") } },
        )
    }
}
