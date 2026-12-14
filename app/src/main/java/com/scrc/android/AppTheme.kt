package com.scrc.android

import android.app.Activity
import android.content.Context
import android.graphics.drawable.ColorDrawable
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit

object AppTheme {
    private const val KEY = "light_theme"
    private const val LIGHT_BG = 0xFFFFFFFF.toInt()
    private const val DARK_BG = 0xFF121212.toInt()

    private var cutOver = false

    fun isLight(context: Context): Boolean =
        prefs(context).getBoolean(KEY, false)

    fun apply(context: Context) {
        val mode = mode(isLight(context))
        if (AppCompatDelegate.getDefaultNightMode() == mode) return
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun setLight(context: Context, light: Boolean) {
        if (light == isLight(context)) return
        prefs(context).edit { putBoolean(KEY, light) }
        val activity = context as? Activity
        if (activity != null) {
            val bg = if (light) LIGHT_BG else DARK_BG
            activity.window.setBackgroundDrawable(ColorDrawable(bg))
            activity.window.statusBarColor = bg
            activity.window.navigationBarColor = bg
            activity.overridePendingTransition(0, 0)
            cutOver = true
        }
        apply(context)
    }

    fun finishCut(activity: Activity) {
        if (!cutOver) return
        cutOver = false
        activity.overridePendingTransition(0, 0)
    }

    private fun mode(light: Boolean) =
        if (light) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES

    private fun prefs(context: Context) =
        context.getSharedPreferences(ConnectionHistoryStore.PREFS, Context.MODE_PRIVATE)
}
