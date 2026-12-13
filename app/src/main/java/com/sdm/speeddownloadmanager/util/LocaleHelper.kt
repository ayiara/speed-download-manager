package com.sdm.speeddownloadmanager.util

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import androidx.core.os.ConfigurationCompat
import com.sdm.speeddownloadmanager.data.settings.AppLanguage
import java.util.Locale

/**
 * Applies per-app language cleanly across Android 10–12 (via Configuration Context wrapping)
 * and Android 13+ (via native LocaleManager) without requiring AppCompatActivity.
 */
object LocaleHelper {

    private const val PREFS_NAME = "sdm_locale_prefs"
    private const val KEY_LANGUAGE = "app_language"
    private const val TAG_INDONESIAN = "id"

    fun getSavedLanguage(context: Context): AppLanguage {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LANGUAGE, null)
        return raw?.let { name -> AppLanguage.entries.firstOrNull { it.name == name } }
            ?: AppLanguage.SYSTEM
    }

    fun persistLanguageSync(context: Context, language: AppLanguage) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit {
                putString(KEY_LANGUAGE, language.name)
            }
    }

    fun applyLanguage(context: Context, language: AppLanguage, activity: Activity? = null) {
        persistLanguageSync(context, language)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            if (localeManager != null) {
                val targetLocales = when (language) {
                    AppLanguage.SYSTEM -> LocaleList.getEmptyLocaleList()
                    AppLanguage.ENGLISH -> LocaleList.forLanguageTags("en")
                    AppLanguage.INDONESIAN -> LocaleList.forLanguageTags(TAG_INDONESIAN)
                }
                if (localeManager.applicationLocales != targetLocales) {
                    localeManager.applicationLocales = targetLocales
                }
            }
        } else {
            // Recreate Activity so attachBaseContext applies the updated locale configuration
            activity?.recreate()
        }
    }

    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return base
        }
        val language = getSavedLanguage(base)
        if (language == AppLanguage.SYSTEM) {
            return base
        }
        val targetLocale = when (language) {
            AppLanguage.ENGLISH -> Locale.ENGLISH
            AppLanguage.INDONESIAN -> Locale.forLanguageTag(TAG_INDONESIAN)
            AppLanguage.SYSTEM -> return base
        }
        Locale.setDefault(targetLocale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(targetLocale)
        config.setLocales(LocaleList(targetLocale))
        return base.createConfigurationContext(config)
    }

    /**
     * Returns a Context whose Resources match the active in-app language across Android 10–12
     * and Android 13+ (including from Application / Service / Engine contexts).
     */
    fun localizedContext(context: Context): Context = wrapContext(context)

    /**
     * Resolves the active Locale for the application from LocaleManager (API 33+) or
     * saved per-app preference / Configuration (API 29–32), normalizing legacy "in" to "id".
     */
    fun resolveActiveLocale(context: Context): Locale {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            val appLocales = localeManager?.applicationLocales
            if (appLocales != null && !appLocales.isEmpty) {
                return normalizeLocale(appLocales[0])
            }
        } else {
            when (getSavedLanguage(context)) {
                AppLanguage.ENGLISH -> return Locale.ENGLISH
                AppLanguage.INDONESIAN -> return Locale.forLanguageTag(TAG_INDONESIAN)
                AppLanguage.SYSTEM -> Unit
            }
        }
        val configLocale = ConfigurationCompat.getLocales(context.resources.configuration)[0]
        return normalizeLocale(configLocale ?: Locale.ENGLISH)
    }

    fun readCurrentEffectiveLanguage(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            val appLocales = localeManager?.applicationLocales
            if (appLocales == null || appLocales.isEmpty) {
                return AppLanguage.SYSTEM
            }
            val lang = appLocales[0]?.language?.lowercase(Locale.US)
            return when (lang) {
                "en" -> AppLanguage.ENGLISH
                "id", "in" -> AppLanguage.INDONESIAN
                else -> AppLanguage.SYSTEM
            }
        }
        return getSavedLanguage(context)
    }

    private fun normalizeLocale(locale: Locale): Locale {
        val lang = locale.language.lowercase(Locale.US)
        return if (lang == "in" || lang == "id") {
            Locale.forLanguageTag(TAG_INDONESIAN)
        } else {
            locale
        }
    }
}
