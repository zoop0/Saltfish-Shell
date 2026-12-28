package com.sukisu.nova.ui.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import java.util.Locale

object LocaleHelper {
    private const val PREFS = "settings"
    private const val KEY_LANGUAGE = "app_language"

    // follow system language.
    const val SYSTEM = ""

    // UI languages: English, Simplified Chinese, Traditional Chinese, Japanese, Korean and French.
    val SUPPORTED_TAGS: List<String> = listOf("en", "zh-CN", "zh-TW", "ja", "ko", "fr")
    private val NATIVE_NAMES: Map<String, String> = mapOf(
        "en" to "English",
        "zh-CN" to "简体中文",
        "zh-TW" to "繁體中文",
        "ja" to "日本語",
        "ko" to "한국어",
        "fr" to "Français",
    )

    fun getPersistedLanguage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE, SYSTEM) ?: SYSTEM

    private fun persistLanguage(context: Context, tag: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { putString(KEY_LANGUAGE, tag) }
    }

    private fun getSystemLocale(): Locale = Resources.getSystem().configuration.locales[0]

    private fun getAppLocaleManager(context: Context): android.app.LocaleManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(android.app.LocaleManager::class.java)
        } else {
            null
        }

    private fun syncPersistedLanguageWithSystem(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return getPersistedLanguage(context)
        }

        val locales = getAppLocaleManager(context)?.applicationLocales ?: LocaleList.getEmptyLocaleList()
        val tag = if (locales.isEmpty) SYSTEM else locales[0].toLanguageTag()
        persistLanguage(context, tag)
        return tag
    }

    fun getCurrentLanguage(context: Context): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            syncPersistedLanguageWithSystem(context)
        } else {
            getPersistedLanguage(context)
        }

    fun setLanguage(context: Context, tag: String) {
        persistLanguage(context, tag)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android 13+ treats applicationLocales as the source of truth.
            getAppLocaleManager(context)?.applicationLocales = if (tag.isEmpty()) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(tag)
            }
            return
        }

        val locale = if (tag.isEmpty()) getSystemLocale() else Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
    }

    fun displayName(tag: String): String {
        NATIVE_NAMES[tag]?.let { return it }
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            syncPersistedLanguageWithSystem(base)
            Locale.setDefault(base.resources.configuration.locales[0])
            return base
        }

        val tag = getPersistedLanguage(base)
        if (tag.isEmpty()) {
            Locale.setDefault(getSystemLocale())
            return base
        }

        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)

        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}

fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
