package com.owlynights.mihonlift.ui.settings

import com.owlynights.mihonlift.engine.ModelStore
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Language
import com.owlynights.mihonlift.i18n.AppLanguage
import androidx.compose.ui.platform.LocalContext
import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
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
fun SettingsScreen(container: AppContainer, onBack: () -> Unit, onModels: () -> Unit) {
    val scope = rememberCoroutineScope()
    val s by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val repo = container.settings
    val snackbar = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    // Built-in and downloaded models; a model already chosen stays listed (marked) until it's back.
    val modelsVersion by ModelStore.version.collectAsStateWithLifecycle()
    val available = remember(modelsVersion) { UpscaleModel.entries.filter { it.isAvailable(ctx) } }
    val notDownloaded = stringResource(R.string.models_not_downloaded_suffix)
    fun label(m: UpscaleModel) = if (m in available) m.label else "${m.label} $notDownloaded"
    // Strings read outside composition (callbacks, lambdas) come from here: follows the app language.
    val res = androidx.compose.ui.platform.LocalResources.current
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
                    snackbar.showSnackbar(res.getString(R.string.settings_using_folder, c.rootName))
                    container.scanNow()
                }
                is FolderCheck.Invalid -> snackbar.showSnackbar(res.getString(c.reason))
                FolderCheck.None -> Unit
            }
        }
    }

    fun off0(v: Int) = if (v == 0) res.getString(R.string.value_off) else res.getString(R.string.value_px, v)
    fun constraintsChanged() = scope.launch {
        // Re-apply constraints to a worker that is still waiting.
        WorkScheduler.reapplyConstraints(container.context, container.settings.current())
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.settings_title)) }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            PreferenceHeader(stringResource(R.string.settings_section_upscaling))
            ListPreference(
                title = stringResource(R.string.setting_model),
                value = s.model,
                entries = (available + s.model).distinct().map { it to label(it) },
                icon = Icons.Outlined.AutoAwesome,
                subtitle = "${label(s.model)} — ${stringResource(s.model.descriptionRes)}",
            ) { scope.launch { repo.setModel(it) } }
            ListPreference(
                title = stringResource(R.string.setting_scale),
                value = s.engineConfig.effectiveScale,
                entries = s.model.scales.map { it to "${it}x" },
                icon = Icons.Outlined.ZoomIn,
            ) { scope.launch { repo.setScale(it) } }
            if (s.model.noiseLevels.isNotEmpty()) {
                ListPreference(
                    title = stringResource(R.string.setting_denoise),
                    value = s.engineConfig.effectiveNoise,
                    entries = s.model.noiseLevels.map { (v, label) -> v to stringResource(label) },
                    icon = Icons.Outlined.BlurOn,
                ) { scope.launch { repo.setNoise(it) } }
            }
            ListPreference(
                title = stringResource(R.string.setting_color_model),
                value = s.colorModel,
                entries = listOf<Pair<UpscaleModel?, String>>(null to stringResource(R.string.setting_color_model_same)) +
                    (available + listOfNotNull(s.colorModel)).distinct().filter { it != s.model }.map { it to label(it) },
                icon = Icons.Outlined.Palette,
                subtitle = s.colorModel?.let { stringResource(R.string.setting_color_model_on, it.label, s.model.label) }
                    ?: stringResource(R.string.setting_color_model_off),
            ) { scope.launch { repo.setColorModel(it) } }
            TextPreference(
                stringResource(R.string.models_manage),
                stringResource(R.string.models_manage_summary),
                Icons.Outlined.Download,
                onClick = onModels,
            )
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
                append(s.backend.label(ctx))
                val usesNpu = s.backend == ProcessingBackend.AUTO || s.backend.isNpu
                when {
                    s.backend == ProcessingBackend.CPU -> append(" — " + res.getString(R.string.processor_cpu_note))
                    npu == null -> Unit
                    !usesNpu -> Unit
                    npu == DeviceNpu.None && s.backend == ProcessingBackend.AUTO -> append(" — " + res.getString(R.string.processor_no_npu_found))
                    npu == DeviceNpu.None -> append(" — " + res.getString(R.string.processor_not_available))
                    s.backend == ProcessingBackend.AUTO -> append(" — ${npu.label(ctx)}")
                }
                if (usesNpu && npu != null && npu != DeviceNpu.None && npuModel == null) {
                    append("\n" + res.getString(R.string.processor_model_on_gpu, s.model.label, s.engineConfig.effectiveScale))
                    append(" " + res.getString(NpuModels.SUPPORTED_DESCRIPTION) + ".")
                }
            }
            ListPreference(
                title = stringResource(R.string.setting_processor),
                value = s.backend,
                entries = backendEntries.map { b ->
                    b to when {
                        b == ProcessingBackend.AUTO -> stringResource(R.string.processor_auto_long)
                        b == ProcessingBackend.QUALCOMM && npu is DeviceNpu.Qualcomm -> npu.label(ctx)
                        b == ProcessingBackend.CPU -> stringResource(R.string.processor_cpu_long)
                        else -> b.label(ctx)
                    }
                },
                icon = Icons.Outlined.DeveloperBoard,
                subtitle = backendSubtitle,
            ) { scope.launch { repo.setBackend(it) } }
            ListPreference(
                title = stringResource(R.string.setting_precision),
                value = s.precision,
                entries = listOf(0 to stringResource(R.string.precision_fp16), 1 to stringResource(R.string.precision_fp32), 3 to "BF16"),
                icon = Icons.Outlined.Memory,
            ) { scope.launch { repo.setPrecision(it) } }
            SliderPreference(
                title = stringResource(R.string.setting_tile_size),
                value = s.tileSize,
                range = 64..512,
                step = 32,
                icon = Icons.Outlined.GridOn,
                format = { res.getString(R.string.setting_tile_size_value, it) },
            ) { scope.launch { repo.setTileSize(it) } }
            SliderPreference(
                title = stringResource(R.string.setting_tile_pause),
                value = s.tileSleepMs,
                range = 0..50,
                step = 5,
                icon = Icons.Outlined.Speed,
                format = { if (it == 0) res.getString(R.string.setting_tile_pause_off) else res.getString(R.string.setting_tile_pause_value, it) },
            ) { scope.launch { repo.setTileSleepMs(it) } }

            PreferenceHeader(stringResource(R.string.settings_section_pages))
            SliderPreference(
                title = stringResource(R.string.setting_skip_width),
                value = s.skipIfWidthAtLeast,
                range = 0..4000,
                step = 100,
                icon = Icons.Outlined.SkipNext,
                format = { if (it == 0) res.getString(R.string.setting_skip_width_never) else res.getString(R.string.setting_skip_width_value, it) },
            ) { scope.launch { repo.setSkipIfWidthAtLeast(it) } }
            SliderPreference(
                title = stringResource(R.string.setting_processing_width),
                value = s.processingMaxWidth,
                range = 0..4000,
                step = 100,
                icon = Icons.Outlined.PhotoSizeSelectLarge,
                format = { if (it == 0) res.getString(R.string.value_off) else res.getString(R.string.setting_processing_width_value, it) },
            ) { scope.launch { repo.setProcessingMaxWidth(it) } }
            SliderPreference(
                title = stringResource(R.string.setting_output_width),
                value = s.outputMaxWidth,
                range = 0..6000,
                step = 100,
                icon = Icons.Outlined.AspectRatio,
                format = { off0(it) },
            ) { scope.launch { repo.setOutputMaxWidth(it) } }
            SliderPreference(
                title = stringResource(R.string.setting_output_size),
                value = s.outputMaxMegapixels,
                range = 5..100,
                step = 5,
                icon = Icons.Outlined.Image,
                format = { res.getString(R.string.setting_output_size_value, it) },
            ) { scope.launch { repo.setOutputMaxMegapixels(it) } }
            SliderPreference(
                title = stringResource(R.string.setting_quality),
                value = s.quality,
                range = 50..100,
                step = 1,
                icon = Icons.Outlined.HighQuality,
            ) { scope.launch { repo.setQuality(it) } }
            SwitchPreference(
                title = stringResource(R.string.setting_png_to_webp),
                subtitle = stringResource(R.string.setting_png_to_webp_summary),
                checked = s.convertPngToWebp,
            ) { scope.launch { repo.setConvertPngToWebp(it) } }
            Text(
                stringResource(R.string.settings_formats_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            PreferenceHeader(stringResource(R.string.settings_section_backups))
            SwitchPreference(
                title = stringResource(R.string.setting_backups),
                subtitle = stringResource(R.string.setting_backups_summary),
                checked = s.backups,
                icon = Icons.Outlined.Restore,
            ) { v -> if (v) scope.launch { repo.setBackups(true) } else confirmNoBackups = true }
            SliderPreference(
                title = stringResource(R.string.setting_retention),
                value = s.backupRetentionDays,
                range = 0..365,
                step = 1,
                icon = Icons.Outlined.DeleteSweep,
                format = { if (it == 0) res.getString(R.string.value_never) else res.getQuantityString(R.plurals.days, it, it) },
            ) { scope.launch { repo.setBackupRetentionDays(it) } }
            SwitchPreference(
                title = stringResource(R.string.setting_orphans),
                subtitle = stringResource(R.string.setting_orphans_summary),
                checked = s.deleteOrphanBackups,
                icon = Icons.Outlined.DeleteSweep,
            ) { scope.launch { repo.setDeleteOrphanBackups(it) } }

            PreferenceHeader(stringResource(R.string.settings_section_background))
            val askNotifications = com.owlynights.mihonlift.ui.components.rememberNotificationPermissionRequest()
            SwitchPreference(stringResource(R.string.setting_auto_upscale), checked = s.autoUpscaleNewDownloads, icon = Icons.Outlined.Sync) {
                if (it) askNotifications()
                scope.launch { repo.setAutoUpscale(it) }
            }
            SwitchPreference(stringResource(R.string.setting_charging), checked = s.requireCharging, icon = Icons.Outlined.BatteryChargingFull) {
                scope.launch {
                    repo.setRequireCharging(it)
                    constraintsChanged()
                }
            }
            SwitchPreference(stringResource(R.string.setting_battery_not_low), checked = s.requireBatteryNotLow, icon = Icons.Outlined.BatteryStd) {
                scope.launch {
                    repo.setRequireBatteryNotLow(it)
                    constraintsChanged()
                }
            }
            SwitchPreference(stringResource(R.string.setting_idle), checked = s.requireDeviceIdle, icon = Icons.Outlined.Bedtime) {
                scope.launch {
                    repo.setRequireDeviceIdle(it)
                    constraintsChanged()
                }
            }
            SwitchPreference(
                title = stringResource(R.string.setting_thermal),
                subtitle = stringResource(if (s.thermalPause) R.string.setting_thermal_on else R.string.setting_thermal_off),
                checked = s.thermalPause,
                icon = Icons.Outlined.Thermostat,
            ) { scope.launch { repo.setThermalPause(it) } }
            UnrestrictedBackgroundPreference()

            PreferenceHeader(stringResource(R.string.settings_section_storage))
            TextPreference(
                title = stringResource(R.string.setting_folder),
                subtitle = folderName ?: stringResource(R.string.setting_folder_missing),
                icon = Icons.Outlined.Folder,
                onClick = { picker.launch(null) },
            )

            PreferenceHeader(stringResource(R.string.settings_section_privacy))
            SwitchPreference(
                title = stringResource(R.string.setting_analytics),
                subtitle = stringResource(R.string.setting_analytics_summary),
                checked = s.analyticsEnabled,
                icon = Icons.Outlined.Insights,
            ) { scope.launch { repo.setAnalyticsEnabled(it) } }
            if (!com.owlynights.mihonlift.BuildConfig.COMMIT_BUILD) SwitchPreference(
                title = stringResource(R.string.setting_updates),
                subtitle = stringResource(R.string.setting_updates_summary),
                checked = s.checkForUpdates,
                icon = Icons.Outlined.SystemUpdate,
            ) { scope.launch { repo.setCheckForUpdates(it) } }

            PreferenceHeader(stringResource(R.string.settings_section_appearance))
            ListPreference(
                title = stringResource(R.string.setting_language),
                value = AppLanguage.current(),
                entries = listOf<Pair<String?, String>>(null to stringResource(R.string.language_system)) +
                    AppLanguage.available.map { it to AppLanguage.displayName(it) },
                icon = Icons.Outlined.Language,
            ) {
                AppLanguage.set(it)
                // Notification channel names follow the language too.
                com.owlynights.mihonlift.work.Notifications.createChannels(ctx)
            }
            ListPreference(
                title = stringResource(R.string.setting_theme),
                value = s.themeMode,
                entries = listOf(0 to stringResource(R.string.theme_system), 1 to stringResource(R.string.theme_light), 2 to stringResource(R.string.theme_dark)),
                icon = Icons.Outlined.Palette,
            ) { scope.launch { repo.setThemeMode(it) } }

            Text(
                stringResource(R.string.settings_id_note, s.configHash),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }

    if (confirmNoBackups) {
        AlertDialog(
            onDismissRequest = { confirmNoBackups = false },
            title = { Text(stringResource(R.string.backups_off_title)) },
            text = { Text(stringResource(R.string.backups_off_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmNoBackups = false
                    scope.launch { repo.setBackups(false) }
                }) { Text(stringResource(R.string.action_turn_off), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmNoBackups = false }) { Text(stringResource(R.string.action_cancel)) } },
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
    val exempt = com.owlynights.mihonlift.ui.components.rememberBatteryExempt()
    TextPreference(
        title = stringResource(R.string.setting_unrestricted),
        subtitle = stringResource(if (exempt) R.string.setting_unrestricted_on else R.string.setting_unrestricted_off),
        icon = Icons.Outlined.BatterySaver,
        onClick = { com.owlynights.mihonlift.ui.components.openBatteryExemption(context, exempt) },
    )
}
