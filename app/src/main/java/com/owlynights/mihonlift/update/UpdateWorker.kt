package com.owlynights.mihonlift.update

import com.owlynights.mihonlift.i18n.localized
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.owlynights.mihonlift.BuildConfig
import com.owlynights.mihonlift.R
import com.owlynights.mihonlift.work.Notifications
import java.util.concurrent.TimeUnit

/** Once a day (with a network): if a newer release exists, say so once per version. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val release = runCatching { Updates.fetchNewer() }.getOrElse { e ->
            // Nothing published (yet): try again tomorrow, not in a retry loop.
            return if (e is NoReleasesException) Result.success() else Result.retry()
        } ?: return Result.success()
        val prefs = applicationContext.getSharedPreferences("updates", Context.MODE_PRIVATE)
        if (prefs.getString(KEY_NOTIFIED, null) == release.version) return Result.success()
        val n = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.localized().getString(R.string.update_notif_title, release.version))
            .setContentText(applicationContext.localized().getString(R.string.update_notif_text))
            .setContentIntent(Notifications.contentIntent(applicationContext))
            .setAutoCancel(true)
            .build()
        try {
            applicationContext.getSystemService(NotificationManager::class.java).notify(Notifications.ID_UPDATE, n)
            prefs.edit().putString(KEY_NOTIFIED, release.version).apply()
        } catch (_: SecurityException) {
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "update-check"
        private const val KEY_NOTIFIED = "notified_version"

        /**
         * Debug builds never check by themselves: their key differs, so they can't install releases.
         * Commit builds never check at all: they are newer than the latest release.
         */
        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled || BuildConfig.DEBUG || BuildConfig.COMMIT_BUILD) {
                wm.cancelUniqueWork(NAME)
                return
            }
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
