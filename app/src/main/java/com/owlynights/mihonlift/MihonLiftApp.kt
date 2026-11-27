package com.owlynights.mihonlift

import android.app.Application
import com.owlynights.mihonlift.work.Notifications
import com.owlynights.mihonlift.work.WorkScheduler

class MihonLiftApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        WorkScheduler.schedulePeriodicScan(this)
    }
}
