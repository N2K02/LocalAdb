package dev.n2k02.localadb

import android.content.Context

/**
 * How often each built-in command was chosen from a smart suggestion. Only the library's own command
 * text is stored, never what was typed, which app it was for or what it returned.
 */
internal object SmartChoices {
    private const val PREFS = "smart_command_choices"
    private const val MAX_COUNT = 50

    fun load(context: Context): Map<String, Int> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .all.mapNotNull { (key, value) -> (value as? Int)?.let { key to it } }.toMap()

    fun remember(context: Context, template: String) {
        if (CommandLibrary.entries.none { it.command == template }) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putInt(template, (prefs.getInt(template, 0) + 1).coerceAtMost(MAX_COUNT)).apply()
    }
}
