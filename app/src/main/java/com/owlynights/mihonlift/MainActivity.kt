package com.owlynights.mihonlift

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.owlynights.mihonlift.ui.AppNavigation
import com.owlynights.mihonlift.ui.onboarding.OnboardingScreen
import com.owlynights.mihonlift.ui.theme.MihonLiftTheme
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val container get() = (application as MihonLiftApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            val s = settings
            // Set by "Get started": go to the library right away, whatever the settings flow and the
            // permission check say at that instant.
            var finishedOnboarding by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
            val themeMode = s?.themeMode ?: 0
            val dark = when (themeMode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            // Status / navigation bar icons follow the app's theme, not only the system's: with
            // Dark chosen on a phone in light mode they would be dark on a dark background.
            DisposableEffect(dark) {
                val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }
            MihonLiftTheme(themeMode = themeMode) {
                // A Surface, not a plain background: it also sets the default text / icon color
                // (onBackground), which screens without a Scaffold (onboarding) rely on.
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when {
                        s == null -> Unit
                        finishedOnboarding && s.treeUri != null -> AppNavigation(container)
                        !s.onboardingDone || s.treeUri == null || !hasPermission(s.treeUri) -> OnboardingScreen(container) {
                            android.util.Log.i("Onboarding", "switching to the library")
                            finishedOnboarding = true
                        }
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
