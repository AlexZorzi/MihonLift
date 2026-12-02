package com.owlynights.mihonlift.work

import com.owlynights.mihonlift.i18n.localized
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.owlynights.mihonlift.MainActivity
import com.owlynights.mihonlift.MihonLiftApp
import com.owlynights.mihonlift.R
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.data.ChapterStatus
import com.owlynights.mihonlift.engine.UpscaleEngine
import com.owlynights.mihonlift.storage.ChapterOutcome
import com.owlynights.mihonlift.storage.LibraryScanner
import com.owlynights.mihonlift.storage.ProcessControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

object WorkScheduler {
    const val UPSCALE = "upscale"
    private const val SCAN_PERIODIC = "scan-periodic"
    private const val SCAN_ONCE = "scan-once"

    private fun constraints(s: AppSettings) = Constraints.Builder()
        .setRequiresCharging(s.requireCharging)
        .setRequiresBatteryNotLow(s.requireBatteryNotLow)
        .setRequiresDeviceIdle(s.requireDeviceIdle)
        .build()

    /** Starts the queue worker (respecting the charging / battery / idle constraints). */
    fun startUpscale(context: Context, s: AppSettings) {
        val req = OneTimeWorkRequestBuilder<UpscaleWorker>()
            .setConstraints(constraints(s))
            .addTag(UPSCALE)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UPSCALE, ExistingWorkPolicy.KEEP, req)
    }

    /** Starts the queue now, ignoring constraints (manual "Start now"). Keeps a worker that is already running. */
    suspend fun startNow(context: Context, s: AppSettings) {
        val wm = WorkManager.getInstance(context)
        val running = wm.getWorkInfosForUniqueWorkFlow(UPSCALE).first().any { it.state == WorkInfo.State.RUNNING }
        if (running) return
        val req = OneTimeWorkRequestBuilder<UpscaleWorker>().addTag(UPSCALE).build()
        wm.enqueueUniqueWork(UPSCALE, ExistingWorkPolicy.REPLACE, req)
    }

    /** A worker still waiting for its constraints picks up changed settings. */
    suspend fun reapplyConstraints(context: Context, s: AppSettings) {
        val wm = WorkManager.getInstance(context)
        if (wm.getWorkInfosForUniqueWorkFlow(UPSCALE).first().any { it.state == WorkInfo.State.ENQUEUED }) {
            val req = OneTimeWorkRequestBuilder<UpscaleWorker>().setConstraints(constraints(s)).addTag(UPSCALE).build()
            wm.enqueueUniqueWork(UPSCALE, ExistingWorkPolicy.REPLACE, req)
        }
    }

    fun pause(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UPSCALE)
    }

    fun observeUpscale(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UPSCALE)

    fun schedulePeriodicScan(context: Context) {
        val req = PeriodicWorkRequestBuilder<ScanWorker>(1, TimeUnit.HOURS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(SCAN_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun scanOnce(context: Context) {
        val req = OneTimeWorkRequestBuilder<ScanWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(SCAN_ONCE, ExistingWorkPolicy.KEEP, req)
    }

    private const val WATCH_DOWNLOADS = "watch-downloads"

    /**
     * Runs [DownloadWatchWorker] when files change in shared storage, so a chapter Mihon just
     * downloaded is found within a minute instead of at the next hourly scan. Android's media index
     * sees every file written under the Mihon folder (even below .nomedia), and JobScheduler fires
     * the trigger with the app closed. Content triggers fire once: the worker re-arms it.
     */
    fun watchDownloads(context: Context, afterCurrent: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<DownloadWatchWorker>()
            .setConstraints(
                Constraints.Builder()
                    .addContentUriTrigger(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
                    // Batch a burst of page writes into one scan.
                    .setTriggerContentUpdateDelay(20, TimeUnit.SECONDS)
                    .setTriggerContentMaxDelay(90, TimeUnit.SECONDS)
                    .build(),
            )
            .build()
        // From inside the running watcher, queue the next one behind it (KEEP would see itself).
        WorkManager.getInstance(context).enqueueUniqueWork(
            WATCH_DOWNLOADS,
            if (afterCurrent) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
            req,
        )
    }

    fun stopWatchingDownloads(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WATCH_DOWNLOADS)
    }
}

object Notifications {
    const val CHANNEL_UPSCALE = "upscale"
    const val CHANNEL_DONE = "upscale_done"
    const val CHANNEL_UPDATES = "updates"
    const val ID_PROGRESS = 1001
    const val ID_DONE = 1002
    const val ID_QUEUED = 1003
    const val ID_UPDATE = 1004
    const val ID_MODEL_DOWNLOAD = 1005

    /** Creates (or renames, after a language change) the notification channels. */
    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val res = context.localized()
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_UPSCALE, res.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, res.getString(R.string.channel_finished), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_UPDATES, res.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun contentIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/**
 * Drains the Room-backed queue one chapter at a time, as a foreground worker.
 * The queue lives in the database, so after process death / the Android 15 time limit the next run
 * resumes where this one stopped (RUNNING rows go back to PENDING).
 */
class UpscaleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as MihonLiftApp).container

    /** Strings in the app language (also on Android 10-12, where workers don't get it). */
    private val loc get() = applicationContext.localized()
    private val dao = container.db.chapters()
    private val power = context.getSystemService(PowerManager::class.java)
    private var lastNotify = 0L
    private var lastNotifiedPage = -1

    override suspend fun doWork(): Result {
        currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) UpscaleEngine.abort()
        }
        dao.resetRunning()
        container.clearIgnoreHeat()
        runCatching { applicationContext.getSystemService(NotificationManager::class.java).cancel(Notifications.ID_QUEUED) }
        trySetForeground(buildNotification(loc.getString(R.string.notif_starting), null, 0, 0))

        var chaptersDone = 0
        var pagesThisRun = 0
        var avgMillis = 0L
        var emptyChecks = 0
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val next = dao.nextPending()
                if (next == null) {
                    // Re-check once so a chapter queued while we were finishing is not stranded.
                    if (++emptyChecks >= 2) break
                    delay(1500)
                    continue
                }
                emptyChecks = 0
                // This manga's own model, if one was chosen; the defaults otherwise.
                val s = container.settings.current().forManga(next.mangaKey)
                val io = container.chapterIo() ?: run {
                    Log.e(TAG, "Mihon folder not accessible")
                    return Result.failure()
                }

                // Models this chapter needs that aren't on the phone yet: every model but Real-CUGAN SE
                // is a download (More › Models). Fetch them now, or say why the chapter can't run.
                val missing = s.neededModels.filterNot { it.isAvailable(applicationContext) }
                if (missing.isNotEmpty()) {
                    val error = fetchModels(missing, s, next)
                    if (error != null) {
                        dao.upsert(next.copy(status = ChapterStatus.FAILED, lastError = error, queuedAt = 0, updatedAt = System.currentTimeMillis()))
                        continue
                    }
                }

                // Up to date already (same config, untouched since we wrote it)?
                if (next.configHash == s.configHash && next.doneFingerprint == next.fingerprint) {
                    dao.upsert(next.copy(status = ChapterStatus.DONE, queuedAt = 0))
                    continue
                }

                // Mihon may still be writing a freshly downloaded chapter. Our own writes (resumed or
                // re-run chapters) don't count.
                val touchedByUs = next.hasBackup || next.doneFingerprint != null ||
                    container.db.pages().forChapter(next.relPath).isNotEmpty()
                val age = System.currentTimeMillis() - next.lastModified
                if (!touchedByUs && age in 0 until LibraryScanner.SETTLE_MILLIS) {
                    container.clearSkipSettle()
                    var left = LibraryScanner.SETTLE_MILLIS - age
                    while (left > 0 && !container.skipSettle.value) {
                        val secs = (left + 999) / 1000
                        container.updateProgress {
                            it.copy(
                                running = true,
                                pausedReason = loc.getString(R.string.queue_settle_wait, secs / 60, secs % 60),
                                settling = true,
                                settleSecondsLeft = secs.toInt(),
                                manga = next.manga,
                                chapter = next.name,
                                page = 0,
                                pageTotal = next.pageCount,
                            )
                        }
                        // Wakes early when the user taps "Start now".
                        withTimeoutOrNull(minOf(1000L, left)) { container.skipSettle.first { it } }
                        left = LibraryScanner.SETTLE_MILLIS - (System.currentTimeMillis() - next.lastModified)
                    }
                    if (container.skipSettle.value) Log.i(TAG, "Settle wait skipped by the user for ${next.relPath}")
                    container.clearSkipSettle()
                    container.updateProgress { it.copy(pausedReason = null, settling = false) }
                }

                val chaptersTotal = chaptersDone + dao.pendingCount()
                var chapter = next.copy(status = ChapterStatus.RUNNING, pagesDone = 0, pagesSkipped = 0, lastError = null, updatedAt = System.currentTimeMillis())
                dao.upsert(chapter)
                container.updateProgress {
                    it.copy(
                        running = true,
                        pausedReason = null,
                        settling = false,
                        hot = false,
                        chapterPath = chapter.relPath,
                        manga = chapter.manga,
                        chapter = chapter.name,
                        page = 0,
                        pageTotal = chapter.pageCount,
                        chaptersDone = chaptersDone,
                        chaptersTotal = chaptersTotal,
                        avgPageMillis = avgMillis,
                        pagesThisRun = pagesThisRun,
                    )
                }

                val ctl = object : ProcessControl {
                    override suspend fun checkpoint() {
                        currentCoroutineContext().ensureActive()
                        while (isHot() && !heatOverridden()) {
                            val hotText = loc.getString(R.string.queue_paused_hot)
                            container.updateProgress { it.copy(pausedReason = hotText, hot = true) }
                            notify(chapter, hotText, force = true)
                            // Re-check the temperature every 15 s; "Continue anyway" or turning the
                            // setting off resumes at once.
                            withTimeoutOrNull(15_000) {
                                combine(container.ignoreHeat, container.settings.settings) { ignore, st -> ignore || !st.thermalPause }
                                    .first { it }
                            }
                            currentCoroutineContext().ensureActive()
                        }
                        if (container.progress.value.pausedReason != null) container.updateProgress { it.copy(pausedReason = null, hot = false) }
                    }

                    override fun isAborted(): Boolean = isStopped

                    override fun onPage(index: Int, total: Int, name: String) {
                        container.updateProgress { it.copy(page = index, pageTotal = total, pageName = name) }
                        // Pages reused from a stopped run pass in a burst: don't let the 1 s throttle
                        // leave the notification on the first of them.
                        if (notify(chapter, null, force = index == 0 || index - lastNotifiedPage > 1)) lastNotifiedPage = index
                    }

                    override fun onPageFinished(millis: Long) {
                        pagesThisRun++
                        avgMillis = if (avgMillis == 0L) millis else (avgMillis * 4 + millis) / 5
                        container.updateProgress { it.copy(avgPageMillis = avgMillis, pagesThisRun = pagesThisRun) }
                    }

                    override suspend fun onOriginalSecured() {
                        chapter = chapter.copy(hasBackup = container.settings.current().backups)
                        withContext(NonCancellable) { dao.upsert(chapter) }
                    }
                }

                val outcome = container.writeLock.withLock { io.upscale(chapter, s, ctl) }
                val now = System.currentTimeMillis()
                val latest = dao.get(chapter.relPath) ?: chapter
                val updated: ChapterEntity = when (outcome) {
                    is ChapterOutcome.Done -> latest.copy(
                        status = if (outcome.pagesDone == 0 && outcome.pagesFailed == 0) ChapterStatus.SKIPPED else if (outcome.pagesDone == 0) ChapterStatus.FAILED else ChapterStatus.DONE,
                        configHash = s.configHash,
                        configSummary = s.configSummary(loc),
                        fingerprint = outcome.fingerprint,
                        doneFingerprint = outcome.fingerprint,
                        pagesDone = outcome.pagesDone,
                        pagesSkipped = outcome.pagesSkipped,
                        pageCount = maxOf(latest.pageCount, outcome.pagesDone + outcome.pagesSkipped + outcome.pagesFailed),
                        lastError = outcome.lastError,
                        bytesBefore = outcome.bytesBefore,
                        bytesAfter = outcome.bytesAfter,
                        hasBackup = outcome.hasBackup,
                        upscaledAt = now,
                        queuedAt = 0,
                        updatedAt = now,
                    )
                    is ChapterOutcome.AlreadyUpscaled -> latest.copy(
                        status = ChapterStatus.DONE,
                        configHash = outcome.configHash,
                        fingerprint = outcome.fingerprint,
                        doneFingerprint = outcome.fingerprint,
                        hasBackup = outcome.hasBackup,
                        lastError = "Already upscaled (marker found)",
                        queuedAt = 0,
                        updatedAt = now,
                    )
                    is ChapterOutcome.Gone -> latest.copy(status = ChapterStatus.GONE, lastError = outcome.reason, queuedAt = 0, updatedAt = now)
                    is ChapterOutcome.Failed -> latest.copy(
                        status = ChapterStatus.FAILED,
                        lastError = outcome.reason,
                        pagesDone = outcome.pagesDone,
                        pagesSkipped = outcome.pagesSkipped,
                        queuedAt = 0,
                        updatedAt = now,
                    )
                    ChapterOutcome.Cancelled -> latest.copy(status = ChapterStatus.PENDING, updatedAt = now)
                }
                withContext(NonCancellable) { dao.upsert(updated) }
                if (outcome == ChapterOutcome.Cancelled) throw CancellationException("Cancelled")
                chaptersDone++
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { dao.resetRunning() }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Upscale worker crashed", e)
            withContext(NonCancellable) { dao.resetRunning() }
            return Result.retry()
        } finally {
            container.updateProgress { UpscaleProgress0 }
            UpscaleEngine.release()
            // Posted by notify() too (when Android refused a foreground start), so not removed by WorkManager.
            runCatching { applicationContext.getSystemService(NotificationManager::class.java).cancel(Notifications.ID_PROGRESS) }
        }
        if (chaptersDone > 0) notifyFinished(chaptersDone, pagesThisRun)
        return Result.success()
    }

    /** Downloads [models] for [chapter]; null when done, else the reason the chapter can't run. */
    private suspend fun fetchModels(models: List<com.owlynights.mihonlift.engine.UpscaleModel>, s: com.owlynights.mihonlift.data.AppSettings, chapter: ChapterEntity): String? {
        val names = models.joinToString { it.label }
        val connectivity = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        val online = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val unmetered = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        if (!online || (s.modelsWifiOnly && !unmetered)) {
            // Fetch them in the background as soon as the network allows; the chapter can be retried then.
            models.forEach { com.owlynights.mihonlift.engine.ModelStore.enqueue(applicationContext, it.id, s.modelsWifiOnly) }
            return loc.getString(if (online) R.string.models_error_waiting_wifi else R.string.models_error_offline, names)
        }
        for (m in models) {
            container.updateProgress {
                it.copy(running = true, pausedReason = loc.getString(R.string.models_downloading_for_chapter, m.label), manga = chapter.manga, chapter = chapter.name, page = 0, pageTotal = chapter.pageCount)
            }
            try {
                withContext(Dispatchers.IO) { com.owlynights.mihonlift.engine.ModelStore.download(applicationContext, m.id, isStopped = { isStopped }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't download ${m.id}", e)
                return loc.getString(R.string.models_error_download, m.label, e.message ?: e.javaClass.simpleName)
            } finally {
                container.updateProgress { it.copy(pausedReason = null) }
            }
        }
        return null
    }

    private fun isHot(): Boolean = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    /** Heat pause turned off in Settings, or skipped with "Continue anyway" for this run. */
    private suspend fun heatOverridden(): Boolean = container.ignoreHeat.value || !container.settings.current().thermalPause

    /** True once Android accepted the foreground service; progress then goes through WorkManager. */
    private var isForeground = false

    private fun foregroundInfo(n: android.app.Notification): ForegroundInfo {
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        return ForegroundInfo(Notifications.ID_PROGRESS, n, type)
    }

    private suspend fun trySetForeground(n: android.app.Notification) {
        try {
            setForeground(foregroundInfo(n))
            isForeground = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Background start not allowed (e.g. auto-upscale after a periodic scan): run without it.
            Log.w(TAG, "Could not start foreground", e)
        }
    }

    /** Returns false when skipped by the 1 s throttle. */
    private fun notify(chapter: ChapterEntity, paused: String?, force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 1000) return false
        lastNotify = now
        val p = container.progress.value
        val n = buildNotification(
            title = paused ?: loc.getString(R.string.notif_upscaling_chapter, p.chaptersDone + 1, maxOf(p.chaptersTotal, 1)),
            text = "${chapter.manga} · ${chapter.name}",
            page = p.page,
            total = p.pageTotal,
        )
        try {
            if (isForeground) {
                // Posting directly would race WorkManager's foreground service, which re-posts the
                // notification it was given ("Starting…") and could hide progress for a whole page.
                setForegroundAsync(foregroundInfo(n))
            } else {
                applicationContext.getSystemService(NotificationManager::class.java).notify(Notifications.ID_PROGRESS, n)
            }
        } catch (_: Exception) {
        }
        return true
    }

    private fun buildNotification(title: String, text: String?, page: Int, total: Int): android.app.Notification {
        val p = container.progress.value
        val remaining = (total - page).coerceAtLeast(0)
        val res = loc
        val eta = if (p.avgPageMillis > 0 && total > 0) " · " + res.getString(R.string.queue_eta, formatEta(remaining * p.avgPageMillis)) else ""
        val cancel = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        return NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_UPSCALE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text?.let { if (total > 0) "$it · " + res.getString(R.string.notif_page_short, page + 1, total) + eta else it })
            .setStyle(NotificationCompat.BigTextStyle().bigText(text?.let { if (total > 0) "$it\n" + res.getString(R.string.queue_page_of, page + 1, total) + eta else it }))
            .setProgress(total, page, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(Notifications.contentIntent(applicationContext))
            .addAction(0, res.getString(R.string.action_cancel), cancel)
            .build()
    }

    private fun notifyFinished(chapters: Int, pages: Int) {
        val n = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(loc.getString(R.string.notif_finished_title))
            .setContentText(
                loc.getString(
                    R.string.notif_finished_text,
                    loc.resources.getQuantityString(R.plurals.chapter_count, chapters, chapters),
                    loc.resources.getQuantityString(R.plurals.page_count, pages, pages),
                ),
            )
            .setContentIntent(Notifications.contentIntent(applicationContext))
            .setAutoCancel(true)
            .build()
        try {
            applicationContext.getSystemService(NotificationManager::class.java).notify(Notifications.ID_DONE, n)
        } catch (_: SecurityException) {
        }
    }

    companion object {
        private const val TAG = "UpscaleWorker"
        private val UpscaleProgress0 = com.owlynights.mihonlift.UpscaleProgress()

        fun formatEta(ms: Long): String {
            val s = ms / 1000
            return when {
                s < 60 -> "${s}s"
                s < 3600 -> "${s / 60}m ${s % 60}s"
                else -> "${s / 3600}h ${(s % 3600) / 60}m"
            }
        }
    }
}

