package com.owlynights.mihonlift.ui.compare

import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.storage.ChapterIo
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.formatBytes
import com.owlynights.mihonlift.ui.manga.splitChapterName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

private data class Loaded(val bitmap: Bitmap?, val width: Int, val height: Int, val bytes: Int)

/** Never null once loading finished: a missing or undecodable page has a null bitmap. */
private fun decodeForDisplay(bytes: ByteArray?, maxWidth: Int = 2400): Loaded {
    bytes ?: return Loaded(null, 0, 0, 0)
    var w = 0
    var h = 0
    val bmp = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
            w = info.size.width
            h = info.size.height
            if (w > maxWidth) d.setTargetSize(maxWidth, (h.toLong() * maxWidth / w).toInt().coerceAtLeast(1))
            // Tall webtoon strips: keep the bitmap within what a Canvas can draw.
            val th = if (w > maxWidth) h.toLong() * maxWidth / w else h.toLong()
            if (th > 8000) d.setTargetSize((w.toLong() * 8000 / h).toInt().coerceAtLeast(1), 8000)
        }
    }.getOrNull()
    return Loaded(bmp, w, h, bytes.size)
}

@Composable
fun CompareScreen(container: AppContainer, relPath: String, onBack: () -> Unit) {
    val chapter by remember(relPath) { container.db.chapters().observe(relPath) }
        .collectAsStateWithLifecycle(initialValue = null)
    // Reopen when the chapter changes on disk (an upscale finished, a restore, a re-download), not on
    // every progress update of the row.
    val previewKey = chapter?.let { Triple(it.relPath, it.status, it.fingerprint) }
    val preview by produceState<ChapterIo.Preview?>(null, previewKey) {
        val ch = chapter ?: return@produceState
        value = withContext(Dispatchers.IO) { runCatching { container.chapterIo()?.openPreview(ch, container.settings.current().forManga(ch.mangaKey).configHash) }.getOrNull() }
    }
    // While this chapter is being upscaled, reload the visible page each time a page finishes.
    val progress by container.progress.collectAsStateWithLifecycle()
    val tick = if (progress.chapterPath == relPath) progress.pagesThisRun else -1
    // Capture the instance: reading `preview` inside onDispose would see the *new* value and close
    // the preview that was just opened (CBZ zips closed, temp copies deleted, every page blank).
    DisposableEffect(preview) {
        val opened = preview
        onDispose { opened?.close() }
    }
    var showOriginal by remember { mutableStateOf(false) }
    val pages = preview?.pages.orEmpty()
    val pager = rememberPagerState { pages.size }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(chapter?.let { splitChapterName(it.name).first } ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (pages.isNotEmpty()) {
                            Text(stringResource(R.string.queue_page_of, pager.currentPage + 1, pages.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = { BackButton(onBack) },
            )
        },
        bottomBar = {
            BottomAppBar {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    SegmentedButton(selected = showOriginal, onClick = { showOriginal = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text(stringResource(R.string.compare_original)) }
                    SegmentedButton(selected = !showOriginal, onClick = { showOriginal = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text(stringResource(R.string.compare_upscaled)) }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val p = preview
            when {
                chapter == null || p == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                pages.isEmpty() -> Text(stringResource(R.string.compare_no_pages), Modifier.align(Alignment.Center))
                else -> HorizontalPager(state = pager, beyondViewportPageCount = 0, modifier = Modifier.fillMaxSize()) { index ->
                    val original by produceState<Loaded?>(null, p, index) { value = withContext(Dispatchers.IO) { decodeForDisplay(p.original(index)) } }
                    val current by produceState<Loaded?>(null, p, index, tick) { value = withContext(Dispatchers.IO) { decodeForDisplay(p.current(index)) } }
                    val pending by produceState(false, p, index, tick) { value = withContext(Dispatchers.IO) { p.pending(index) } }
                    ComparePage(original, current, showOriginal, pending, onToggle = { showOriginal = !showOriginal })
                }
            }
        }
    }
}

@Composable
private fun ComparePage(original: Loaded?, current: Loaded?, showOriginal: Boolean, pending: Boolean, onToggle: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    val shown = if (showOriginal) original else current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            val notAvailable = stringResource(R.string.compare_not_available)
            fun describe(l: Loaded?) = when {
                l == null -> "…"
                l.bitmap == null -> notAvailable
                else -> "${l.width}×${l.height} · ${formatBytes(l.bytes.toLong())}"
            }
            val o = describe(original)
            val c = if (pending) stringResource(R.string.compare_pending_short) else describe(current)
            Text("$o  →  $c", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1f) 1f else 2.5f
                            offset = Offset.Zero
                        },
                        // Tap flips between the original and the upscaled page.
                        onTap = { onToggle() },
                    )
                }
                // Pan only while zoomed in: otherwise one-finger drags must reach the pager.
                .transformable(state, canPan = { scale > 1f }),
            contentAlignment = Alignment.Center,
        ) {
            when {
                // Being upscaled and not done yet: the file still holds the old page, don't show it as the result.
                !showOriginal && pending -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.HourglassEmpty, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
                    Text(
                        stringResource(R.string.compare_pending_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        stringResource(R.string.compare_pending_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                shown == null -> CircularProgressIndicator()
                shown.bitmap == null -> Icon(Icons.Outlined.BrokenImage, stringResource(R.string.compare_not_available), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Image(
                    bitmap = shown.bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                )
            }
        }
    }
}
