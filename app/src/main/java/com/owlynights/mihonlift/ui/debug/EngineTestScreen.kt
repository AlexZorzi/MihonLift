package com.owlynights.mihonlift.ui.debug

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.BuildConfig
import com.owlynights.mihonlift.engine.DeviceNpu
import com.owlynights.mihonlift.engine.EngineConfig
import com.owlynights.mihonlift.engine.NpuModels
import com.owlynights.mihonlift.engine.ProcessingBackend
import com.owlynights.mihonlift.engine.UpscaleEngine
import com.owlynights.mihonlift.engine.UpscaleModel
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.ListPreference
import com.owlynights.mihonlift.ui.components.PreferenceHeader
import com.owlynights.mihonlift.ui.components.SliderPreference
import com.owlynights.mihonlift.ui.components.TextPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged

/** Processor choices of the engine test: the real backends plus a debug-only LiteRT CPU run. */
private sealed interface TestProcessor {
    val label: String

    data class Backend(val backend: ProcessingBackend, override val label: String) : TestProcessor

    /** Debug builds: the LiteRT NPU code path (LiteRT C API + NPU tiling) executed on the CPU. */
    data object LiteRtCpu : TestProcessor {
        override val label = "LiteRT NPU path on CPU (debug)"
    }
}

private val precisionLabels = listOf(0 to "FP16 (fast)", 1 to "FP32 (exact, slower)", 3 to "BF16")

private data class TestRun(val title: String, val detail: String, val ok: Boolean)

/** One cell of the model comparison. */
private data class ModelResult(val title: String, val detail: String, val bitmap: Bitmap?)

/** Sample page in debug builds only (app/src/debug/assets); release builds start with no image. */
private const val SAMPLE_ASSET = "engine-test/test.jpg"

/** Longest side of the center crop the comparison runs on (keeps 5 models x 4x within memory). */
private const val COMPARE_CROP = 1024

/**
 * Saves [bitmap] as a lossless PNG to Pictures/MihonLift through MediaStore (no permission needed
 * on Android 10+). Returns where it went, for the snackbar.
 */
private suspend fun saveToPictures(context: Context, bitmap: Bitmap, name: String): String = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MihonLift")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: error("Could not create the image file")
    try {
        val ok = resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false
        check(ok) { "Could not write the image" }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    "Pictures/MihonLift/$name.png"
}

/**
 * Engine playground: pick an image and any processor / model / scale / denoise / precision / tile
 * size, independent of the saved settings, then compare and time the result.
 */