/** Periodic scan: finds new / changed / deleted chapters and, if enabled, queues new downloads. */
/** Fired by [WorkScheduler.watchDownloads]: scans, so auto-upscale picks up new downloads, then re-arms. */
class DownloadWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MihonLiftApp).container
        val s = container.settings.current()
        if (s.treeUri == null || !s.autoUpscaleNewDownloads) return Result.success()
        try {
            val r = container.scanNow()
            if (r != null && r.autoQueued > 0) {
                // Let WorkManager start the worker if its constraints already hold, then ask it.
                delay(5_000)
                val running = WorkScheduler.observeUpscale(applicationContext).first().any { it.state == WorkInfo.State.RUNNING }
                if (!running) notifyQueued(r.autoQueued, s)
            }
        } finally {
            WorkScheduler.watchDownloads(applicationContext, afterCurrent = true)
        }
        return Result.success()
    }

    /** New chapters were queued but the worker is waiting for its constraints: say so. Cleared when it starts. */
    private fun notifyQueued(count: Int, s: AppSettings) {
        val res = applicationContext.localized()
        val waitingFor = res.getString(
            when {
                s.requireCharging -> R.string.notif_starts_charging
                s.requireDeviceIdle -> R.string.notif_starts_idle
                s.requireBatteryNotLow -> R.string.notif_starts_battery
                else -> R.string.notif_starts_shortly
            },
        )
        val n = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(res.resources.getQuantityString(R.plurals.notif_new_queued, count, count))
            .setContentText(waitingFor)
            .setContentIntent(Notifications.contentIntent(applicationContext))
            .setAutoCancel(true)
            .build()
        try {
            applicationContext.getSystemService(NotificationManager::class.java).notify(Notifications.ID_QUEUED, n)
        } catch (_: SecurityException) {
        }
    }
}

class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MihonLiftApp).container
        val s = container.settings.current()
        if (s.treeUri == null) return Result.success()
        container.scanNow()
        if (s.backupRetentionDays > 0) {
            val cutoff = System.currentTimeMillis() - s.backupRetentionDays * 24L * 3600 * 1000
            runCatching { container.backupStore()?.deleteOlderThan(cutoff) }
        }
        return Result.success()
    }
}
