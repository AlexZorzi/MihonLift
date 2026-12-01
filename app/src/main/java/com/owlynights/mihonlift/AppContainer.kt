package com.owlynights.mihonlift

import com.owlynights.mihonlift.i18n.localized
import android.content.Context
import android.net.Uri
import com.owlynights.mihonlift.data.AppDatabase
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.data.ChapterStatus
import com.owlynights.mihonlift.data.PageState
import com.owlynights.mihonlift.data.ChapterType
import com.owlynights.mihonlift.data.SettingsRepository
import com.owlynights.mihonlift.engine.PageUpscaler
import com.owlynights.mihonlift.storage.BackupStore
import com.owlynights.mihonlift.storage.ChapterIo
import com.owlynights.mihonlift.storage.LibraryScanner
import com.owlynights.mihonlift.storage.MihonLocation
import com.owlynights.mihonlift.storage.ScanResult
import com.owlynights.mihonlift.ui.CoverCache
import com.owlynights.mihonlift.work.WorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class UpscaleProgress(
    val running: Boolean = false,
    /** Non-null while paused, with the reason. */
    val pausedReason: String? = null,
    /** Waiting for a fresh download to settle; the queue offers "Start now". */
    val settling: Boolean = false,
    /** Seconds left of the settle wait while [settling]. */
    val settleSecondsLeft: Int = 0,
    /** Paused because the phone is hot; the queue offers "Continue anyway". */
    val hot: Boolean = false,
    val chapterPath: String? = null,
    val manga: String? = null,
    val chapter: String? = null,
    val page: Int = 0,
    val pageTotal: Int = 0,
    val pageName: String? = null,
    val chaptersDone: Int = 0,
    val chaptersTotal: Int = 0,
    val avgPageMillis: Long = 0,
    val pagesThisRun: Int = 0,
)

data class ScanState(val scanning: Boolean = false, val last: ScanResult? = null, val error: String? = null, val at: Long = 0)

class AppContainer(val context: Context) {
    val db: AppDatabase = AppDatabase.create(context)
    val settings = SettingsRepository(context)
    val upscaler = PageUpscaler(context)
    val covers = CoverCache(context, this)

    /**
     * Process-wide scope for user actions. Screens call the suspend actions below from their own
     * composition scopes; running the work here means leaving a screen (e.g. onboarding switching to
     * the library) only stops *waiting* for a scan or restore, it never cancels one half-way.
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun <T> detached(block: suspend () -> T): T = appScope.async { block() }.await()

    init {
        startSettingsMirror()
    }

    /**
     * Mirrors the settings next to the backups in the Mihon folder, so a reinstall can restore them.
     * Only once onboarding is done: until then the folder may hold a previous install's copy that
     * the user hasn't decided about yet.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun startSettingsMirror() {
        appScope.launch {
            combine(settings.exportableValues, settings.settings) { values, s -> if (s.onboardingDone && s.treeUri != null) values else null }
                .distinctUntilChanged()
                .debounce(3_000)
                .collect { values ->
                    if (values == null) return@collect
                    runCatching { chapterIo()?.writeSettingsCopy(settings.settingsCopy(values)) }
                        .onFailure { android.util.Log.w("AppContainer", "Could not save the settings copy", it) }
                }
        }
    }

    /** What an earlier MihonLift installation left in a Mihon folder (shown during setup). */
    data class PreviousInstall(val backedUpChapters: Int, val settingsCopy: org.json.JSONObject?) {
        val savedAt: Long get() = settingsCopy?.optLong("savedAt") ?: 0L
        val isEmpty: Boolean get() = backedUpChapters == 0 && settingsCopy == null
    }

    /**
     * Finishes onboarding with the picked folder. Runs in the app scope, so the setup screen going
     * away (or being recreated) can never stop it half-way; every step is logged with its timing.
     */
    suspend fun completeOnboarding(treeUri: Uri, restoreCopy: org.json.JSONObject?) = detached {
        val tag = "Onboarding"
        val t0 = System.currentTimeMillis()
        fun step(what: String) = android.util.Log.i(tag, "$what (+${System.currentTimeMillis() - t0} ms)")
        step("Get started: ${treeUri.lastPathSegment}")
        settings.setTreeUri(treeUri.toString())
        step("folder saved")
        invalidateLocation()
        if (restoreCopy != null) {
            settings.importCopy(restoreCopy)
            step("settings restored from the folder")
        }
        settings.setOnboardingDone(true)
        step("onboarding done")
        // The first scan can take a while on a big library: don't make the switch wait for it.
        appScope.launch {
            val r = scanNow()
            step("first scan: ${r?.chapters ?: "failed"} chapters")
        }
    }

