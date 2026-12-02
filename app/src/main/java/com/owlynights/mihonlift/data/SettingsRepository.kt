package com.owlynights.mihonlift.data

import com.owlynights.mihonlift.R
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.owlynights.mihonlift.engine.EngineConfig
import com.owlynights.mihonlift.engine.ProcessingBackend
import com.owlynights.mihonlift.engine.UpscaleModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.security.MessageDigest

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** A model chosen for one manga instead of the default ([AppSettings.forManga]). */
data class MangaOverride(val model: UpscaleModel, val scale: Int, val noise: Int) {
    fun toJson(): JSONObject = JSONObject().put("model", model.id).put("scale", scale).put("noise", noise)

    companion object {
        fun fromJson(o: JSONObject): MangaOverride? {
            val model = UpscaleModel.entries.firstOrNull { it.id == o.optString("model") } ?: return null
            return MangaOverride(model, model.effectiveScale(o.optInt("scale", 2)), o.optInt("noise", model.defaultNoise))
        }

        fun parse(json: String?): Map<String, MangaOverride> = runCatching {
            val o = JSONObject(json ?: return emptyMap())
            o.keys().asSequence().mapNotNull { k -> o.optJSONObject(k)?.let(::fromJson)?.let { k to it } }.toMap()
        }.getOrDefault(emptyMap())

        fun serialize(map: Map<String, MangaOverride>): String =
            JSONObject().apply { map.forEach { (k, v) -> put(k, v.toJson()) } }.toString()
    }
}

