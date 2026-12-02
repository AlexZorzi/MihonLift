package com.owlynights.mihonlift.ui.debug

import com.owlynights.mihonlift.ui.components.formatBytes
import com.owlynights.mihonlift.engine.ModelStore
import com.owlynights.mihonlift.engine.PageDecoder
import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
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

/** Short precision names for run titles (technical, not translated). */
private val precisionShort = mapOf(0 to "FP16", 1 to "FP32", 3 to "BF16")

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
fun EngineTestScreen(container: AppContainer, onBack: () -> Unit, onModels: () -> Unit) {
    // The screen's context: its strings follow the app language (also on Android 10-12).
    val context = androidx.compose.ui.platform.LocalContext.current
    // Strings read outside composition (callbacks, lambdas) come from here: follows the app language.
    val res = androidx.compose.ui.platform.LocalResources.current
    val precisionLabels = listOf(0 to stringResource(R.string.precision_fp16), 1 to stringResource(R.string.precision_fp32), 3 to "BF16")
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
    val modelDownloads by ModelStore.progress.collectAsStateWithLifecycle()
    // Only models that are on this phone: built in, or downloaded (More › Models).
    val modelsVersion by ModelStore.version.collectAsStateWithLifecycle()
    val available = remember(modelsVersion) { UpscaleModel.entries.filter { it.isAvailable(context) } }
    var showOutput by remember { mutableStateOf(true) }
    val runs = remember { mutableStateListOf<TestRun>() }

    var deviceNpu by remember { mutableStateOf<DeviceNpu?>(null) }

    // Test options; start from the saved settings.
    var loaded by remember { mutableStateOf(false) }
    var processor by remember { mutableStateOf<TestProcessor>(TestProcessor.Backend(ProcessingBackend.AUTO, res.getString(R.string.processor_auto))) }
    var model by remember { mutableStateOf(UpscaleModel.REAL_CUGAN_SE) }
    var scale by remember { mutableIntStateOf(2) }
    var noise by remember { mutableIntStateOf(UpscaleModel.REAL_CUGAN_SE.defaultNoise) }
    var precision by remember { mutableIntStateOf(0) }
    var tileSize by remember { mutableIntStateOf(128) }

    suspend fun resetFromSettings() {
        val s = container.settings.current()
        // A configured model that isn't downloaded (any more) can't be tested: fall back to the built-in one.
        model = s.model.takeIf { it.isAvailable(context) } ?: UpscaleModel.REAL_CUGAN_SE
        scale = s.engineConfig.effectiveScale
        noise = s.engineConfig.effectiveNoise
        precision = s.precision
        tileSize = s.tileSize
        processor = TestProcessor.Backend(s.backend, s.backend.label(context))
    }

    LaunchedEffect(Unit) {
        // Debug builds ship a sample page (app/src/debug/assets): start with it so a test is one tap.
        if (input == null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    PageDecoder.decode(context.assets.open(SAMPLE_ASSET).use { it.readBytes() })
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
                    // Same decoders as the upscaler, so a page from a chapter opens here too.
                    PageDecoder.decode(checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
                }.onFailure { status = res.getString(R.string.engine_open_failed, it.message ?: "") }.getOrNull()
            }
        }
    }

    val npu = deviceNpu
    val processorChoices = buildList {
        add(TestProcessor.Backend(ProcessingBackend.AUTO, stringResource(R.string.processor_auto_long)))
        add(TestProcessor.Backend(ProcessingBackend.VULKAN, ProcessingBackend.VULKAN.label(context)))
        add(TestProcessor.Backend(ProcessingBackend.CPU, stringResource(R.string.processor_cpu_long)))
        if (npu is DeviceNpu.Qualcomm) add(TestProcessor.Backend(ProcessingBackend.QUALCOMM, npu.label(context)))
        if (npu == DeviceNpu.MediaTek) add(TestProcessor.Backend(ProcessingBackend.MEDIATEK, ProcessingBackend.MEDIATEK.label(context)))
        if (npu == DeviceNpu.GoogleTensor) add(TestProcessor.Backend(ProcessingBackend.GOOGLE_TENSOR, ProcessingBackend.GOOGLE_TENSOR.label(context)))
        if (npu == DeviceNpu.Exynos) add(TestProcessor.Backend(ProcessingBackend.EXYNOS, ProcessingBackend.EXYNOS.label(context)))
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
    val noiseLabel = model.noiseLabelRes(config.effectiveNoise)?.let { stringResource(it) }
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
        comparison.add(ModelResult(res.getString(R.string.compare_original), "${src.width}×${src.height}", src))
        val base = config
        val chosen = processor
        scope.launch {
            val models = available
            for ((i, m) in models.withIndex()) {
                if (cancelCompare) break
                // Each model at the closest scale it has; the chosen denoise only means something for the chosen model.
                val cfg = base.copy(model = m, scale = m.effectiveScale(base.scale), noise = if (m == base.model) base.noise else m.defaultNoise, pageHeight = full.height)
                compareStatus = res.getString(R.string.engine_compare_progress, i + 1, models.size, m.label)
                val started = System.currentTimeMillis()
                val (out, label) = withContext(Dispatchers.Default) {
                    if (chosen == TestProcessor.LiteRtCpu) {
                        UpscaleEngine.debugLiteRtCpu(context, cfg, src)
                    } else {
                        UpscaleEngine.exclusive {
                            if (!UpscaleEngine.init(context, cfg, retryNpu = true)) return@exclusive null to (UpscaleEngine.lastInitError ?: res.getString(R.string.engine_init_failed))
                            val o = UpscaleEngine.upscale(src)
                            o to UpscaleEngine.status.value.backendLabel(context)
                        }
                    }
                }
                if (cancelCompare) break
                val millis = System.currentTimeMillis() - started
                val noise = m.noiseLabelRes(cfg.effectiveNoise)?.let { res.getString(it) }
                comparison.add(
                    ModelResult(
                        title = listOfNotNull(m.label, "${cfg.effectiveScale}x", noise).joinToString(" · "),
                        detail = if (out != null) "${out.width}×${out.height} · $millis ms · $label" else res.getString(R.string.engine_failed, label),
                        bitmap = out,
                    ),
                )
            }
            compareStatus = if (cancelCompare) res.getString(R.string.engine_compare_cancelled) else null
            busy = false
        }
    }

    fun run() {
        val src = input ?: return
        busy = true
        output = null
        status = res.getString(R.string.engine_initializing)
        val chosen = processor
        // MangaJaNai picks its version by the page height.
        val cfg = config.copy(pageHeight = src.height)
        scope.launch {
            val started = System.currentTimeMillis()
            var initMs = 0L
            val (out, label) = withContext(Dispatchers.Default) {
                if (chosen == TestProcessor.LiteRtCpu) {
                    UpscaleEngine.debugLiteRtCpu(context, cfg, src)
                } else {
                    UpscaleEngine.exclusive {
                        if (!UpscaleEngine.init(context, cfg, retryNpu = true)) return@exclusive null to (UpscaleEngine.lastInitError ?: res.getString(R.string.engine_init_failed))
                        initMs = System.currentTimeMillis() - started
                        val out = UpscaleEngine.upscale(src)
                        // Read after the run: an NPU failure switches to the GPU mid-page.
                        val st = UpscaleEngine.status.value
                        out to (st.backendLabel(context) + (st.noteText(context)?.let { " ($it)" } ?: ""))
                    }
                }
            }
            val total = System.currentTimeMillis() - started
            output = out
            outputName = listOf("mihonlift", cfg.model.id, "${cfg.effectiveScale}x", "n${cfg.effectiveNoise}", "%tY%<tm%<td-%<tH%<tM%<tS".format(java.util.Date()))
                .joinToString("_")
            showOutput = true
            busy = false
            val precisionLabel = if (ncnnOptionsApply) " · " + (precisionShort[cfg.precision] ?: "FP16") + " · tile ${cfg.tileSize}" else ""
            val detail = if (out != null) {
                "${src.width}×${src.height} → ${out.width}×${out.height} · " +
                    (if (initMs > 0) "init $initMs ms · upscale ${total - initMs} ms" else "$total ms")
            } else {
                res.getString(R.string.engine_failed, label)
            }
            status = if (out != null) "$label · $detail" else detail
            runs.add(0, TestRun("$label · $configLabel$precisionLabel", detail, out != null))
            if (runs.size > 20) runs.removeAt(runs.lastIndex)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.engine_test_title)) }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.engine_card_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val cs = MaterialTheme.colorScheme
                    Text(
                        stringResource(if (UpscaleEngine.isAvailable) R.string.engine_native_ok else R.string.engine_native_missing),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Text(stringResource(R.string.engine_npu_on_device, npu?.label(context) ?: "…"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Text(
                        stringResource(R.string.engine_last_used, engine.backendLabel(context)) + (engine.noteText(context)?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            PreferenceHeader(stringResource(R.string.engine_image))
            TextPreference(
                title = stringResource(R.string.engine_test_image),
                subtitle = input?.let { (if (inputIsSample) stringResource(R.string.engine_sample_page) + " · " else "") + stringResource(R.string.engine_image_size, it.width, it.height) }
                    ?: stringResource(R.string.engine_no_image),
                icon = Icons.Outlined.Image,
                onClick = { if (!busy) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            )

            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { PreferenceHeader(stringResource(R.string.engine_options)) }
                TextButton(enabled = loaded && !busy, onClick = { scope.launch { resetFromSettings() } }) { Text(stringResource(R.string.engine_reset)) }
            }
            ListPreference(
                title = stringResource(R.string.setting_processor),
                value = processor,
                entries = processorChoices.map { it to it.label },
                icon = Icons.Outlined.DeveloperBoard,
                subtitle = processor.label,
            ) { processor = it }
            ListPreference(
                title = stringResource(R.string.setting_model),
                value = model,
                entries = available.map { it to it.label },
                icon = Icons.Outlined.AutoAwesome,
                subtitle = "${model.label} — ${stringResource(model.descriptionRes)}",
            ) {
                model = it
                scale = it.effectiveScale(scale)
                noise = it.defaultNoise
            }
            TextPreference(stringResource(R.string.models_get_more), icon = Icons.Outlined.Download, onClick = onModels)
            ListPreference(
                title = stringResource(R.string.setting_scale),
                value = config.effectiveScale,
                entries = model.scales.map { it to "${it}x" },
                icon = Icons.Outlined.ZoomIn,
            ) { scale = it }
            if (model.noiseLevels.isNotEmpty()) {
                ListPreference(
                    title = stringResource(R.string.setting_denoise),
                    value = config.effectiveNoise,
                    entries = model.noiseLevels.map { (v, label) -> v to stringResource(label) },
                    icon = Icons.Outlined.BlurOn,
                ) { noise = it }
            }
            ListPreference(
                title = stringResource(R.string.setting_precision),
                value = precision,
                entries = precisionLabels,
                icon = Icons.Outlined.Memory,
                subtitle = (precisionLabels.firstOrNull { it.first == precision }?.second ?: "FP16") +
                    if (ncnnOptionsApply) "" else " " + stringResource(R.string.engine_precision_npu_note),
            ) { precision = it }
            SliderPreference(
                title = stringResource(R.string.setting_tile_size),
                value = tileSize,
                range = 64..512,
                step = 32,
                icon = Icons.Outlined.GridOn,
                format = { res.getString(R.string.value_px, it) + if (ncnnOptionsApply) "" else " " + res.getString(R.string.engine_tile_npu_note) },
            ) { tileSize = it }
            if (wantsNpu && npuModel == null) {
                TextPreference(
                    title = stringResource(R.string.engine_no_npu_model),
                    subtitle = stringResource(NpuModels.SUPPORTED_DESCRIPTION) + ". " + stringResource(R.string.engine_uses_gpu),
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
                    Text(stringResource(R.string.action_upscale))
                }
                if (busy) {
                    OutlinedButton(onClick = {
                        cancelCompare = true
                        UpscaleEngine.abort()
                    }) { Text(stringResource(R.string.action_cancel)) }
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
                                snackbar.showSnackbar(res.getString(R.string.engine_saved_as_settings))
                            }
                        },
                    ) { Text(stringResource(R.string.engine_use_as_settings)) }
                }
            }

            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) {
                    val download = modelDownloads.values.firstOrNull()
                    if (download != null) {
                        Text(
                            stringResource(R.string.queue_downloading_model, download.name, formatBytes(download.done), formatBytes(download.total)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        LinearProgressIndicator(progress = { if (download.total > 0) download.done.toFloat() / download.total else 0f }, modifier = Modifier.fillMaxWidth())
                    } else if (engine.preparingNpu) {
                        Text(stringResource(R.string.queue_preparing_npu, engine.backendLabel(context)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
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
                        ) { Text(stringResource(R.string.compare_original)) }
                        SegmentedButton(
                            selected = showOutput,
                            onClick = { showOutput = true },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                        ) { Text(stringResource(R.string.compare_upscaled)) }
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
                                val message = runCatching { res.getString(R.string.engine_saved_to, saveToPictures(context, out, outputName)) }
                                    .getOrElse { res.getString(R.string.engine_save_failed, it.message ?: it.javaClass.simpleName) }
                                saving = false
                                snackbar.showSnackbar(message)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Download, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (saving) stringResource(R.string.engine_saving) else stringResource(R.string.engine_save_image, out.width, out.height))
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
                Text(stringResource(R.string.engine_compare_all))
            }
            compareStatus?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            if (comparison.isNotEmpty()) {
                PreferenceHeader(stringResource(R.string.engine_comparison))
                Text(
                    stringResource(R.string.engine_comparison_text, comparison.first().bitmap?.let { "${it.width}×${it.height}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                SyncedCompareGrid(comparison.toList(), Modifier.padding(16.dp))
            }

            if (runs.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { PreferenceHeader(stringResource(R.string.engine_runs)) }
                    TextButton(onClick = { runs.clear() }) { Text(stringResource(R.string.action_clear)) }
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
                                Icon(Icons.Outlined.Warning, stringResource(R.string.status_failed), tint = MaterialTheme.colorScheme.error)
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
