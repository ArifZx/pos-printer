package com.arifzx.posprinter

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * In-app language choice: "" = follow system, otherwise a language tag ("en", "id").
 * Android 13+ delegates to the platform per-app language; older versions keep the
 * choice in preferences and apply it through [wrap].
 */
object AppLocale {
    val LANGUAGES = listOf("en" to "English", "id" to "Bahasa Indonesia")

    private const val PREFS = "app"
    private const val KEY = "lang"

    fun get(context: Context): String =
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales
                .toLanguageTags().substringBefore(',').substringBefore('-')
        } else {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
        }

    /** Switches language; the activity is recreated so the change is visible at once. */
    fun set(activity: Activity, tag: String) {
        if (tag == get(activity)) return
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
            activity.recreate()
        }
    }

    /** Call from attachBaseContext so resources resolve in the chosen language. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = get(base)
        if (tag.isEmpty()) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(config)
    }
}
