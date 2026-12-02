package com.owlynights.mihonlift.ui.manga

import com.owlynights.mihonlift.engine.ModelStore
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncDisabled
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.data.ChapterType
import com.owlynights.mihonlift.storage.ImageFiles
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.ChapterStatusIcon
import com.owlynights.mihonlift.ui.components.DisplayStatus
import com.owlynights.mihonlift.ui.components.displayStatus
import com.owlynights.mihonlift.ui.components.formatBytes
import com.owlynights.mihonlift.ui.components.label
import com.owlynights.mihonlift.ui.library.rememberCover
import kotlinx.coroutines.launch
import androidx.compose.material3.RadioButton
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableIntStateOf
import com.owlynights.mihonlift.data.MangaOverride
import com.owlynights.mihonlift.engine.UpscaleModel

/** Mihon names chapter dirs "<scanlator>_<chapter name>" and replaces ':' with '_'. */
fun splitChapterName(dirName: String): Pair<String, String?> {
    val i = dirName.indexOf('_')
    if (i > 0) {
        val prefix = dirName.substring(0, i)
        val looksLikeChapter = Regex("^(ch|chapter|chap|vol|volume|ep|episode|#|\\d)", RegexOption.IGNORE_CASE).containsMatchIn(prefix)
        if (!looksLikeChapter) return prettify(dirName.substring(i + 1)) to prefix
    }
    return prettify(dirName) to null
}

