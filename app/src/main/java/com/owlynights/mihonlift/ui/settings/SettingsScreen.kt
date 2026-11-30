package com.owlynights.mihonlift.ui.settings

import androidx.compose.material.icons.outlined.Insights
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoSizeSelectLarge
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import com.owlynights.mihonlift.engine.DeviceNpu
import com.owlynights.mihonlift.engine.NpuModels
import com.owlynights.mihonlift.engine.ProcessingBackend
import com.owlynights.mihonlift.engine.UpscaleEngine
import com.owlynights.mihonlift.engine.UpscaleModel
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.ListPreference
import com.owlynights.mihonlift.ui.components.PreferenceHeader
import com.owlynights.mihonlift.ui.components.SliderPreference
import com.owlynights.mihonlift.ui.components.SwitchPreference
import com.owlynights.mihonlift.ui.components.TextPreference
import com.owlynights.mihonlift.ui.onboarding.FolderCheck
import com.owlynights.mihonlift.ui.onboarding.checkPickedFolder
import com.owlynights.mihonlift.ui.onboarding.rememberFolderPicker
import com.owlynights.mihonlift.work.WorkScheduler
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val s by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val repo = container.settings
    val snackbar = remember { SnackbarHostState() }
    var confirmNoBackups by remember { mutableStateOf(false) }
    var folderName by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(s.treeUri) { folderName = container.location()?.root?.name }
    var deviceNpu by remember { mutableStateOf<DeviceNpu?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        deviceNpu = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { UpscaleEngine.deviceNpu(container.context) }
    }

    val picker = rememberFolderPicker { uri ->
        scope.launch {
            when (val c = checkPickedFolder(container, uri)) {
                is FolderCheck.Ok -> {
                    repo.setTreeUri(uri.toString())
                    container.invalidateLocation()
                    snackbar.showSnackbar("Using \"${c.rootName}\"")
                    container.scanNow()
                }
                is FolderCheck.Invalid -> snackbar.showSnackbar(c.message)
                FolderCheck.None -> Unit
            }
        }
    }

    fun off0(v: Int, unit: String = "px") = if (v == 0) "Off" else "$v $unit"
    fun constraintsChanged() = scope.launch {
        // Re-apply constraints to a worker that is still waiting.
        WorkScheduler.reapplyConstraints(container.context, container.settings.current())
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings") }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            PreferenceHeader("Upscaling")
            ListPreference(
                title = "Model",
                value = s.model,
                entries = UpscaleModel.entries.map { it to it.label },
                icon = Icons.Outlined.AutoAwesome,
                subtitle = "${s.model.label} — ${s.model.description}",
            ) { scope.launch { repo.setModel(it) } }
            ListPreference(
                title = "Scale",
                value = s.engineConfig.effectiveScale,
                entries = s.model.scales.map { it to "${it}x" },
                icon = Icons.Outlined.ZoomIn,
            ) { scope.launch { repo.setScale(it) } }
            if (s.model.noiseLevels.isNotEmpty()) {
                ListPreference(
                    title = "Denoise",
                    value = s.engineConfig.effectiveNoise,
                    entries = s.model.noiseLevels,
                    icon = Icons.Outlined.BlurOn,
                ) { scope.launch { repo.setNoise(it) } }
            }
            ListPreference(
                title = "Model for color pages",
                value = s.colorModel,
                entries = listOf<Pair<UpscaleModel?, String>>(null to "Same as above") +
                    UpscaleModel.entries.filter { it != s.model }.map { it to it.label },
                icon = Icons.Outlined.Palette,
                subtitle = s.colorModel?.let { "${it.label} for pages in color (e.g. manhwa), ${s.model.label} for black and white" }
                    ?: "Same as above. Pick another model for pages in color, e.g. Real-ESRGAN for manhwa",
            ) { scope.launch { repo.setColorModel(it) } }
            val npu = deviceNpu
            val backendEntries = ProcessingBackend.entries.filter {
                when (it) {
                    ProcessingBackend.QUALCOMM -> npu is DeviceNpu.Qualcomm || s.backend == it
                    ProcessingBackend.MEDIATEK -> npu == DeviceNpu.MediaTek || s.backend == it
                    ProcessingBackend.GOOGLE_TENSOR -> npu == DeviceNpu.GoogleTensor || s.backend == it
                    ProcessingBackend.EXYNOS -> npu == DeviceNpu.Exynos || s.backend == it
                    else -> true
                }
            }
            val npuModel = NpuModels.modelName(s.engineConfig)
            val backendSubtitle = buildString {
                append(s.backend.label)
                val usesNpu = s.backend == ProcessingBackend.AUTO || s.backend.isNpu
                when {
                    s.backend == ProcessingBackend.CPU -> append(" — much slower and warmer than the GPU")
                    npu == null -> Unit
                    !usesNpu -> Unit
                    npu == DeviceNpu.None && s.backend == ProcessingBackend.AUTO -> append(" — no NPU found, using the GPU")
                    npu == DeviceNpu.None -> append(" — not available on this device, using the GPU")
                    s.backend == ProcessingBackend.AUTO -> append(" — ${npu.label}")
                }
                if (usesNpu && npu != null && npu != DeviceNpu.None && npuModel == null) {
                    append("\n${s.model.label} ${s.engineConfig.effectiveScale}x runs on the GPU. ${NpuModels.SUPPORTED_DESCRIPTION}.")
                }
            }
            ListPreference(
                title = "Processor",
                value = s.backend,
                entries = backendEntries.map { b ->
                    b to when {
                        b == ProcessingBackend.AUTO -> "Automatic (NPU when possible)"
                        b == ProcessingBackend.QUALCOMM && npu is DeviceNpu.Qualcomm -> npu.label
                        b == ProcessingBackend.CPU -> "CPU (slow, no GPU needed)"
                        else -> b.label
                    }
                },
                icon = Icons.Outlined.DeveloperBoard,
                subtitle = backendSubtitle,
            ) { scope.launch { repo.setBackend(it) } }
            ListPreference(
                title = "Precision",
                value = s.precision,
                entries = listOf(0 to "FP16 (fast)", 1 to "FP32 (exact, slower)", 3 to "BF16"),
                icon = Icons.Outlined.Memory,
            ) { scope.launch { repo.setPrecision(it) } }
            SliderPreference(
                title = "Tile size",
                value = s.tileSize,
                range = 64..512,
                step = 32,
                icon = Icons.Outlined.GridOn,
                format = { "$it px (larger is faster, uses more GPU memory)" },
            ) { scope.launch { repo.setTileSize(it) } }
            SliderPreference(
                title = "Pause between tiles",
                value = s.tileSleepMs,
                range = 0..50,
                step = 5,
                icon = Icons.Outlined.Speed,
                format = { if (it == 0) "Off (full speed)" else "$it ms (cooler, slower)" },
            ) { scope.launch { repo.setTileSleepMs(it) } }

            PreferenceHeader("Pages")
            SliderPreference(
                title = "Skip pages already this wide",
                value = s.skipIfWidthAtLeast,
                range = 0..4000,
                step = 100,
                icon = Icons.Outlined.SkipNext,
                format = { if (it == 0) "Never skip" else "≥ $it px" },
            ) { scope.launch { repo.setSkipIfWidthAtLeast(it) } }
            SliderPreference(
                title = "Processing max width",
                value = s.processingMaxWidth,
                range = 0..4000,
                step = 100,
                icon = Icons.Outlined.PhotoSizeSelectLarge,
                format = { if (it == 0) "Off" else "Shrink input to $it px first" },
            ) { scope.launch { repo.setProcessingMaxWidth(it) } }
            SliderPreference(
                title = "Output max width",
                value = s.outputMaxWidth,
                range = 0..6000,
                step = 100,
                icon = Icons.Outlined.AspectRatio,
                format = { off0(it) },
            ) { scope.launch { repo.setOutputMaxWidth(it) } }
            SliderPreference(
                title = "Output max size",
                value = s.outputMaxMegapixels,
                range = 5..100,
                step = 5,
                icon = Icons.Outlined.Image,
                format = { "$it megapixels" },
            ) { scope.launch { repo.setOutputMaxMegapixels(it) } }
            SliderPreference(
                title = "JPEG / WebP quality",
                value = s.quality,
                range = 50..100,
                step = 1,
                icon = Icons.Outlined.HighQuality,
            ) { scope.launch { repo.setQuality(it) } }
            SwitchPreference(
                title = "Convert PNG to WebP",
                subtitle = "Much smaller files. The page is renamed to .webp",
                checked = s.convertPngToWebp,
            ) { scope.launch { repo.setConvertPngToWebp(it) } }
            Text(
                "AVIF, HEIF and JXL pages cannot be encoded by Android; they are written as WebP (renamed to .webp). GIFs are kept as they are.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            PreferenceHeader("Backups")
            SwitchPreference(
                title = "Back up originals",
                subtitle = "Needed to restore originals or re-run with other settings",
                checked = s.backups,
                icon = Icons.Outlined.Restore,
            ) { v -> if (v) scope.launch { repo.setBackups(true) } else confirmNoBackups = true }
            SliderPreference(
                title = "Delete backups older than",
                value = s.backupRetentionDays,
                range = 0..365,
                step = 1,
                icon = Icons.Outlined.DeleteSweep,
                format = { if (it == 0) "Never" else "$it days" },
            ) { scope.launch { repo.setBackupRetentionDays(it) } }
            SwitchPreference(
                title = "Delete backups of removed chapters",
                subtitle = "When a manga or chapter is deleted in Mihon, its originals are deleted too",
                checked = s.deleteOrphanBackups,
                icon = Icons.Outlined.DeleteSweep,
            ) { scope.launch { repo.setDeleteOrphanBackups(it) } }

            PreferenceHeader("Background")
            val askNotifications = com.owlynights.mihonlift.ui.components.rememberNotificationPermissionRequest()
            SwitchPreference("Auto-upscale new downloads", checked = s.autoUpscaleNewDownloads, icon = Icons.Outlined.Sync) {
                if (it) askNotifications()
                scope.launch { repo.setAutoUpscale(it) }
            }
            SwitchPreference("Only while charging", checked = s.requireCharging, icon = Icons.Outlined.BatteryChargingFull) {
                scope.launch {
                    repo.setRequireCharging(it)
                    constraintsChanged()
                }
            }
            SwitchPreference("Only when battery is not low", checked = s.requireBatteryNotLow, icon = Icons.Outlined.BatteryStd) {
                scope.launch {
                    repo.setRequireBatteryNotLow(it)
                    constraintsChanged()
                }
            }
            SwitchPreference("Only when the device is idle", checked = s.requireDeviceIdle, icon = Icons.Outlined.Bedtime) {
                scope.launch {
                    repo.setRequireDeviceIdle(it)
                    constraintsChanged()
                }
            }
            SwitchPreference(
                title = "Pause when the phone is hot",
                subtitle = if (s.thermalPause) {
                    "Waits until it cools down. The queue also has a \"Continue anyway\" button"
                } else {
                    "Off: keeps upscaling when hot. Android still slows the phone down if needed"
                },
                checked = s.thermalPause,
                icon = Icons.Outlined.Thermostat,
            ) { scope.launch { repo.setThermalPause(it) } }
            UnrestrictedBackgroundPreference()

            PreferenceHeader("Storage")
            TextPreference(
                title = "Mihon storage folder",
                subtitle = folderName ?: "Not accessible — pick it again",
                icon = Icons.Outlined.Folder,
                onClick = { picker.launch(null) },
            )

            PreferenceHeader("Privacy")
            SwitchPreference(
                title = "Share anonymous statistics",
                subtitle = "Usage statistics and crash reports. Never your manga, titles, file names or pages.",
                checked = s.analyticsEnabled,
                icon = Icons.Outlined.Insights,
            ) { scope.launch { repo.setAnalyticsEnabled(it) } }
            SwitchPreference(
                title = "Check for updates",
                subtitle = "Once a day, asks GitHub whether a newer release exists, and notifies you. " +
                    "Nothing is downloaded or installed without you.",
                checked = s.checkForUpdates,
                icon = Icons.Outlined.SystemUpdate,
            ) { scope.launch { repo.setCheckForUpdates(it) } }

            PreferenceHeader("Appearance")
            ListPreference(
                title = "Theme",
                value = s.themeMode,
                entries = listOf(0 to "Follow system", 1 to "Light", 2 to "Dark"),
                icon = Icons.Outlined.Palette,
            ) { scope.launch { repo.setThemeMode(it) } }

            Text(
                "Settings id ${s.configHash}: chapters upscaled with other output settings show as outdated.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }

    if (confirmNoBackups) {
        AlertDialog(
            onDismissRequest = { confirmNoBackups = false },
            title = { Text("Turn off backups?") },
            text = { Text("Pages upscaled from now on are overwritten without keeping the original. You will not be able to restore them or re-run them with other settings.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmNoBackups = false
                    scope.launch { repo.setBackups(false) }
                }) { Text("Turn off", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmNoBackups = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Battery optimization exemption. Without it Android refuses to start the upscale as a foreground
 * service from the background (a new download, charging), so the run is limited to ~10-minute
 * stretches and its notification can't be the system's ongoing work notification.
 */
@Composable
private fun UnrestrictedBackgroundPreference() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val power = remember { context.getSystemService(android.os.PowerManager::class.java) }
    var exempt by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    // Re-read when coming back from the system prompt or settings.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        exempt = power.isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }
    TextPreference(
        title = "Unrestricted background",
        subtitle = if (exempt) {
            "On: background upscaling runs without interruptions"
        } else {
            "Off: Android may pause background upscaling every ~10 minutes. Tap to allow"
        },
        icon = Icons.Outlined.BatterySaver,
        onClick = {
            val intent = if (exempt) {
                // Already allowed: open the system list so it can be turned off again.
                android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            } else {
                android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:${context.packageName}"),
                )
            }
            runCatching { context.startActivity(intent) }.onFailure {
                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        },
    )
}
