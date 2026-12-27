package cz.bazar.android.util

import android.content.Context

/** Naposledy zobrazené inzeráty (max 8) — obdobа webového `components/recent.ts`. */
object RecentStore {
    private const val PREFS = "bazar_recent"
    private const val KEY = "ids"
    private const val MAX = 8

    fun ids(context: Context): List<Long> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "")
            .orEmpty()
            .split(',')
            .mapNotNull { it.trim().toLongOrNull() }

    fun add(context: Context, id: Long) {
        if (id <= 0) return
        val next = (listOf(id) + ids(context).filter { it != id }).take(MAX)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, next.joinToString(",")).apply()
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }
}
