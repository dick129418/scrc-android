package com.scrc.android

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONObject

class UnlockPasswordStore(private val prefs: SharedPreferences) {
    fun get(key: String): String {
        if (key.isEmpty()) return ""
        return read()[key].orEmpty()
    }

    fun save(key: String, raw: String) {
        if (key.isEmpty()) return
        val password = raw.trim().filter { it.code >= 32 }.take(MAX_LENGTH)
        val map = read()
        if (password.isEmpty()) map.remove(key) else map[key] = password
        val json = JSONObject()
        for ((name, value) in map) json.put(name, value)
        prefs.edit { putString(KEY, json.toString()) }
    }

    private fun read(): MutableMap<String, String> {
        val raw = prefs.getString(KEY, null) ?: return mutableMapOf()
        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return mutableMapOf()
        }
        val map = mutableMapOf<String, String>()
        for (name in obj.keys()) {
            val value = obj.optString(name)
            if (value.isNotEmpty()) map[name] = value
        }
        return map
    }

    companion object {
        const val USB_KEY = "usb"
        private const val KEY = "unlock_passwords"
        private const val MAX_LENGTH = 64

        fun keyFor(host: String, port: Int): String = "${host.trim()}:$port"

        fun from(context: Context): UnlockPasswordStore {
            return UnlockPasswordStore(
                context.getSharedPreferences(ConnectionHistoryStore.PREFS, Context.MODE_PRIVATE),
            )
        }
    }
}