@Composable
fun EngineTestScreen(container: AppContainer, onBack: () -> Unit) {
    val context = container.context
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val engine by UpscaleEngine.status.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf<Bitmap?>(null) }
    /** True while [input] is the bundled sample page (debug builds), not one the user picked. */
    var inputIsSample by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf<Bitmap?>(null) }
    /** File name for [output]: the model and scale it was made with. */
    var outputName by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var percent by remember { mutableIntStateOf(0) }
    var showOutput by remember { mutableStateOf(true) }
    val runs = remember { mutableStateListOf<TestRun>() }

    var deviceNpu by remember { mutableStateOf<DeviceNpu?>(null) }

    // Test options; start from the saved settings.
    var loaded by remember { mutableStateOf(false) }
    var processor by remember { mutableStateOf<TestProcessor>(TestProcessor.Backend(ProcessingBackend.AUTO, "Automatic")) }
    var model by remember { mutableStateOf(UpscaleModel.REAL_CUGAN_SE) }
    var scale by remember { mutableIntStateOf(2) }
    var noise by remember { mutableIntStateOf(UpscaleModel.REAL_CUGAN_SE.defaultNoise) }
    var precision by remember { mutableIntStateOf(0) }
    var tileSize by remember { mutableIntStateOf(128) }

    suspend fun resetFromSettings() {
        val s = container.settings.current()
        model = s.model
        scale = s.engineConfig.effectiveScale
        noise = s.engineConfig.effectiveNoise
        precision = s.precision
        tileSize = s.tileSize
        processor = TestProcessor.Backend(s.backend, s.backend.label)
    }

    LaunchedEffect(Unit) {
        // Debug builds ship a sample page (app/src/debug/assets): start with it so a test is one tap.
        if (input == null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open(SAMPLE_ASSET).use { it.readBytes() }.let { bytes ->
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { d, _, _ ->
                            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        }
                    }
                }.getOrNull()
            }?.let {
                input = it
                inputIsSample = true
            }
        }
        resetFromSettings()
        loaded = true
        deviceNpu = withContext(Dispatchers.IO) { UpscaleEngine.deviceNpu(context) }
    }

    val comparison = remember { mutableStateListOf<ModelResult>() }
    var compareStatus by remember { mutableStateOf<String?>(null) }
    var cancelCompare by remember { mutableStateOf(false) }

    LaunchedEffect(busy) {
        while (busy) {
            percent = UpscaleEngine.progressPercent()
            delay(200)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            output = null
            status = null
            inputIsSample = false
            input = withContext(Dispatchers.IO) {
                runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, _, _ ->
                        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.onFailure { status = "Could not open: ${it.message}" }.getOrNull()
            }
        }
    }

    val npu = deviceNpu
    val processorChoices = buildList {
        add(TestProcessor.Backend(ProcessingBackend.AUTO, "Automatic (NPU when possible)"))
        add(TestProcessor.Backend(ProcessingBackend.VULKAN, ProcessingBackend.VULKAN.label))
        add(TestProcessor.Backend(ProcessingBackend.CPU, "CPU (ncnn, slow)"))
        if (npu is DeviceNpu.Qualcomm) add(TestProcessor.Backend(ProcessingBackend.QUALCOMM, npu.label))
        if (npu == DeviceNpu.MediaTek) add(TestProcessor.Backend(ProcessingBackend.MEDIATEK, ProcessingBackend.MEDIATEK.label))
        if (npu == DeviceNpu.GoogleTensor) add(TestProcessor.Backend(ProcessingBackend.GOOGLE_TENSOR, ProcessingBackend.GOOGLE_TENSOR.label))
        if (npu == DeviceNpu.Exynos) add(TestProcessor.Backend(ProcessingBackend.EXYNOS, ProcessingBackend.EXYNOS.label))
        if (BuildConfig.DEBUG) add(TestProcessor.LiteRtCpu)
    }
    val backend = (processor as? TestProcessor.Backend)?.backend
    val config = EngineConfig(
        model = model,
        scale = scale,
        noise = noise,
        precision = precision,
        tileSize = tileSize,
        tileSleepMs = 0,
        backend = backend ?: ProcessingBackend.VULKAN,
    )
    val npuModel = NpuModels.modelName(config)
    val wantsNpu = processor == TestProcessor.LiteRtCpu || backend?.isNpu == true
    val ncnnOptionsApply = processor != TestProcessor.LiteRtCpu && backend?.isNpu != true
    val noiseLabel = model.noiseLevels.firstOrNull { it.first == config.effectiveNoise }?.second
    val configLabel = listOfNotNull(model.label, "${config.effectiveScale}x", noiseLabel).joinToString(" · ")

    /** Every model on the center crop of the image, one after the other, for the side-by-side grid. */
    fun compareAll() {
        val full = input ?: return
        busy = true
        cancelCompare = false
        comparison.clear()
        val cw = minOf(full.width, COMPARE_CROP)
        val ch = minOf(full.height, COMPARE_CROP)
        val src = if (cw == full.width && ch == full.height) full else Bitmap.createBitmap(full, (full.width - cw) / 2, (full.height - ch) / 2, cw, ch)
        comparison.add(ModelResult("Original", "${src.width}×${src.height}", src))
        val base = config
        val chosen = processor
        scope.launch {
            val models = UpscaleModel.entries
            for ((i, m) in models.withIndex()) {
                if (cancelCompare) break
                // Each model at the closest scale it has; the chosen denoise only means something for the chosen model.
                val cfg = base.copy(model = m, scale = m.effectiveScale(base.scale), noise = if (m == base.model) base.noise else m.defaultNoise)
                compareStatus = "Model ${i + 1} of ${models.size}: ${m.label}"
                val started = System.currentTimeMillis()
                val (out, label) = withContext(Dispatchers.Default) {
                    if (chosen == TestProcessor.LiteRtCpu) {
                        UpscaleEngine.debugLiteRtCpu(context, cfg, src)
                    } else {
                        UpscaleEngine.exclusive {
                            if (!UpscaleEngine.init(context, cfg, retryNpu = true)) return@exclusive null to "model init failed"
                            val o = UpscaleEngine.upscale(src)
                            o to UpscaleEngine.status.value.backendLabel
                        }
                    }
                }
                if (cancelCompare) break
                val millis = System.currentTimeMillis() - started
                val noise = m.noiseLevels.firstOrNull { it.first == cfg.effectiveNoise }?.second
                comparison.add(
                    ModelResult(
                        title = listOfNotNull(m.label, "${cfg.effectiveScale}x", noise).joinToString(" · "),
                        detail = if (out != null) "${out.width}×${out.height} · $millis ms · $label" else "Failed: $label",
                        bitmap = out,
                    ),
                )
            }
            compareStatus = if (cancelCompare) "Comparison cancelled" else null
            busy = false
        }
    }

    fun run() {
        val src = input ?: return
        busy = true
        output = null
        status = "Initializing…"
        val chosen = processor
        val cfg = config
        scope.launch {
            val started = System.currentTimeMillis()
            var initMs = 0L
            val (out, label) = withContext(Dispatchers.Default) {
                if (chosen == TestProcessor.LiteRtCpu) {
                    UpscaleEngine.debugLiteRtCpu(context, cfg, src)
                } else {
                    UpscaleEngine.exclusive {
                        if (!UpscaleEngine.init(context, cfg, retryNpu = true)) return@exclusive null to "Model init failed"
                        initMs = System.currentTimeMillis() - started
                        val out = UpscaleEngine.upscale(src)
                        // Read after the run: an NPU failure switches to the GPU mid-page.
                        val st = UpscaleEngine.status.value
                        out to (st.backendLabel + (st.npuNote?.let { " ($it)" } ?: ""))
                    }
                }
            }
            val total = System.currentTimeMillis() - started
            output = out
            outputName = listOf("mihonlift", cfg.model.id, "${cfg.effectiveScale}x", "n${cfg.effectiveNoise}", "%tY%<tm%<td-%<tH%<tM%<tS".format(java.util.Date()))
                .joinToString("_")
            showOutput = true
            busy = false
            val precisionLabel = if (ncnnOptionsApply) " · " + (precisionLabels.firstOrNull { it.first == cfg.precision }?.second?.substringBefore(" ") ?: "FP16") + " · tile ${cfg.tileSize}" else ""
            val detail = if (out != null) {
                "${src.width}×${src.height} → ${out.width}×${out.height} · " +
                    (if (initMs > 0) "init $initMs ms · upscale ${total - initMs} ms" else "$total ms")
            } else {
                "Failed: $label"
            }
            status = if (out != null) "$label · $detail" else detail
            runs.add(0, TestRun("$label · $configLabel$precisionLabel", detail, out != null))
            if (runs.size > 20) runs.removeAt(runs.lastIndex)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Engine test") }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Engine", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val cs = MaterialTheme.colorScheme
                    Text(
                        if (UpscaleEngine.isAvailable) "Native library loaded" else "Native library NOT loaded (unsupported ABI?)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Text("NPU on this device: ${npu?.label ?: "checking…"}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Text(
                        "Last used: ${engine.backendLabel}" + (engine.npuNote?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            PreferenceHeader("Image")
            TextPreference(
                title = "Test image",
                subtitle = input?.let { "${if (inputIsSample) "Sample page · " else ""}${it.width}×${it.height} px · tap to change" }
                    ?: "None. Tap to pick one (a manga page works best)",
                icon = Icons.Outlined.Image,
                onClick = { if (!busy) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            )

            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { PreferenceHeader("Options") }
                TextButton(enabled = loaded && !busy, onClick = { scope.launch { resetFromSettings() } }) { Text("Reset to my settings") }
            }
            ListPreference(
                title = "Processor",
                value = processor,
                entries = processorChoices.map { it to it.label },
                icon = Icons.Outlined.DeveloperBoard,
                subtitle = processor.label,
            ) { processor = it }
            ListPreference(
                title = "Model",
                value = model,
                entries = UpscaleModel.entries.map { it to it.label },
                icon = Icons.Outlined.AutoAwesome,
                subtitle = "${model.label} — ${model.description}",
            ) {
                model = it
                scale = it.effectiveScale(scale)
                noise = it.defaultNoise
            }
            ListPreference(
                title = "Scale",
                value = config.effectiveScale,
                entries = model.scales.map { it to "${it}x" },
                icon = Icons.Outlined.ZoomIn,
            ) { scale = it }
            if (model.noiseLevels.isNotEmpty()) {
                ListPreference(
                    title = "Denoise",
                    value = config.effectiveNoise,
                    entries = model.noiseLevels,
                    icon = Icons.Outlined.BlurOn,
                ) { noise = it }
            }
            ListPreference(
                title = "Precision",
                value = precision,
                entries = precisionLabels,
                icon = Icons.Outlined.Memory,
                subtitle = (precisionLabels.firstOrNull { it.first == precision }?.second ?: "FP16") +
                    if (ncnnOptionsApply) "" else " (GPU / CPU only; the NPU models are FP16)",
            ) { precision = it }
            SliderPreference(
                title = "Tile size",
                value = tileSize,
                range = 64..512,
                step = 32,
                icon = Icons.Outlined.GridOn,
                format = { "$it px" + if (ncnnOptionsApply) "" else " (GPU / CPU only; the NPU uses 256 px tiles)" },
            ) { tileSize = it }
            if (wantsNpu && npuModel == null) {
                TextPreference(
                    title = "No NPU model for this combination",
                    subtitle = "${NpuModels.SUPPORTED_DESCRIPTION}. This run will use the GPU.",
                    icon = Icons.Outlined.Warning,
                )
            }

            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = input != null && !busy && loaded && UpscaleEngine.isAvailable,
                    onClick = { run() },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Upscale")
                }
                if (busy) {
                    OutlinedButton(onClick = {
                        cancelCompare = true
                        UpscaleEngine.abort()
                    }) { Text("Cancel") }
                }
                if (!busy && backend != null && backend != ProcessingBackend.CPU) {
                    OutlinedButton(
                        enabled = loaded,
                        onClick = {
                            scope.launch {
                                val repo = container.settings
                                repo.setModel(model)
                                repo.setScale(config.effectiveScale)
                                repo.setNoise(config.effectiveNoise)
                                repo.setPrecision(precision)
                                repo.setTileSize(tileSize)
                                repo.setBackend(backend)
                                snackbar.showSnackbar("Saved as your upscaling settings")
                            }
                        },
                    ) { Text("Use as settings") }
                }
            }

            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) {
                    if (engine.preparingNpu) {
                        Text("Preparing the ${engine.backendLabel} model (first use, can take a minute)…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (output != null) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = !showOutput,
                            onClick = { showOutput = false },
                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                        ) { Text("Original") }
                        SegmentedButton(
                            selected = showOutput,
                            onClick = { showOutput = true },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                        ) { Text("Upscaled") }
                    }
                }
                val shown = if (showOutput) output ?: input else input
                shown?.let {
                    Image(
                        it.asImageBitmap(),
                        null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().aspectRatio(it.width.toFloat() / it.height.coerceAtLeast(1)),
                    )
                }
                output?.let { out ->
                    OutlinedButton(
                        enabled = !busy && !saving,
                        onClick = {
                            saving = true
                            scope.launch {
                                val message = runCatching { "Saved to " + saveToPictures(context, out, outputName) }
                                    .getOrElse { "Could not save: ${it.message ?: it.javaClass.simpleName}" }
                                saving = false
                                snackbar.showSnackbar(message)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Download, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (saving) "Saving…" else "Save upscaled image (${out.width}×${out.height} PNG)")
                    }
                }
            }

            OutlinedButton(
                enabled = input != null && !busy && loaded && UpscaleEngine.isAvailable,
                onClick = { compareAll() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Icon(Icons.Outlined.GridView, null)
                Spacer(Modifier.width(8.dp))
                Text("Compare all models")
            }
            compareStatus?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            if (comparison.isNotEmpty()) {
                PreferenceHeader("Model comparison")
                Text(
                    "Center ${comparison.first().bitmap?.let { "${it.width}×${it.height}" } ?: ""} px of the image, with the processor, " +
                        "scale and precision above. Pinch or drag any picture: all move together. Double-tap to reset.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                SyncedCompareGrid(comparison.toList(), Modifier.padding(16.dp))
            }

            if (runs.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { PreferenceHeader("Runs") }
                    TextButton(onClick = { runs.clear() }) { Text("Clear") }
                }
                runs.forEach { r ->
                    TextPreference(
                        title = r.title,
                        subtitle = r.detail,
                        icon = if (r.ok) null else Icons.Outlined.Warning,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * The comparison results two per row, all showing the same region: one zoom / pan state drives
 * every cell, so the same detail can be compared across models (outputs of different sizes are
 * fitted to the same cell, so a region maps to the same part of each picture).
 */
@Composable
private fun SyncedCompareGrid(cells: List<ModelResult>, modifier: Modifier = Modifier) {
    var zoom by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var cellSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val transform = androidx.compose.foundation.gestures.rememberTransformableState { z, pan, _ ->
        zoom = (zoom * z).coerceIn(1f, 8f)
        // Keep the picture covering the cell: pan at most half the overflow each way.
        val maxX = (zoom - 1f) * cellSize.width / 2f
        val maxY = (zoom - 1f) * cellSize.height / 2f
        offset = if (zoom == 1f) androidx.compose.ui.geometry.Offset.Zero else androidx.compose.ui.geometry.Offset(
            (offset.x + pan.x).coerceIn(-maxX, maxX),
            (offset.y + pan.y).coerceIn(-maxY, maxY),
        )
    }
    val ratio = cells.firstOrNull()?.bitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) } ?: 1f
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cells.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { cell ->
                    Column(Modifier.weight(1f)) {
                        androidx.compose.foundation.layout.Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio)
                                .clipToBounds()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .onSizeChanged { cellSize = it }
                                .pointerInput(Unit) {
                                    detectTapGestures(onDoubleTap = {
                                        zoom = 1f
                                        offset = androidx.compose.ui.geometry.Offset.Zero
                                    })
                                }
                                // Drag only pans while zoomed in, so the page still scrolls at 1x.
                                .transformable(transform, canPan = { zoom > 1f }),
                            contentAlignment = Alignment.Center,
                        ) {
                            val b = cell.bitmap
                            if (b != null) {
                                Image(
                                    b.asImageBitmap(),
                                    cell.title,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize().graphicsLayer {
                                        scaleX = zoom
                                        scaleY = zoom
                                        translationX = offset.x
                                        translationY = offset.y
                                    },
                                )
                            } else {
                                Icon(Icons.Outlined.Warning, "Failed", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        Text(cell.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                        Text(cell.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
