package cz.bazar.android.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.gson.Gson
import com.google.gson.JsonObject

/** Automaticky ukládaný koncept nového inzerátu (včetně rozpracovaných fotek a polohy). */
object ListingDraftStore {

    private const val PREFS = "bazar_sell_draft"
    private const val KEY_DRAFT = "draft_json"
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
        val photoUris: List<String> = emptyList(),
        val copiedFromListingId: Long? = null,
        val updatedAtMs: Long = 0L,
    ) {
        fun isMeaningful(): Boolean =
            title.isNotBlank() || description.isNotBlank() || price.isNotBlank() || photoUris.isNotEmpty()
    }

    fun save(context: Context, draft: Draft) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!draft.isMeaningful()) {
            prefs.edit().remove(KEY_DRAFT).apply()
            return
        }
        prefs.edit().putString(KEY_DRAFT, gson.toJson(draft.copy(updatedAtMs = System.currentTimeMillis()))).apply()
    }

    fun load(context: Context): Draft? {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DRAFT, null) ?: return null
        return try {
            gson.fromJson(raw, Draft::class.java)?.takeIf { it.isMeaningful() }
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_DRAFT).apply()
    }
}