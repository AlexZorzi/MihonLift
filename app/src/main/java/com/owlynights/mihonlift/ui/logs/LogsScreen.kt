package com.owlynights.mihonlift.ui.logs

import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.Links
import com.owlynights.mihonlift.engine.UpscaleEngine
import com.owlynights.mihonlift.logging.AppLog
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.PreferenceHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lines shown on screen; exports always contain the whole recorded log. */
private const val MAX_SHOWN_LINES = 3000

@Composable
fun LogsScreen(container: AppContainer, onBack: () -> Unit) {
    val context = container.context
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    var summary by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var exits by remember { mutableStateOf<List<String>>(emptyList()) }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var totalLines by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        withContext(Dispatchers.IO) {
            val s = container.settings.current()
            summary = AppLog.deviceSummary(
                context,
                listOf(
                    // Labels stay English: this summary goes into bug reports.
                    "NPU" to UpscaleEngine.deviceNpu(context).label(context),
                    "Processor setting" to s.backend.id,
                    "Upscaling" to s.configSummary(context),
                ),
            )
            exits = AppLog.recentExits(context)
            val all = AppLog.read(context).lines()
            totalLines = all.size
            lines = all.takeLast(MAX_SHOWN_LINES)
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { target: Uri? ->
        target ?: return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(target, "wt")!!.bufferedWriter().use { it.write(AppLog.exportText(context, summary)) }
                }.isSuccess
            }
            snackbar.showSnackbar(context.getString(if (ok) R.string.logs_saved else R.string.logs_save_failed))
        }
    }

    fun share() = scope.launch {
        val file = withContext(Dispatchers.IO) { AppLog.exportFile(context, summary) }
        val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, "MihonLift log")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, context.getString(R.string.logs_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun copy() = scope.launch {
        val text = withContext(Dispatchers.IO) {
            buildString {
                summary.forEach { (k, v) -> appendLine("$k: $v") }
                appendLine()
                // The clipboard can't hold a 2 MB log; Share or Save for the full one.
                AppLog.read(context).lines().takeLast(500).forEach { appendLine(it) }
            }
        }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MihonLift log", text))
        snackbar.showSnackbar(context.getString(R.string.logs_copied))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.logs_screen_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { share() }) { Icon(Icons.Outlined.Share, stringResource(R.string.logs_share)) }
                    IconButton(onClick = { reload++ }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.action_refresh)) }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.action_more)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.logs_save_to_file)) },
                            leadingIcon = { Icon(Icons.Outlined.Save, null) },
                            onClick = {
                                menu = false
                                saveLauncher.launch("mihonlift-log.txt")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_copy)) },
                            leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                            onClick = {
                                menu = false
                                copy()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.logs_clear)) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            onClick = {
                                menu = false
                                confirmClear = true
                            },
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (lines.isNotEmpty()) {
                FloatingActionButton(onClick = { scope.launch { listState.animateScrollToItem(listState.layoutInfo.totalItemsCount - 1) } }) {
                    Icon(Icons.Outlined.ArrowDownward, stringResource(R.string.logs_jump_latest))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.BugReport, null, tint = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.logs_report_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
                        }
                        Text(
                            stringResource(R.string.logs_report_text),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Warning, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
                            Text(
                                stringResource(R.string.logs_privacy_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { uri.openUri(issueUrl(summary)) }) {
                                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                                Text(stringResource(R.string.logs_report_github), Modifier.padding(start = 8.dp))
                            }
                            FilledTonalButton(onClick = { share() }) {
                                Icon(Icons.Outlined.Share, null, Modifier.size(18.dp))
                                Text(stringResource(R.string.logs_share), Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            }
            item { PreferenceHeader(stringResource(R.string.logs_device)) }
            items(summary) { (k, v) ->
                Text("$k: $v", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            }
            if (exits.isNotEmpty()) {
                item { PreferenceHeader(stringResource(R.string.logs_recent_exits)) }
                items(exits) {
                    Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
                }
            }
            item {
                PreferenceHeader(if (totalLines > lines.size) stringResource(R.string.logs_header_partial, lines.size, totalLines) else stringResource(R.string.logs_header))
            }
            if (lines.isEmpty()) {
                item { Text(stringResource(R.string.logs_empty), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(lines) { line -> LogLine(line) }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.logs_clear_title)) },
            text = { Text(stringResource(R.string.logs_clear_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { AppLog.clear(context) }
                        reload++
                    }
                }) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun LogLine(line: String) {
    // threadtime format: "MM-DD HH:MM:SS.mmm  PID  TID L TAG: message"; the level is field 5.
    val level = line.split(Regex("\\s+"), limit = 6).getOrNull(4)
    val color = when (level) {
        "E", "F" -> MaterialTheme.colorScheme.error
        "W" -> Color(0xFFE0A000)
        "D", "V" -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    Text(
        line,
        color = color,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 1.dp),
    )
}

/** New-issue URL with the bug report form prefilled (GitHub fills form fields from query params by id). */
private fun issueUrl(summary: List<Pair<String, String>>): String =
    Uri.parse(Links.NEW_ISSUE).buildUpon()
        .appendQueryParameter("template", "bug_report.yml")
        .appendQueryParameter("device", summary.joinToString("\n") { (k, v) -> "$k: $v" })
        .build()
        .toString()
