package com.owlynights.mihonlift.analytics

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics

/**
 * Firebase Analytics + Crashlytics, gated by the user's choice (first-run screen and
 * Settings › Privacy, default on). Automatic collection is disabled in the manifest, so nothing
 * is sent before [setEnabled] applies the stored choice.
 *
 * Callers never pass manga titles, file or folder names, or page images; the first-run screen
 * promises it.
 */
object Analytics {
    private const val TAG = "Analytics"

    @Volatile var enabled: Boolean = false
        private set

    @Volatile private var firebase: FirebaseAnalytics? = null

    /** Applies the user's choice; called at startup and whenever the setting changes. */
    fun setEnabled(context: Context, enabled: Boolean) {
        val fa = firebase ?: FirebaseAnalytics.getInstance(context.applicationContext).also { firebase = it }
        fa.setAnalyticsCollectionEnabled(enabled)
        FirebaseCrashlytics.getInstance().isCrashlyticsCollectionEnabled = enabled
        if (!enabled) fa.resetAnalyticsData()
        this.enabled = enabled
        Log.d(TAG, "collection ${if (enabled) "enabled" else "disabled"}")
    }

    /** Anonymous event, e.g. event("chapter_upscaled", "model" to "realcugan_se", "scale" to 2). */
    fun event(name: String, vararg params: Pair<String, Any?>) {
        if (!enabled) return
        val bundle = Bundle()
        for ((key, value) in params) {
            when (value) {
                is Int -> bundle.putLong(key, value.toLong())
                is Long -> bundle.putLong(key, value)
                is Double -> bundle.putDouble(key, value)
                is Float -> bundle.putDouble(key, value.toDouble())
                is Boolean -> bundle.putString(key, value.toString())
                null -> Unit
                else -> bundle.putString(key, value.toString())
            }
        }
        firebase?.logEvent(name, bundle)
    }

    /** Non-fatal error for Crashlytics (no-op when the user opted out). */
    fun recordError(t: Throwable) {
        if (enabled) FirebaseCrashlytics.getInstance().recordException(t)
    }
}
