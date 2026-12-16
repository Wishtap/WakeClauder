package dev.wakeclaude

import android.content.Context
import android.content.SharedPreferences
import ai.picovoice.porcupine.Porcupine
import java.io.File

/** How the app opens Claude once the wake word fires. */
enum class LaunchMode {
    /** Fire the system assist action, same path as long-pressing power. Falls back to the Claude app. */
    ASSISTANT,
    /** Open the Claude app directly. */
    CLAUDE_APP
}

/** Thin typed wrapper over SharedPreferences. */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("wake_claude", Context.MODE_PRIVATE)
    private val filesDir: File = context.applicationContext.filesDir

    var accessKey: String
        get() = sp.getString(KEY_ACCESS, "") ?: ""
        set(v) = sp.edit().putString(KEY_ACCESS, v.trim()).apply()

    /** Either a Porcupine.BuiltInKeyword name, or CUSTOM for an imported .ppn file. */
    var keyword: String
        get() = sp.getString(KEY_KEYWORD, Porcupine.BuiltInKeyword.JARVIS.name) ?: Porcupine.BuiltInKeyword.JARVIS.name
        set(v) = sp.edit().putString(KEY_KEYWORD, v).apply()

    /** 0..1. Higher = fewer misses but more false triggers. */
    var sensitivity: Float
        get() = sp.getFloat(KEY_SENS, 0.6f)
        set(v) = sp.edit().putFloat(KEY_SENS, v.coerceIn(0f, 1f)).apply()

    /** Seconds to stay paused after a detection, giving Claude time to grab the mic. */
    var cooldownSeconds: Int
        get() = sp.getInt(KEY_COOLDOWN, 10)
        set(v) = sp.edit().putInt(KEY_COOLDOWN, v.coerceIn(3, 120)).apply()

    var launchMode: LaunchMode
        get() = runCatching { LaunchMode.valueOf(sp.getString(KEY_MODE, null) ?: "") }.getOrDefault(LaunchMode.ASSISTANT)
        set(v) = sp.edit().putString(KEY_MODE, v.name).apply()

    var lastError: String?
        get() = sp.getString(KEY_ERROR, null)
        set(v) = sp.edit().putString(KEY_ERROR, v).apply()

    val customKeywordFile: File get() = File(filesDir, CUSTOM_PPN_NAME)
    val hasCustomKeyword: Boolean get() = customKeywordFile.exists()

    /** Built-in keyword to use, or null when a custom .ppn is selected and present. */
    fun builtInKeywordOrNull(): Porcupine.BuiltInKeyword? {
        if (keyword == CUSTOM && hasCustomKeyword) return null
        return runCatching { Porcupine.BuiltInKeyword.valueOf(keyword) }
            .getOrDefault(Porcupine.BuiltInKeyword.JARVIS)
    }

    companion object {
        const val CUSTOM = "CUSTOM"
        const val CUSTOM_PPN_NAME = "custom_keyword.ppn"
        private const val KEY_ACCESS = "access_key"
        private const val KEY_KEYWORD = "keyword"
        private const val KEY_SENS = "sensitivity"
        private const val KEY_COOLDOWN = "cooldown"
        private const val KEY_MODE = "launch_mode"
        private const val KEY_ERROR = "last_error"
    }
}