    suspend fun previousInstall(treeUri: Uri): PreviousInstall? = withContext(Dispatchers.IO) {
        runCatching {
            val loc = MihonLocation.resolve(context, treeUri) ?: return@runCatching null
            val store = BackupStore.create(context, loc)
            val copy = runCatching { store.readMeta(BackupStore.SETTINGS_FILE)?.let { org.json.JSONObject(it.decodeToString()) } }.getOrNull()
            PreviousInstall(runCatching { store.listChapters().size }.getOrDefault(0), copy).takeUnless { it.isEmpty }
        }.getOrNull()
    }

    /** Held while a chapter is being written (worker) or restored (UI), so they never overlap. */
    val writeLock = Mutex()

    private val _progress = MutableStateFlow(UpscaleProgress())
    val progress: StateFlow<UpscaleProgress> = _progress.asStateFlow()
    fun updateProgress(block: (UpscaleProgress) -> UpscaleProgress) = _progress.update(block)

    private val _skipSettle = MutableStateFlow(false)

    /** True after the user tapped "Start now" during the settle wait; the worker clears it. */
    val skipSettle: StateFlow<Boolean> = _skipSettle.asStateFlow()

    fun skipSettleWait() {
        _skipSettle.value = true
    }

    fun clearSkipSettle() {
        _skipSettle.value = false
    }

    private val _ignoreHeat = MutableStateFlow(false)

    /** True after "Continue anyway" during a heat pause; lasts until the current queue run ends. */
    val ignoreHeat: StateFlow<Boolean> = _ignoreHeat.asStateFlow()

    fun ignoreHeatForThisRun() {
        _ignoreHeat.value = true
    }

    fun clearIgnoreHeat() {
        _ignoreHeat.value = false
    }

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()
    private val scanMutex = Mutex()

    private var cached: Triple<String, MihonLocation, ChapterIo>? = null

    @Synchronized
    private fun cachedFor(uri: String): Pair<MihonLocation, ChapterIo>? {
        cached?.let { if (it.first == uri) return it.second to it.third }
        val loc = MihonLocation.resolve(context, Uri.parse(uri)) ?: return null
        val io = ChapterIo(context, loc, BackupStore.create(context, loc), db.pages(), upscaler)
        cached = Triple(uri, loc, io)
        return loc to io
    }

    suspend fun location(): MihonLocation? = withContext(Dispatchers.IO) {
        settings.current().treeUri?.let { cachedFor(it)?.first }
    }

    suspend fun chapterIo(): ChapterIo? = withContext(Dispatchers.IO) {
        settings.current().treeUri?.let { cachedFor(it)?.second }
    }

    suspend fun backupStore(): BackupStore? = location()?.let { BackupStore.create(context, it) }

    @Synchronized
    fun invalidateLocation() {
        cached = null
    }

    // ------------------------------------------------------------------ actions

    suspend fun scanNow(): ScanResult? = detached {
        scanMutex.withLock {
            _scan.update { it.copy(scanning = true, error = null) }
            try {
                val s = settings.current()
                val loc = location() ?: throw IllegalStateException(context.localized().getString(R.string.error_folder_not_accessible_long))
                val io = chapterIo()!!
                val r = LibraryScanner(db).scan(loc, io, s)
                _scan.update { ScanState(false, r, null, System.currentTimeMillis()) }
                if (r.redownloadedPaths.isNotEmpty()) {
                    // Mihon downloaded these chapters again: the old originals must never be mistaken
                    // for the new ones. Wait for the write lock (fair, so before the worker's next
                    // chapter) without holding up the scan.
                    appScope.launch { writeLock.withLock { io.deleteBackups(r.redownloadedPaths) } }
                }
                // Never while a chapter is being written or restored (the worker holds writeLock for a
                // whole chapter, and may itself be the caller): skip, the next scan cleans up.
                if (s.deleteOrphanBackups && writeLock.tryLock()) {
                    try {
                        val tracked = db.chapters().getAll().mapTo(HashSet()) { it.relPath }
                        runCatching { io.deleteOrphanOriginals(r.present, tracked) }
                            .onFailure { android.util.Log.w("AppContainer", "Orphan cleanup failed", it) }
                    } finally {
                        writeLock.unlock()
                    }
                }
                if (r.autoQueued > 0) WorkScheduler.startUpscale(context, s)
                r
            } catch (e: CancellationException) {
                _scan.update { it.copy(scanning = false) }
                throw e
            } catch (e: Exception) {
                _scan.update { it.copy(scanning = false, error = e.message ?: e.javaClass.simpleName) }
                null
            }
        }
    }

