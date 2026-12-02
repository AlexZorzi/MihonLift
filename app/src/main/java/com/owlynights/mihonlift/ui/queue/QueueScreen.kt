package com.owlynights.mihonlift.ui.queue

import com.owlynights.mihonlift.ui.components.formatBytes
import com.owlynights.mihonlift.engine.ModelStore
import androidx.compose.ui.platform.LocalContext
import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterStatus
import com.owlynights.mihonlift.engine.UpscaleEngine
import com.owlynights.mihonlift.ui.components.EmptyScreen
import com.owlynights.mihonlift.ui.manga.splitChapterName
import com.owlynights.mihonlift.work.UpscaleWorker
import com.owlynights.mihonlift.work.WorkScheduler
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun QueueScreen(container: AppContainer, modifier: Modifier) {
    val context = container.context
    val scope = rememberCoroutineScope()
    val queue by container.db.chapters().observeQueue().collectAsStateWithLifecycle(initialValue = emptyList())
    val progress by container.progress.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val work by remember { WorkScheduler.observeUpscale(context) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val state = work.firstOrNull { !it.state.isFinished }?.state
    val running = state == WorkInfo.State.RUNNING
    val waiting = state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED

    // Progress within the current page. Never moves backwards on the same page, so the bar
    // only goes forward; it restarts at 0 when the next page begins.
    var enginePercent by remember { mutableIntStateOf(0) }
    var percentPage by remember { mutableStateOf<Pair<String?, Int>?>(null) }
    LaunchedEffect(running) {
        while (running) {
            val p = container.progress.value
            val key = p.chapterPath to p.page
            val now = UpscaleEngine.progressPercent()
            enginePercent = if (key == percentPage) maxOf(enginePercent, now) else now
            percentPage = key
            delay(250)
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.queue_title)) },
                actions = {
                    if (queue.any { it.status == ChapterStatus.PENDING }) {
                        IconButton(onClick = { scope.launch { container.clearQueue() } }) { Icon(Icons.Outlined.ClearAll, stringResource(R.string.queue_clear)) }
                    }
                },
            )
        },
        floatingActionButton = {
            if (queue.isNotEmpty()) {
                if (running || waiting) {
                    ExtendedFloatingActionButton(
                        text = { Text(stringResource(R.string.action_pause)) },
                        icon = { Icon(Icons.Outlined.Pause, null) },
                        onClick = { WorkScheduler.pause(context) },
                    )
                } else {
                    ExtendedFloatingActionButton(
                        text = { Text(stringResource(R.string.action_resume)) },
                        icon = { Icon(Icons.Outlined.PlayArrow, null) },
                        onClick = { WorkScheduler.startUpscale(context, settings) },
                    )
                }
            }
        },
    ) { padding ->
        if (queue.isEmpty()) {
            EmptyScreen(
                Icons.AutoMirrored.Outlined.PlaylistAdd,
                stringResource(R.string.queue_empty),
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 88.dp)) {
            item(key = "status") {
                StatusCard(
                    running = running && progress.running,
                    waiting = waiting,
                    progress = progress,
                    enginePercent = enginePercent,
                    settings = settings,
                    onStartNow = { scope.launch { WorkScheduler.startNow(context, settings) } },
                    onSkipWait = { container.skipSettleWait() },
                    onIgnoreHeat = { container.ignoreHeatForThisRun() },
                )
            }
            items(queue, key = { it.relPath }) { ch ->
                val (title, _) = splitChapterName(ch.name)
                ListItem(
                    headlineContent = { Text(ch.manga, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (ch.status == ChapterStatus.RUNNING && progress.chapterPath == ch.relPath && progress.pageTotal > 0) {
                                LinearProgressIndicator(
                                    progress = { (progress.page + enginePercent / 100f) / progress.pageTotal },
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                )
                            }
                        }
                    },
                    trailingContent = {
                        if (ch.status == ChapterStatus.PENDING) {
                            IconButton(onClick = { scope.launch { container.dequeue(listOf(ch)) } }) { Icon(Icons.Outlined.Close, stringResource(R.string.action_remove)) }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusCard(
    running: Boolean,
    waiting: Boolean,
    progress: com.owlynights.mihonlift.UpscaleProgress,
    enginePercent: Int,
    settings: AppSettings,
    onStartNow: () -> Unit,
    onSkipWait: () -> Unit,
    onIgnoreHeat: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val engine by UpscaleEngine.status.collectAsStateWithLifecycle()
    val modelDownloads by ModelStore.progress.collectAsStateWithLifecycle()
    Card(
        Modifier.fillMaxWidth().padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp)) {
            when {
                running -> {
                    val pausedText = when {
                        progress.hot -> stringResource(R.string.queue_paused_hot)
                        progress.settling -> stringResource(R.string.queue_settle_wait, progress.settleSecondsLeft / 60, progress.settleSecondsLeft % 60)
                        else -> progress.pausedReason
                    }
                    pausedText?.let {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val hot = progress.hot
                            Icon(if (hot) Icons.Outlined.Thermostat else Icons.Outlined.HourglassTop, null, tint = if (hot) cs.error else cs.primary)
                            Text(it, color = if (hot) cs.error else cs.primary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp).weight(1f))
                        }
                        if (progress.settling) {
                            Text(
                                stringResource(R.string.queue_settle_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            FilledTonalButton(onClick = onSkipWait, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.action_start_now)) }
                        }
                        if (progress.hot) {
                            Text(
                                stringResource(R.string.queue_hot_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            FilledTonalButton(onClick = onIgnoreHeat, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.queue_continue_anyway)) }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(progress.manga.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(splitChapterName(progress.chapter.orEmpty()).first, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(12.dp))
                    val total = progress.pageTotal
                    if (total > 0) {
                        LinearProgressIndicator(progress = { (progress.page + enginePercent / 100f) / total }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        val remaining = (total - progress.page).coerceAtLeast(0)
                        val eta = if (progress.avgPageMillis > 0) " · " + stringResource(R.string.queue_eta, UpscaleWorker.formatEta(remaining * progress.avgPageMillis)) else ""
                        val pct = if (pausedText == null) " ($enginePercent%)" else ""
                        Text(stringResource(R.string.queue_page_of, progress.page + 1, total) + pct + eta, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Text(
                        stringResource(R.string.queue_chapter_of, progress.chaptersDone + 1, progress.chaptersTotal.coerceAtLeast(1)) +
                            (if (progress.avgPageMillis > 0) " · " + stringResource(R.string.queue_seconds_per_page, progress.avgPageMillis / 1000.0) else "") +
                            // relPath is "source/manga/chapter": the running chapter's manga may have its own model.
                            " · ${settings.forManga(progress.chapterPath?.substringBeforeLast('/') ?: "").configSummary(LocalContext.current)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    val download = modelDownloads.values.firstOrNull()
                    Text(
                        if (download != null) {
                            stringResource(R.string.queue_downloading_model, download.name, formatBytes(download.done), formatBytes(download.total))
                        } else if (engine.preparingNpu) {
                            stringResource(R.string.queue_preparing_npu, engine.backendLabel(LocalContext.current))
                        } else {
                            stringResource(R.string.queue_running_on, engine.backendLabel(LocalContext.current)) +
                                (engine.noteText(LocalContext.current)?.let { " · $it" } ?: "")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (download != null || engine.preparingNpu) cs.primary else cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                waiting -> {
                    val reasons = buildList {
                        if (settings.requireCharging) add(stringResource(R.string.queue_reason_charging))
                        if (settings.requireBatteryNotLow) add(stringResource(R.string.queue_reason_battery))
                        if (settings.requireDeviceIdle) add(stringResource(R.string.queue_reason_idle))
                    }
                    Text(stringResource(R.string.queue_waiting_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (reasons.isEmpty()) stringResource(R.string.queue_starting_soon) else stringResource(R.string.queue_runs_when, reasons.joinToString(", ")),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    FilledTonalButton(onClick = onStartNow, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.action_start_now)) }
                }
                else -> {
                    Text(stringResource(R.string.queue_paused_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.queue_paused_hint), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}
