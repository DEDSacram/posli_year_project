package cz.bazar.android.util

import android.content.Context
import com.google.gson.Gson

/**
 * Automaticky ukládaný koncept nového inzerátu — vždy per uživatel (host = "guest"),
 * stejně jako web `bazar-sell-draft:<userId>`. Fotky se do konceptu neukládají.
 */
object ListingDraftStore {

    private const val PREFS = "bazar_sell_draft"
    private val gson = Gson()

    data class Draft(
        val title: String = "",
        val description: String = "",
        val price: String = "",
        val category: String = "",
        val condition: String = "",
        val city: String = "",
        val zip: String = "",
        val lat: Double? = null,
        val lon: Double? = null,
        val updatedAtMs: Long = 0L,
    ) {
        fun isMeaningful(): Boolean =
            title.isNotBlank() || description.isNotBlank() || price.isNotBlank() ||
                city.isNotBlank() || zip.isNotBlank() || category.isNotBlank() || condition.isNotBlank()
    }

    private fun key(userId: Long?): String = "draft_${userId ?: "guest"}"

    fun save(context: Context, userId: Long?, draft: Draft) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!draft.isMeaningful()) {
            prefs.edit().remove(key(userId)).apply()
            return
        }
        prefs.edit()
            .putString(key(userId), gson.toJson(draft.copy(updatedAtMs = System.currentTimeMillis())))
            .apply()
    }

    fun load(context: Context, userId: Long?): Draft? {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key(userId), null) ?: return null
        return try {
            gson.fromJson(raw, Draft::class.java)?.takeIf { it.isMeaningful() }
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context, userId: Long?) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(key(userId)).apply()
    }
}
