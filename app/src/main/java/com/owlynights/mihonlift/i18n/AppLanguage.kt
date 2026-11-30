package com.owlynights.mihonlift.i18n

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.owlynights.mihonlift.BuildConfig
import java.util.Locale

/**
 * The app's language. Translations live in res/values-xx/strings.xml (docs/TRANSLATING.md); the
 * list of languages is read from those folders at build time (BuildConfig.LANGUAGES), so adding a
 * language needs no code change. The choice is stored by AppCompat (Android 10-12) or by Android
 * itself (13+, also settable in Settings › Apps › MihonLift › Language).
 */
object AppLanguage {
    /** Language tags the app is translated into, "en" (res/values) first. */
    val available: List<String> get() = BuildConfig.LANGUAGES.toList()

    /**
     * The chosen language as one of [available] (e.g. "it" also for "it-IT", which Android 13+
     * may report when set in system settings), or null when following the system language.
     */
    fun current(): String? {
        val tag = AppCompatDelegate.getApplicationLocales().takeIf { !it.isEmpty }?.get(0)?.toLanguageTag() ?: return null
        return available.firstOrNull { it.equals(tag, ignoreCase = true) }
            ?: available.firstOrNull { tag.startsWith("$it-", ignoreCase = true) }
            ?: tag
    }

    /** Switches the app language (recreates the screen); null follows the system again. */
    fun set(tag: String?) {
        AppCompatDelegate.setApplicationLocales(
            if (tag == null) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag),
        )
    }

    /** The language's own name, e.g. "Deutsch", "Italiano". */
    fun displayName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }
}

/**
 * This context with the app language applied, for text built outside a screen (notifications,
 * workers). Android 13+ already applies it to every context; AppCompat only to activities.
 */
fun Context.localized(): Context {
    if (Build.VERSION.SDK_INT >= 33) return this
    val locales = AppCompatDelegate.getApplicationLocales()
    if (locales.isEmpty) return this
    val config = Configuration(resources.configuration)
    config.setLocales(LocaleList.forLanguageTags(locales.toLanguageTags()))
    return createConfigurationContext(config)
}