private fun prettify(s: String) = s.replace(Regex("_ "), ": ").replace(Regex("_[0-9a-f]{6}$"), "")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MangaScreen(container: AppContainer, source: String, manga: String, onBack: () -> Unit, onCompare: (String) -> Unit, onModels: () -> Unit) {
    val scope = rememberCoroutineScope()
    val chaptersRaw by container.db.chapters().observeManga(source, manga).collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val progress by container.progress.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    var selection by remember { mutableStateOf(setOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf<List<ChapterEntity>?>(null) }
    val mangaKey = "$source/$manga"
    // This manga's own model when set: new chapters are upscaled with it.
    val mangaSettings = settings.forManga(mangaKey)
    val excluded = settings.isExcluded(source, mangaKey)
    var editModel by remember { mutableStateOf(false) }

    val chapters = remember(chaptersRaw) { chaptersRaw.sortedWith { a, b -> ImageFiles.compareNatural(b.name, a.name) } }
    val todo = chapters.filter { it.displayStatus() in setOf(DisplayStatus.NEW, DisplayStatus.FAILED, DisplayStatus.RESTORED, DisplayStatus.EXCLUDED) }
    val selected = chapters.filter { it.relPath in selection }
    val selecting = selection.isNotEmpty()
    BackHandler(selecting) { selection = emptySet() }

    fun enqueue(list: List<ChapterEntity>, force: Boolean = false) = scope.launch {
        val n = container.enqueue(list, force)
        snackbar.showSnackbar(if (n > 0) res.getQuantityString(R.plurals.chapters_queued, n, n) else res.getString(R.string.manga_up_to_date))
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (selecting) {
                TopAppBar(
                    title = { Text("${selection.size}") },
                    navigationIcon = { IconButton(onClick = { selection = emptySet() }) { Icon(Icons.Outlined.Close, stringResource(R.string.action_cancel)) } },
                    actions = {
                        IconButton(onClick = { selection = chapters.map { it.relPath }.toSet() }) { Icon(Icons.Outlined.SelectAll, stringResource(R.string.action_select_all)) }
                        IconButton(onClick = { selection = chapters.map { it.relPath }.toSet() - selection }) { Icon(Icons.Outlined.FlipToBack, stringResource(R.string.action_invert_selection)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
            } else {
                TopAppBar(
                    title = { Text(manga, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { BackButton(onBack) },
                    scrollBehavior = scrollBehavior,
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.action_more)) }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.manga_upscale_all_again)) }, onClick = {
                                    menu = false
                                    enqueue(chapters, force = true)
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.manga_restore_all)) }, onClick = {
                                    menu = false
                                    confirmRestore = chapters.filter { it.hasBackup || it.displayStatus() == DisplayStatus.DONE }
                                })
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (selecting) {
                BottomAppBar {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        SelectionAction(Icons.Outlined.AutoAwesome, stringResource(R.string.action_upscale)) {
                            enqueue(selected, force = true)
                            selection = emptySet()
                        }
                        SelectionAction(Icons.Outlined.PlaylistRemove, stringResource(R.string.action_dequeue)) {
                            scope.launch { container.dequeue(selected) }
                            selection = emptySet()
                        }
                        SelectionAction(Icons.Outlined.Restore, stringResource(R.string.action_restore)) {
                            confirmRestore = selected
                            selection = emptySet()
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (!selecting && todo.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    text = { Text(stringResource(R.string.action_upscale)) },
                    icon = { Icon(Icons.Outlined.AutoAwesome, null) },
                    onClick = { enqueue(todo) },
                )
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 88.dp)) {
            item(key = "header") {
                MangaHeader(container, source, manga, chapters, mangaSettings, overridden = settings.hasOverride(mangaKey))
            }
            item(key = "actions") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    HeaderAction(
                        icon = if (excluded) Icons.Outlined.SyncDisabled else Icons.Outlined.Sync,
                        label = stringResource(if (excluded) R.string.manga_auto_off else R.string.manga_auto_on),
                        active = !excluded,
                    ) { scope.launch { container.settings.setMangaExcluded(mangaKey, !excluded) } }
                    HeaderAction(Icons.Outlined.AutoAwesome, stringResource(R.string.action_upscale), active = todo.isNotEmpty()) { enqueue(todo) }
                    HeaderAction(Icons.Outlined.Tune, stringResource(R.string.manga_model), active = settings.hasOverride(mangaKey)) { editModel = true }
                    HeaderAction(Icons.Outlined.Restore, stringResource(R.string.action_restore), active = chapters.any { it.hasBackup }) {
                        confirmRestore = chapters.filter { it.hasBackup }
                    }
                }
            }
            item(key = "count") {
                Text(
                    pluralStringResource(R.plurals.chapter_count, chapters.size, chapters.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(chapters, key = { it.relPath }) { ch ->
                val st = ch.displayStatus()
                val runningProgress = if (progress.chapterPath == ch.relPath && progress.pageTotal > 0) {
                    progress.page.toFloat() / progress.pageTotal
                } else {
                    null
                }
                ChapterRow(
                    chapter = ch,
                    status = st,
                    progress = runningProgress,
                    progressText = if (runningProgress != null) stringResource(R.string.manga_page_progress, progress.page + 1, progress.pageTotal) else null,
                    selected = ch.relPath in selection,
                    onClick = {
                        if (selecting) selection = selection.toggle(ch.relPath) else onCompare(ch.relPath)
                    },
                    onLongClick = { selection = selection.toggle(ch.relPath) },
                    onUpscale = { enqueue(listOf(ch), force = st == DisplayStatus.DONE || st == DisplayStatus.SKIPPED) },
                    onDequeue = { scope.launch { container.dequeue(listOf(ch)) } },
                    onRestore = { confirmRestore = listOf(ch) },
                    onCompare = { onCompare(ch.relPath) },
                )
            }
        }
    }

    if (editModel) {
        MangaModelDialog(
            defaults = settings,
            current = settings.mangaOverrides[mangaKey],
            onDismiss = { editModel = false },
            onModels = {
                editModel = false
                onModels()
            },
            onSave = { o ->
                editModel = false
                scope.launch {
                    container.settings.setMangaOverride(mangaKey, o)
                    snackbar.showSnackbar(if (o == null) res.getString(R.string.manga_model_default_set) else res.getString(R.string.manga_model_set, o.model.label))
                }
            },
        )
    }

    confirmRestore?.let { list ->
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            title = { Text(stringResource(R.string.restore_confirm_title)) },
            text = { Text(pluralStringResource(R.plurals.restore_confirm_text, list.size, list.size)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = null
                    scope.launch {
                        val r = container.restore(list)
                        snackbar.showSnackbar(
                            if (r.failed == 0) res.getQuantityString(R.plurals.chapters_restored, r.chapters, r.chapters) else res.getString(R.string.restore_partial, r.chapters, r.failed, r.firstError ?: ""),
                        )
                    }
                }) { Text(stringResource(R.string.action_restore)) }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun Set<String>.toggle(v: String) = if (v in this) this - v else this + v

/**
 * Pick the model for one manga, or go back to the default. Chapters already upscaled with other
 * settings then show as outdated, like after changing the default.
 */
@Composable
private fun MangaModelDialog(defaults: AppSettings, current: MangaOverride?, onDismiss: () -> Unit, onModels: () -> Unit, onSave: (MangaOverride?) -> Unit) {
    var useDefault by remember { mutableStateOf(current == null) }
    var model by remember { mutableStateOf(current?.model ?: defaults.model) }
    var scale by remember { mutableIntStateOf(current?.scale ?: defaults.engineConfig.effectiveScale) }
    var noise by remember { mutableIntStateOf(current?.noise ?: defaults.engineConfig.effectiveNoise) }
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.manga_model_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(
                    Modifier.fillMaxWidth().clickable { useDefault = true }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = useDefault, onClick = { useDefault = true })
                    Column {
                        Text(stringResource(R.string.manga_model_default))
                        Text(defaults.configSummary(LocalContext.current), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
                // Built-in and downloaded models (and this manga's model, even if it was deleted).
                val ctx = LocalContext.current
                val modelsVersion by ModelStore.version.collectAsStateWithLifecycle()
                val available = remember(modelsVersion) { UpscaleModel.entries.filter { it.isAvailable(ctx) } }
                (available + listOfNotNull(current?.model)).distinct().forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            useDefault = false
                            if (m != model) {
                                model = m
                                scale = m.effectiveScale(scale)
                                noise = m.defaultNoise
                            }
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = !useDefault && model == m, onClick = null)
                        Column {
                            Text(if (m in available) m.label else "${m.label} ${stringResource(R.string.models_not_downloaded_suffix)}")
                            Text(stringResource(m.descriptionRes), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                    }
                }
                androidx.compose.material3.TextButton(onClick = onModels) { Text(stringResource(R.string.models_get_more)) }
                if (!useDefault) {
                    Text(stringResource(R.string.setting_scale), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        model.scales.forEach { sc ->
                            FilterChip(selected = model.effectiveScale(scale) == sc, onClick = { scale = sc }, label = { Text("${sc}x") })
                        }
                    }
                    if (model.noiseLevels.isNotEmpty()) {
                        Text(stringResource(R.string.setting_denoise), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                        val effective = model.effectiveNoise(model.effectiveScale(scale), noise)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            model.noiseLevels.forEach { (v, label) ->
                                FilterChip(selected = effective == v, onClick = { noise = v }, label = { Text(stringResource(label)) })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(if (useDefault) null else MangaOverride(model, model.effectiveScale(scale), model.effectiveNoise(model.effectiveScale(scale), noise)))
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun MangaHeader(container: AppContainer, source: String, manga: String, chapters: List<ChapterEntity>, settings: AppSettings, overridden: Boolean) {
    val cover = rememberCover(container, "$source/$manga", chapters)
    val cs = MaterialTheme.colorScheme
    val done = chapters.count { it.displayStatus() == DisplayStatus.DONE }
    val before = chapters.sumOf { it.bytesBefore }
    val after = chapters.sumOf { it.bytesAfter }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
        Box(
            Modifier
                .width(100.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(cs.surfaceVariant),
        ) {
            if (cover != null) {
                Image(cover, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Outlined.ImageNotSupported, null, modifier = Modifier.align(Alignment.Center), tint = cs.onSurfaceVariant.copy(alpha = 0.4f))
            }
        }
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(manga, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(source, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.manga_upscaled_count, done, chapters.size), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            if (after > 0) {
                Text("${formatBytes(before)} → ${formatBytes(after)}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Text(
                settings.configSummary(LocalContext.current) + if (overridden) " " + stringResource(R.string.manga_override_suffix) else "",
                style = MaterialTheme.typography.bodySmall,
                color = cs.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun HeaderAction(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    TextButton(onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = color)
            Text(label, style = MaterialTheme.typography.labelMedium, color = color, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun SelectionAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChapterRow(
    chapter: ChapterEntity,
    status: DisplayStatus,
    progress: Float?,
    progressText: String?,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onUpscale: () -> Unit,
    onDequeue: () -> Unit,
    onRestore: () -> Unit,
    onCompare: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val (title, scanlator) = remember(chapter.name) { splitChapterName(chapter.name) }
    var menu by remember { mutableStateOf(false) }
    val faded = status == DisplayStatus.GONE
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) cs.secondaryContainer.copy(alpha = 0.6f) else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (faded) cs.onSurface.copy(alpha = 0.38f) else cs.onSurface,
            )
            val parts = buildList {
                add(progressText ?: status.label())
                val pages = if (chapter.pageCount > 0) chapter.pageCount else chapter.pagesDone + chapter.pagesSkipped
                if (pages > 0) add(pluralStringResource(R.plurals.page_count, pages, pages))
                // Stopped part way: a folder chapter keeps the pages it finished.
                if (chapter.type == ChapterType.FOLDER && chapter.pagesDone > 0 && status in setOf(DisplayStatus.NEW, DisplayStatus.EXCLUDED, DisplayStatus.FAILED)) {
                    add(stringResource(R.string.chapter_pages_upscaled, chapter.pagesDone))
                }
                add(if (chapter.type == ChapterType.CBZ) "CBZ" else stringResource(R.string.chapter_type_folder))
                scanlator?.let { add(it) }
            }
            Text(
                parts.joinToString(" • "),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (chapter.bytesAfter > 0 && status == DisplayStatus.DONE) {
                Text(
                    stringResource(R.string.chapter_pages_upscaled, chapter.pagesDone) +
                        (if (chapter.pagesSkipped > 0) ", " + stringResource(R.string.chapter_pages_skipped, chapter.pagesSkipped) else "") +
                        " • ${formatBytes(chapter.bytesBefore)} → ${formatBytes(chapter.bytesAfter)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The model this chapter was upscaled with (it keeps it when the manga's model changes).
            if (status == DisplayStatus.DONE) chapter.configSummary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            chapter.lastError?.takeIf { status == DisplayStatus.FAILED || status == DisplayStatus.GONE || status == DisplayStatus.DONE }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = if (status == DisplayStatus.FAILED) cs.error else cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { ChapterStatusIcon(status, progress) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                when (status) {
                    DisplayStatus.QUEUED -> DropdownMenuItem(text = { Text(stringResource(R.string.action_remove_from_queue)) }, leadingIcon = { Icon(Icons.Outlined.PlaylistRemove, null) }, onClick = {
                        menu = false
                        onDequeue()
                    })
                    DisplayStatus.RUNNING, DisplayStatus.GONE -> Unit
                    else -> DropdownMenuItem(
                        text = { Text(stringResource(if (status == DisplayStatus.DONE || status == DisplayStatus.SKIPPED) R.string.action_upscale_again else R.string.action_upscale)) },
                        leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) },
                        onClick = {
                            menu = false
                            onUpscale()
                        },
                    )
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.action_compare)) }, leadingIcon = { Icon(Icons.Outlined.Compare, null) }, onClick = {
                    menu = false
                    onCompare()
                })
                if (status != DisplayStatus.RUNNING && (chapter.hasBackup || status == DisplayStatus.DONE)) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_restore_originals)) }, leadingIcon = { Icon(Icons.Outlined.Restore, null) }, onClick = {
                        menu = false
                        onRestore()
                    })
                }
            }
        }
    }
}
