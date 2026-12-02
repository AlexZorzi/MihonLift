package com.owlynights.mihonlift.ui.library

import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.ui.components.Badge
import com.owlynights.mihonlift.ui.components.DisplayStatus
import com.owlynights.mihonlift.ui.components.EmptyScreen
import com.owlynights.mihonlift.ui.components.displayStatus
import com.owlynights.mihonlift.storage.ImageFiles
import kotlinx.coroutines.launch

data class MangaItem(val source: String, val manga: String, val chapters: List<ChapterEntity>, val hash: String) {
    val key get() = "$source/$manga"
    private val statuses = chapters.map { it.displayStatus() }
    val total get() = chapters.size
    val upscaled get() = statuses.count { it == DisplayStatus.DONE || it == DisplayStatus.SKIPPED }
    val remaining get() = statuses.count { it == DisplayStatus.NEW || it == DisplayStatus.FAILED || it == DisplayStatus.EXCLUDED }
    val active get() = statuses.any { it == DisplayStatus.RUNNING || it == DisplayStatus.QUEUED }
    val lastModified get() = chapters.maxOfOrNull { it.lastModified } ?: 0L
}

fun groupManga(chapters: List<ChapterEntity>, s: AppSettings): List<MangaItem> =
    chapters.groupBy { it.source to it.manga }
        .map { (k, v) -> MangaItem(k.first, k.second, v, s.forManga("${k.first}/${k.second}").configHash) }
        .sortedWith { a, b -> ImageFiles.compareNatural(a.manga, b.manga) }

