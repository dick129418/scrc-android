package com.scrc.android

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit

object AppTheme {
    private const val KEY = "light_theme"

    fun isLight(context: Context): Boolean =
        prefs(context).getBoolean(KEY, false)

    fun apply(context: Context) {
        val mode = if (isLight(context)) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun setLight(context: Context, light: Boolean) {
        prefs(context).edit { putBoolean(KEY, light) }
        apply(context)
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(ConnectionHistoryStore.PREFS, Context.MODE_PRIVATE)
}