    /** Adds chapters to the queue. Up-to-date chapters are skipped unless [force]. */
    suspend fun enqueue(chapters: List<ChapterEntity>, force: Boolean = false, startNow: Boolean = false): Int = detached {
        val s = settings.current()
        val now = System.currentTimeMillis()
        var n = 0
        for ((i, c) in chapters.withIndex()) {
            val fresh = db.chapters().get(c.relPath) ?: continue
            if (fresh.status == ChapterStatus.RUNNING || fresh.status == ChapterStatus.PENDING || fresh.status == ChapterStatus.GONE) continue
            // Upscaled already, whatever the settings were: changed settings apply to new chapters only.
            val upToDate = fresh.status in setOf(ChapterStatus.DONE, ChapterStatus.SKIPPED)
            if (upToDate && !force) continue
            if (force) db.pages().invalidate(fresh.relPath)
            db.chapters().upsert(
                fresh.copy(
                    status = ChapterStatus.PENDING,
                    queuedAt = now + i,
                    lastError = null,
                    // Forcing an up-to-date chapter: forget the hash so the pages are redone from the originals.
                    configHash = if (upToDate) null else fresh.configHash,
                ),
            )
            n++
        }
        if (n > 0) {
            if (startNow) WorkScheduler.startNow(context, s) else WorkScheduler.startUpscale(context, s)
        }
        n
    }

    /** Takes chapters out of the queue. Ones not upscaled yet stay out: auto-upscale won't re-add them. */
    suspend fun dequeue(chapters: List<ChapterEntity>) = detached {
        for (c in chapters) {
            val fresh = db.chapters().get(c.relPath) ?: continue
            if (fresh.status != ChapterStatus.PENDING) continue
            db.chapters().upsert(afterDequeue(fresh))
        }
    }

    suspend fun clearQueue() = detached {
        for (c in db.chapters().getAll().filter { it.status == ChapterStatus.PENDING }) {
            db.chapters().upsert(afterDequeue(c))
        }
    }

    private suspend fun afterDequeue(c: ChapterEntity): ChapterEntity {
        if (c.configHash != null) return c.copy(status = ChapterStatus.DONE, queuedAt = 0)
        // A folder chapter stopped part way keeps the pages it finished (written in place): count them.
        val done = if (c.type == ChapterType.FOLDER) db.pages().forChapter(c.relPath).count { it.state == PageState.DONE } else 0
        return c.copy(status = ChapterStatus.EXCLUDED, queuedAt = 0, pagesDone = done)
    }

    data class RestoreSummary(val chapters: Int, val failed: Int, val firstError: String?)

    suspend fun restore(chapters: List<ChapterEntity>): RestoreSummary = detached {
        val io = chapterIo() ?: return@detached RestoreSummary(0, chapters.size, context.localized().getString(R.string.error_folder_not_accessible))
        var ok = 0
        var failed = 0
        var firstError: String? = null
        for (c in chapters) {
            writeLock.withLock {
                val fresh = db.chapters().get(c.relPath) ?: return@withLock
                if (fresh.status == ChapterStatus.RUNNING) {
                    failed++
                    firstError = firstError ?: context.localized().getString(R.string.error_being_upscaled, fresh.name)
                    return@withLock
                }
                val r = io.restore(fresh)
                if (r.error == null && r.fingerprint != null) {
                    ok++
                    db.chapters().upsert(
                        fresh.copy(
                            status = ChapterStatus.RESTORED,
                            configHash = null,
                            configSummary = null,
                            doneFingerprint = r.fingerprint,
                            fingerprint = r.fingerprint,
                            hasBackup = false,
                            pagesDone = 0,
                            pagesSkipped = 0,
                            lastError = null,
                            bytesAfter = 0,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                } else {
                    failed++
                    firstError = firstError ?: r.error
                    db.chapters().upsert(fresh.copy(lastError = r.error, fingerprint = r.fingerprint ?: fresh.fingerprint))
                }
            }
        }
        RestoreSummary(ok, failed, firstError)
    }
}
