package cz.bazar.android.util

import android.content.Context

/**
 * Oblíbené hosta (bez účtu) — lokálně v SharedPreferences, stejně jako web.
 * Po přihlášení se sloučí do profilu (viz FavoritesFragment).
 */
object GuestFavorites {
    private const val PREFS = "bazar-guest-favs"
    private const val KEY = "ids"

    fun ids(context: Context): List<Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "")
            .orEmpty()
            .split(',')
            .mapNotNull { it.trim().toLongOrNull() }

    fun isFavorite(context: Context, listingId: Long): Boolean = ids(context).contains(listingId)

    /** Přepne srdíčko; vrací nový stav (true = uloženo). */
    fun toggle(context: Context, listingId: Long): Boolean {
        val current = ids(context).toMutableList()
        val nowFavorite = if (current.remove(listingId)) {
            false
        } else {
            current.add(0, listingId)
            true
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, current.joinToString(",")).apply()
        return nowFavorite
    }

    /** Odebere jedno ID (např. „Odebrat nedostupné“). */
    fun remove(context: Context, listingId: Long) {
        val current = ids(context).filter { it != listingId }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, current.joinToString(",")).apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
