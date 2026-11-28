package com.owlynights.mihonlift

import android.app.Application
import com.owlynights.mihonlift.analytics.Analytics
import com.owlynights.mihonlift.work.Notifications
import com.owlynights.mihonlift.work.WorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MihonLiftApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        WorkScheduler.schedulePeriodicScan(this)
        // Follow the user's analytics choice (first-run screen, Settings › Privacy).
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            container.settings.settings.map { it.analyticsEnabled }.distinctUntilChanged().collect {
                Analytics.setEnabled(this@MihonLiftApp, it)
            }
        }
        // Watch for new Mihon downloads only while auto-upscale is on.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            container.settings.settings.map { it.autoUpscaleNewDownloads && it.treeUri != null }.distinctUntilChanged().collect { on ->
                if (on) WorkScheduler.watchDownloads(this@MihonLiftApp) else WorkScheduler.stopWatchingDownloads(this@MihonLiftApp)
            }
        }
    }
}
