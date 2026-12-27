package com.offlinebrouter

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * Manages in-app language selection (System / Ukrainian / English) backed by AppCompat per-app
 * locales + SharedPreferences mirror for background services and cold-start consistency.
 */
object AppLocaleManager {

    const val LANG_EN = "en"
    const val LANG_UK = "uk"
    private const val PREFS_NAME = "offline_brouter_locale"
    private const val KEY_MODE = "language_mode"

    enum class Mode(val code: String) {
        SYSTEM("system"),
        UK("uk"),
        EN("en"),
    }

    /** Pure-JVM resolution: maps explicit mode or system BCP-47/ISO tag to "uk" or "en". */
    fun resolveLanguage(mode: Mode, systemLanguageTag: String?): String = when (mode) {
        Mode.UK -> LANG_UK
        Mode.EN -> LANG_EN
        Mode.SYSTEM -> {
            val normalized = systemLanguageTag?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized == LANG_UK || normalized.startsWith("uk-") || normalized.startsWith("uk_")) {
                LANG_UK
            } else {
                LANG_EN
            }
        }
    }

    fun modeFromCode(code: String?): Mode = when (code?.trim()?.lowercase(Locale.ROOT)) {
        "uk" -> Mode.UK
        "en" -> Mode.EN
        else -> Mode.SYSTEM
    }

    fun modeFromAppCompatTags(tags: String?): Mode {
        val raw = tags?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (raw.isEmpty()) return Mode.SYSTEM
        val first = raw.substringBefore(',')
        return when {
            first == LANG_UK || first.startsWith("uk-") || first.startsWith("uk_") -> Mode.UK
            first == LANG_EN || first.startsWith("en-") || first.startsWith("en_") -> Mode.EN
            else -> Mode.SYSTEM
        }
    }

    fun getMode(context: Context): Mode {
        val appCompatLocales = runCatching { AppCompatDelegate.getApplicationLocales() }.getOrNull()
        if (appCompatLocales != null && !appCompatLocales.isEmpty) {
            return modeFromAppCompatTags(appCompatLocales.toLanguageTags())
        }
        val stored = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODE, null)
        return modeFromCode(stored)
    }

    fun setMode(context: Context, mode: Mode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.code)
            .apply()
        val locales = when (mode) {
            Mode.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
            Mode.UK -> LocaleListCompat.forLanguageTags(LANG_UK)
            Mode.EN -> LocaleListCompat.forLanguageTags(LANG_EN)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    fun effectiveLanguage(context: Context): String {
        val sysLocale = Resources.getSystem().configuration.locales.get(0) ?: Locale.getDefault()
        return resolveLanguage(getMode(context), sysLocale.toLanguageTag())
    }

    /** Wraps [context] with the resolved app locale so Services & background helpers match UI language. */
    fun localizedContext(context: Context): Context {
        val lang = effectiveLanguage(context)
        val locale = Locale.forLanguageTag(lang)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }

    fun showLanguagePicker(
        context: Context,
        onBeforeApply: () -> Unit = {},
        onModeApplied: (Mode) -> Unit,
    ) {
        val modes = arrayOf(Mode.SYSTEM, Mode.UK, Mode.EN)
        val labels = arrayOf(
            context.getString(R.string.lang_system),
            context.getString(R.string.lang_ukrainian),
            context.getString(R.string.lang_english),
        )
        val currentIdx = modes.indexOf(getMode(context)).coerceAtLeast(0)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lang_dialog_title)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosen = modes[which]
                dialog.dismiss()
                if (chosen != getMode(context)) {
                    onBeforeApply()
                    setMode(context, chosen)
                    onModeApplied(chosen)
                }
            }
            .setNegativeButton(R.string.cancel_button, null)
            .show()
    }
}