@Composable
fun LibraryScreen(container: AppContainer, modifier: Modifier, onOpenManga: (String, String) -> Unit, onModels: () -> Unit) {
    val scope = rememberCoroutineScope()
    val chapters by container.db.chapters().observeAll().collectAsStateWithLifecycle(initialValue = null)
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val scan by container.scan.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var savedTab by rememberSaveable { mutableStateOf(0) }

    val all = remember(chapters, settings) { groupManga(chapters.orEmpty(), settings) }
    val sources = remember(all) { all.map { it.source }.distinct().sorted() }
    val tabs = if (sources.size > 1) listOf(stringResource(R.string.library_all_sources)) + sources else emptyList()
    // One page per tab: swipe left / right to switch, like Mihon's library.
    val pager = rememberPagerState(initialPage = savedTab) { tabs.size.coerceAtLeast(1) }
    val tab = pager.currentPage.coerceAtMost((tabs.size - 1).coerceAtLeast(0))
    LaunchedEffect(pager.currentPage) { savedTab = pager.currentPage }
    fun itemsOn(page: Int) = all
        .filter { tabs.isEmpty() || page == 0 || it.source == tabs.getOrNull(page) }
        .filter { query.isBlank() || it.manga.contains(query, ignoreCase = true) }
    val visible = itemsOn(tab)

    LaunchedEffect(scan.error) { scan.error?.let { snackbar.showSnackbar(it) } }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        if (searching) {
                            TextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text(stringResource(R.string.library_search_hint)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.tab_library))
                                if (all.isNotEmpty()) {
                                    Box(Modifier.padding(start = 8.dp)) {
                                        Badge("${all.size}", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                                    }
                                }
                            }
                        }
                    },
                    navigationIcon = {
                        if (searching) {
                            IconButton(onClick = {
                                searching = false
                                query = ""
                            }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.library_close_search)) }
                        }
                    },
                    actions = {
                        if (searching) {
                            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, stringResource(R.string.action_clear)) }
                        } else {
                            IconButton(onClick = { searching = true }) { Icon(Icons.Outlined.Search, stringResource(R.string.action_search)) }
                            IconButton(onClick = { scope.launch { container.scanNow() } }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.library_update)) }
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.action_more)) }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.library_upscale_all)) },
                                        leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) },
                                        onClick = {
                                            menu = false
                                            scope.launch {
                                                val targets = visible.flatMap { m -> m.chapters.filter { it.displayStatus() in setOf(DisplayStatus.NEW, DisplayStatus.FAILED, DisplayStatus.EXCLUDED) } }
                                                val n = container.enqueue(targets)
                                                snackbar.showSnackbar(if (n > 0) res.getQuantityString(R.plurals.chapters_queued, n, n) else res.getString(R.string.library_nothing_to_upscale))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
                if (tabs.isNotEmpty()) {
                    PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                        tabs.forEachIndexed { i, t ->
                            Tab(selected = tab == i, onClick = { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(t, maxLines = 1) })
                        }
                    }
                }
                if (scan.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (settings.modelsNotice) {
                    ModelsNotice(
                        settings,
                        onOpen = {
                            scope.launch { container.settings.dismissModelsNotice() }
                            onModels()
                        },
                        onDismiss = { scope.launch { container.settings.dismissModelsNotice() } },
                    )
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = scan.scanning,
            onRefresh = { scope.launch { container.scanNow() } },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            when {
                chapters == null -> Unit
                all.isEmpty() -> EmptyScreen(
                    Icons.Outlined.CollectionsBookmark,
                    stringResource(if (scan.scanning) R.string.library_scanning else R.string.library_empty),
                )
                else -> HorizontalPager(pager, modifier = Modifier.fillMaxSize(), key = { tabs.getOrNull(it) ?: it }) { page ->
                    val items = itemsOn(page)
                    if (items.isEmpty()) {
                        EmptyScreen(Icons.Outlined.Search, stringResource(R.string.library_no_results))
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(112.dp),
                            contentPadding = PaddingValues(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(items, key = { it.key }) { m ->
                                MangaCover(container, m, onClick = { onOpenManga(m.source, m.manga) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun rememberCover(container: AppContainer, mangaKey: String, chapters: List<ChapterEntity>): ImageBitmap? {
    val cover by produceState<ImageBitmap?>(null, mangaKey) { value = container.covers.cover(mangaKey, chapters) }
    return cover
}

/** Mihon "compact grid" item: cover, gradient, title at the bottom, count badges top-left. */
@Composable
private fun MangaCover(container: AppContainer, m: MangaItem, onClick: () -> Unit) {
    val cover = rememberCover(container, m.key, m.chapters)
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(8.dp))
            .background(cs.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        if (cover != null) {
            Image(cover, m.manga, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.ImageNotSupported, null, tint = cs.onSurfaceVariant.copy(alpha = 0.4f), modifier = Modifier.align(Alignment.Center))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxSize(0.45f)
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))),
        )
        Text(
            m.manga,
            color = Color.White,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
        )
        Row(Modifier.align(Alignment.TopStart).padding(4.dp)) {
            if (m.upscaled > 0) {
                Badge("${m.upscaled}", cs.tertiary, cs.onTertiary, RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = if (m.remaining > 0) 0.dp else 4.dp, bottomEnd = if (m.remaining > 0) 0.dp else 4.dp))
            }
            if (m.remaining > 0) {
                Badge("${m.remaining}", cs.primary, cs.onPrimary, RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp, topStart = if (m.upscaled > 0) 0.dp else 4.dp, bottomStart = if (m.upscaled > 0) 0.dp else 4.dp))
            }
        }
        if (m.active) {
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                Icon(Icons.Outlined.AutoAwesome, stringResource(R.string.status_upscaling), tint = Color.White, modifier = Modifier.background(cs.primary, RoundedCornerShape(50)).padding(3.dp))
            }
        }
    }
}

/**
 * Shown once after updating from 1.0.1: only Real-CUGAN SE is built in now. Names the models this
 * user's settings use that aren't downloaded yet.
 */
@Composable
private fun ModelsNotice(settings: AppSettings, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val needed = remember(settings) {
        (settings.neededModels + settings.mangaOverrides.values.map { it.model })
            .distinct().filterNot { it.isAvailable(ctx) }
    }
    androidx.compose.material3.Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.models_notice_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.models_notice_text), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            if (needed.isNotEmpty()) {
                Text(
                    stringResource(R.string.models_notice_needed, needed.joinToString { it.label }),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
                androidx.compose.material3.TextButton(onClick = onOpen) { Text(stringResource(R.string.models_notice_open)) }
            }
        }
    }
}
