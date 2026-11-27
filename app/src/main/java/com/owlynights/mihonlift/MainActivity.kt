package com.owlynights.mihonlift

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.owlynights.mihonlift.ui.AppNavigation
import com.owlynights.mihonlift.ui.onboarding.OnboardingScreen
import com.owlynights.mihonlift.ui.theme.MihonLiftTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val container get() = (application as MihonLiftApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            val s = settings
            MihonLiftTheme(themeMode = s?.themeMode ?: 0) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    when {
                        s == null -> Unit
                        !s.onboardingDone || s.treeUri == null || !hasPermission(s.treeUri) -> OnboardingScreen(container)
                        else -> AppNavigation(container)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            val s = container.settings.current()
            if (s.onboardingDone && s.treeUri != null && hasPermission(s.treeUri)) {
                container.scanNow()
                // Queue left over from a killed process: make sure a worker will pick it up.
                if (container.db.chapters().pendingCount() > 0 || container.db.chapters().runningCount() > 0) {
                    com.owlynights.mihonlift.work.WorkScheduler.startUpscale(this@MainActivity, container.settings.current())
                }
            }
        }
    }

    private fun hasPermission(uri: String): Boolean {
        val u = Uri.parse(uri)
        return contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission && it.isWritePermission }
    }

    fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
}