data class AppSettings(
    val treeUri: String? = null,
    val model: UpscaleModel = UpscaleModel.REAL_CUGAN_SE,
    /** Model for pages detected as color (e.g. manhwa); null = [model] for every page. */
    val colorModel: UpscaleModel? = null,
    val scale: Int = 2,
    val noise: Int = UpscaleModel.REAL_CUGAN_SE.defaultNoise,
    /** 0: FP16, 1: FP32, 3: BF16 */
    val precision: Int = 0,
    /** GPU or NPU. Not part of [configHash]: every backend runs the same model. */
    val backend: ProcessingBackend = ProcessingBackend.AUTO,
    val tileSize: Int = 128,
    val tileSleepMs: Int = 0,
    /** Skip pages whose source width is already >= this. 0 = never skip. */
    val skipIfWidthAtLeast: Int = 1600,
    /** Pre-scale the input down to this width before upscaling. 0 = off. */
    val processingMaxWidth: Int = 0,
    /** Downscale the result to at most this width. 0 = off. */
    val outputMaxWidth: Int = 2400,
    /** Downscale the result to at most this many megapixels. */
    val outputMaxMegapixels: Int = 40,
    val quality: Int = 90,
    val convertPngToWebp: Boolean = false,
    val backups: Boolean = true,
    /** Delete backups older than N days. 0 = keep forever. */
    val backupRetentionDays: Int = 0,
    /** Delete the originals of chapters that no longer exist in Mihon (manga removed, chapter deleted). */
    val deleteOrphanBackups: Boolean = true,
    val requireCharging: Boolean = true,
    val requireBatteryNotLow: Boolean = true,
    val requireDeviceIdle: Boolean = false,
    /** Pause the queue while Android reports severe heat (or worse). */
    val thermalPause: Boolean = true,
    val autoUpscaleNewDownloads: Boolean = false,
    val excludedSources: Set<String> = emptySet(),
    val excludedManga: Set<String> = emptySet(),
    /** mangaKey ("source/manga") -> model used for that manga instead of the default. */
    val mangaOverrides: Map<String, MangaOverride> = emptyMap(),
    val onboardingDone: Boolean = false,
    /** 0 = follow system, 1 = light, 2 = dark */
    val themeMode: Int = 0,
    /** Anonymous usage statistics and crash reports. On by default; asked on first run. */
    val analyticsEnabled: Boolean = true,
    /** Check GitHub for a new release once a day (release builds only). */
    val checkForUpdates: Boolean = true,
    /** Download models only on Wi-Fi (unmetered networks). */
    val modelsWifiOnly: Boolean = false,
    /** Show "models are now downloaded separately": set once when updating from 1.0.1. */
    val modelsNotice: Boolean = false,
) {
    val engineConfig: EngineConfig
        get() = EngineConfig(model, scale, noise, precision, tileSize, tileSleepMs, backend)

    /**
     * The models a chapter needs with these settings: the model, and the one chosen for color
     * pages. (MangaJaNai's own color fallback, IllustrationJaNai denoise, is optional: used when
     * it's downloaded, never fetched for it.)
     */
    val neededModels: List<UpscaleModel>
        get() = listOfNotNull(model, colorModel).distinct()

    /** The engine config for one page: [colorModel] (at its default denoise) for color pages, when set. */
    fun engineConfigFor(color: Boolean): EngineConfig {
        // MangaJaNai is for black-and-white pages only: color pages default to IllustrationJaNai,
        // like MangaJaNai's own converter.
        val janaiColor = UpscaleModel.ILLUSTRATIONJANAI.takeIf { model == UpscaleModel.MANGAJANAI }
        val cm = (colorModel ?: janaiColor)?.takeIf { color && it != model } ?: return engineConfig
        return EngineConfig(cm, cm.effectiveScale(scale), cm.defaultNoise, precision, tileSize, tileSleepMs, backend)
    }

    /**
     * Hash of everything that affects the written output. Stored per chapter; a different value
     * marks the chapter "outdated". Performance knobs (tile size / sleep) are deliberately excluded.
     */
    val configHash: String
        get() {
            val cfg = engineConfig
            val key = listOf(
                "v1",
                cfg.model.id,
                cfg.effectiveScale,
                cfg.effectiveNoise,
                precision,
                skipIfWidthAtLeast,
                processingMaxWidth,
                outputMaxWidth,
                outputMaxMegapixels,
                quality,
                convertPngToWebp,
                // Only when set, so adding the option didn't mark every finished chapter outdated.
            ).plus(listOfNotNull(colorModel?.let { "color=${it.id}" })).joinToString("|")
            val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }

    /** "Real-CUGAN SE · 2x · Conservative", in the app's language. */
    fun configSummary(context: Context): String {
        val cfg = engineConfig
        val noiseLabel = cfg.model.noiseLabelRes(cfg.effectiveNoise)?.let { context.getString(it) }
        return listOfNotNull(
            cfg.model.label,
            "${cfg.effectiveScale}x",
            noiseLabel,
            colorModel?.let { context.getString(R.string.summary_color_model, it.label) },
        ).joinToString(" · ")
    }

    fun isExcluded(source: String, mangaKey: String): Boolean = source in excludedSources || mangaKey in excludedManga

    /**
     * The settings a chapter of [mangaKey] is upscaled with: its own model, scale and denoise when
     * set (for every page, so no color-page model), the defaults otherwise. Use it wherever a
     * chapter's configHash / summary is compared or shown, so an override isn't "outdated".
     */
    fun forManga(mangaKey: String): AppSettings {
        val o = mangaOverrides[mangaKey] ?: return this
        return copy(model = o.model, scale = o.scale, noise = o.noise, colorModel = null, mangaOverrides = emptyMap())
    }

    fun hasOverride(mangaKey: String): Boolean = mangaKey in mangaOverrides
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val treeUri = stringPreferencesKey("tree_uri")
        val model = stringPreferencesKey("model")
        val colorModel = stringPreferencesKey("color_model")
        val scale = intPreferencesKey("scale")
        val noise = intPreferencesKey("noise")
        val precision = intPreferencesKey("precision")
        val backend = stringPreferencesKey("backend")
        val tileSize = intPreferencesKey("tile_size")
        val tileSleepMs = intPreferencesKey("tile_sleep_ms")
        val skipIfWidthAtLeast = intPreferencesKey("skip_width")
        val processingMaxWidth = intPreferencesKey("processing_max_width")
        val outputMaxWidth = intPreferencesKey("output_max_width")
        val outputMaxMegapixels = intPreferencesKey("output_max_mp")
        val quality = intPreferencesKey("quality")
        val convertPngToWebp = booleanPreferencesKey("png_to_webp")
        val backups = booleanPreferencesKey("backups")
        val backupRetentionDays = intPreferencesKey("backup_retention_days")
        val deleteOrphanBackups = booleanPreferencesKey("delete_orphan_backups")
        val requireCharging = booleanPreferencesKey("require_charging")
        val requireBatteryNotLow = booleanPreferencesKey("require_battery_not_low")
        val requireDeviceIdle = booleanPreferencesKey("require_device_idle")
        val thermalPause = booleanPreferencesKey("thermal_pause")
        val autoUpscale = booleanPreferencesKey("auto_upscale")
        val excludedSources = stringSetPreferencesKey("excluded_sources")
        val excludedManga = stringSetPreferencesKey("excluded_manga")
        val mangaOverrides = stringPreferencesKey("manga_overrides")
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val themeMode = intPreferencesKey("theme_mode")
        val analytics = booleanPreferencesKey("analytics_enabled")
        val checkForUpdates = booleanPreferencesKey("check_for_updates")
        val modelsWifiOnly = booleanPreferencesKey("models_wifi_only")
        val modelsNotice = booleanPreferencesKey("models_notice")
        val lastVersionCode = intPreferencesKey("last_version_code")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        val d = AppSettings()
        val model = UpscaleModel.fromId(p[Keys.model])
        AppSettings(
            treeUri = p[Keys.treeUri],
            model = model,
            colorModel = p[Keys.colorModel]?.let { id -> UpscaleModel.entries.firstOrNull { it.id == id } },
            scale = p[Keys.scale] ?: d.scale,
            noise = p[Keys.noise] ?: model.defaultNoise,
            precision = p[Keys.precision] ?: d.precision,
            backend = ProcessingBackend.fromId(p[Keys.backend]),
            tileSize = p[Keys.tileSize] ?: d.tileSize,
            tileSleepMs = p[Keys.tileSleepMs] ?: d.tileSleepMs,
            skipIfWidthAtLeast = p[Keys.skipIfWidthAtLeast] ?: d.skipIfWidthAtLeast,
            processingMaxWidth = p[Keys.processingMaxWidth] ?: d.processingMaxWidth,
            outputMaxWidth = p[Keys.outputMaxWidth] ?: d.outputMaxWidth,
            outputMaxMegapixels = p[Keys.outputMaxMegapixels] ?: d.outputMaxMegapixels,
            quality = p[Keys.quality] ?: d.quality,
            convertPngToWebp = p[Keys.convertPngToWebp] ?: d.convertPngToWebp,
            backups = p[Keys.backups] ?: d.backups,
            backupRetentionDays = p[Keys.backupRetentionDays] ?: d.backupRetentionDays,
            deleteOrphanBackups = p[Keys.deleteOrphanBackups] ?: d.deleteOrphanBackups,
            requireCharging = p[Keys.requireCharging] ?: d.requireCharging,
            requireBatteryNotLow = p[Keys.requireBatteryNotLow] ?: d.requireBatteryNotLow,
            requireDeviceIdle = p[Keys.requireDeviceIdle] ?: d.requireDeviceIdle,
            thermalPause = p[Keys.thermalPause] ?: d.thermalPause,
            autoUpscaleNewDownloads = p[Keys.autoUpscale] ?: d.autoUpscaleNewDownloads,
            excludedSources = p[Keys.excludedSources] ?: emptySet(),
            excludedManga = p[Keys.excludedManga] ?: emptySet(),
            mangaOverrides = MangaOverride.parse(p[Keys.mangaOverrides]),
            onboardingDone = p[Keys.onboardingDone] ?: false,
            themeMode = p[Keys.themeMode] ?: 0,
            analyticsEnabled = p[Keys.analytics] ?: d.analyticsEnabled,
            checkForUpdates = p[Keys.checkForUpdates] ?: d.checkForUpdates,
            modelsWifiOnly = p[Keys.modelsWifiOnly] ?: d.modelsWifiOnly,
            modelsNotice = p[Keys.modelsNotice] ?: false,
        )
    }

    /**
     * Records this app version. An install that was already set up but never recorded a version
     * is an update from 1.0.1 (the last release with every model built in): it gets the notice
     * that models are now downloaded separately. New installs don't.
     */
    suspend fun recordLaunch(versionCode: Int) = edit {
        if (it[Keys.lastVersionCode] == null && it[Keys.onboardingDone] == true) it[Keys.modelsNotice] = true
        it[Keys.lastVersionCode] = versionCode
    }

    suspend fun dismissModelsNotice() = edit { it[Keys.modelsNotice] = false }
    suspend fun setModelsWifiOnly(v: Boolean) = edit { it[Keys.modelsWifiOnly] = v }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setTreeUri(uri: String?) = edit { if (uri == null) it.remove(Keys.treeUri) else it[Keys.treeUri] = uri }
    suspend fun setOnboardingDone(done: Boolean) = edit { it[Keys.onboardingDone] = done }
    suspend fun setModel(model: UpscaleModel) = edit {
        it[Keys.model] = model.id
        it[Keys.noise] = model.defaultNoise
        it[Keys.scale] = model.effectiveScale(it[Keys.scale] ?: 2)
    }
    suspend fun setColorModel(m: UpscaleModel?) = edit { if (m == null) it.remove(Keys.colorModel) else it[Keys.colorModel] = m.id }
    suspend fun setScale(v: Int) = edit { it[Keys.scale] = v }
    suspend fun setNoise(v: Int) = edit { it[Keys.noise] = v }
    suspend fun setPrecision(v: Int) = edit { it[Keys.precision] = v }
    suspend fun setBackend(v: ProcessingBackend) = edit { it[Keys.backend] = v.id }
    suspend fun setTileSize(v: Int) = edit { it[Keys.tileSize] = v }
    suspend fun setTileSleepMs(v: Int) = edit { it[Keys.tileSleepMs] = v }
    suspend fun setSkipIfWidthAtLeast(v: Int) = edit { it[Keys.skipIfWidthAtLeast] = v }
    suspend fun setProcessingMaxWidth(v: Int) = edit { it[Keys.processingMaxWidth] = v }
    suspend fun setOutputMaxWidth(v: Int) = edit { it[Keys.outputMaxWidth] = v }
    suspend fun setOutputMaxMegapixels(v: Int) = edit { it[Keys.outputMaxMegapixels] = v }
    suspend fun setQuality(v: Int) = edit { it[Keys.quality] = v }
    suspend fun setConvertPngToWebp(v: Boolean) = edit { it[Keys.convertPngToWebp] = v }
    suspend fun setBackups(v: Boolean) = edit { it[Keys.backups] = v }
    suspend fun setBackupRetentionDays(v: Int) = edit { it[Keys.backupRetentionDays] = v }
    suspend fun setDeleteOrphanBackups(v: Boolean) = edit { it[Keys.deleteOrphanBackups] = v }
    suspend fun setRequireCharging(v: Boolean) = edit { it[Keys.requireCharging] = v }
    suspend fun setRequireBatteryNotLow(v: Boolean) = edit { it[Keys.requireBatteryNotLow] = v }
    suspend fun setRequireDeviceIdle(v: Boolean) = edit { it[Keys.requireDeviceIdle] = v }
    suspend fun setThermalPause(v: Boolean) = edit { it[Keys.thermalPause] = v }
    suspend fun setAutoUpscale(v: Boolean) = edit { it[Keys.autoUpscale] = v }
    suspend fun setThemeMode(v: Int) = edit { it[Keys.themeMode] = v }
    suspend fun setAnalyticsEnabled(v: Boolean) = edit { it[Keys.analytics] = v }
    suspend fun setCheckForUpdates(v: Boolean) = edit { it[Keys.checkForUpdates] = v }

    suspend fun setSourceExcluded(source: String, excluded: Boolean) = edit {
        val cur = it[Keys.excludedSources] ?: emptySet()
        it[Keys.excludedSources] = if (excluded) cur + source else cur - source
    }

    /** null: back to the default model. */
    suspend fun setMangaOverride(mangaKey: String, override: MangaOverride?) = edit {
        val cur = MangaOverride.parse(it[Keys.mangaOverrides])
        val next = if (override == null) cur - mangaKey else cur + (mangaKey to override)
        if (next.isEmpty()) it.remove(Keys.mangaOverrides) else it[Keys.mangaOverrides] = MangaOverride.serialize(next)
    }

    suspend fun setMangaExcluded(mangaKey: String, excluded: Boolean) = edit {
        val cur = it[Keys.excludedManga] ?: emptySet()
        it[Keys.excludedManga] = if (excluded) cur + mangaKey else cur - mangaKey
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit { block(it) }
    }

    // ------------------------------------------------------------ settings copy (reinstall)

    /**
     * Every stored setting except the ones tied to this installation, as JSON values tagged with
     * their type. Mirrored to the Mihon folder so a reinstall can restore them (see AppContainer).
     */
    val exportableValues: Flow<String> = context.dataStore.data.map { valuesJson(it).toString() }

    private fun valuesJson(p: Preferences): JSONObject {
        val values = JSONObject()
        for ((key, v) in p.asMap()) {
            if (key.name in NOT_EXPORTED) continue
            val entry = when (v) {
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                is String -> JSONObject().put("t", "s").put("v", v)
                is Set<*> -> JSONObject().put("t", "ss").put("v", org.json.JSONArray(v.map { it.toString() }))
                else -> continue
            }
            values.put(key.name, entry)
        }
        return values
    }

    fun settingsCopy(valuesJson: String): JSONObject = JSONObject()
        .put("app", "MihonLift")
        .put("format", 1)
        .put("appVersion", com.owlynights.mihonlift.BuildConfig.VERSION_NAME)
        .put("savedAt", System.currentTimeMillis())
        .put("values", JSONObject(valuesJson))

    /** Applies a settings copy written by [settingsCopy]; unknown or mistyped entries are skipped. */
    suspend fun importCopy(copy: JSONObject) {
        val values = copy.optJSONObject("values") ?: return
        edit { prefs ->
            for (name in values.keys()) {
                if (name in NOT_EXPORTED) continue
                val e = values.optJSONObject(name) ?: continue
                runCatching {
                    when (e.getString("t")) {
                        "b" -> prefs[booleanPreferencesKey(name)] = e.getBoolean("v")
                        "i" -> prefs[intPreferencesKey(name)] = e.getInt("v")
                        "l" -> prefs[androidx.datastore.preferences.core.longPreferencesKey(name)] = e.getLong("v")
                        "f" -> prefs[androidx.datastore.preferences.core.floatPreferencesKey(name)] = e.getDouble("v").toFloat()
                        "s" -> prefs[stringPreferencesKey(name)] = e.getString("v")
                        "ss" -> {
                            val arr = e.getJSONArray("v")
                            prefs[stringSetPreferencesKey(name)] = (0 until arr.length()).map { arr.getString(it) }.toSet()
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Tied to this installation / asked again on first run: never copied between installs. */
        private val NOT_EXPORTED = setOf("tree_uri", "onboarding_done", "analytics_enabled", "models_notice", "last_version_code")
    }
}
