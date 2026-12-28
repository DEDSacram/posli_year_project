package cz.bazar.android.util

import android.content.Context
import androidx.annotation.StringRes
import cz.bazar.android.R

/**
 * Sdílené číselníky — stejné hodnoty i popisky jako na webu (`components/options.ts`, `Chat.tsx`).
 * Kódy (to, co se posílá do API) zůstávají tady; popisky pro uživatele jsou v `strings.xml`.
 */
object Catalog {

    val CATEGORIES: List<Pair<String, Int>> = listOf(
        "elektronika" to R.string.cat_electronics,
        "sport" to R.string.cat_sport,
        "nabytok" to R.string.cat_furniture,
        "moda" to R.string.cat_fashion,
        "auto" to R.string.cat_auto,
        "dum" to R.string.cat_home_garden,
        "ostatni" to R.string.cat_other,
    )

    /** Pro spinnery: první položka je prázdná („Vyberte…“ / „Všechny kategorie“). */
    val CATEGORY_VALUES: List<String> = listOf("") + CATEGORIES.map { it.first }

    fun categoryLabels(ctx: Context): List<String> =
        listOf(ctx.getString(R.string.cat_all)) + CATEGORIES.map { ctx.getString(it.second) }

    fun sellCategoryLabels(ctx: Context): List<String> =
        listOf(ctx.getString(R.string.choose_placeholder)) + CATEGORIES.map { ctx.getString(it.second) }

    fun catLabel(ctx: Context, code: String?): String {
        if (code.isNullOrBlank()) return "—"
        return CATEGORIES.firstOrNull { it.first == code }?.let { ctx.getString(it.second) } ?: code
    }

    /**
     * Stav zboží. Backend i web ukládají přímo tyto české hodnoty (`options.ts` → `CONDITIONS`),
     * proto jsou hodnoty pro API v kódu a jen popisky pro zobrazení ve `strings.xml`.
     */
    val CONDITIONS: List<Pair<String, Int>> = listOf(
        "Nové" to R.string.cond_new,
        "Výborný" to R.string.cond_excellent,
        "Velmi dobrý" to R.string.cond_very_good,
        "Dobrý" to R.string.cond_good,
    )
    val CONDITION_VALUES: List<String> = listOf("") + CONDITIONS.map { it.first }

    fun conditionLabels(ctx: Context): List<String> =
        listOf(ctx.getString(R.string.choose_placeholder)) + CONDITIONS.map { ctx.getString(it.second) }

    val SORTS: List<Pair<String, Int>> = listOf(
        "relevance" to R.string.sort_relevance,
        "newest" to R.string.sort_newest,
        "priceAsc" to R.string.sort_cheapest,
        "priceDesc" to R.string.sort_most_expensive,
    )
    val SORT_VALUES: List<String> = SORTS.map { it.first }

    fun sortLabels(ctx: Context): List<String> = SORTS.map { ctx.getString(it.second) }

    private val STATUS_LABELS: Map<String, Int> = mapOf(
        "active" to R.string.status_active,
        "reserved" to R.string.status_reserved,
        "completed" to R.string.status_sold,
        "cancelled" to R.string.status_cancelled,
        "withdrawn" to R.string.status_withdrawn,
        "removed" to R.string.status_removed,
        "deleted" to R.string.status_deleted,
    )

    fun listingStatusLabel(ctx: Context, status: String?): String {
        val s = status.orEmpty()
        if (s.isEmpty()) return ctx.getString(R.string.status_active)
        return STATUS_LABELS[s]?.let { ctx.getString(it) } ?: s
    }

    /** Rychlé odpovědi v chatu podle role (kupující / prodejce). */
    fun quickReplies(ctx: Context, buyer: Boolean): List<String> =
        ctx.resources.getStringArray(
            if (buyer) R.array.chat_quick_replies else R.array.chat_quick_replies_seller,
        ).toList()

    /** Účely souhlasu: kód pro API, název a popis ze `strings.xml`. */
    data class ConsentPurpose(val code: String, @StringRes val label: Int, @StringRes val description: Int)

    val CONSENT_PURPOSES: List<ConsentPurpose> = listOf(
        ConsentPurpose("marketing", R.string.consent_marketing, R.string.consent_marketing_desc),
        ConsentPurpose("cookies", R.string.consent_cookies, R.string.consent_cookies_desc),
        ConsentPurpose("analytics", R.string.consent_analytics, R.string.consent_analytics_desc),
        ConsentPurpose("location", R.string.consent_location, R.string.consent_location_desc),
    )

    fun consentLabel(ctx: Context, purpose: String): String =
        CONSENT_PURPOSES.firstOrNull { it.code == purpose }?.let { ctx.getString(it.label) } ?: purpose

    fun consentDescription(ctx: Context, purpose: String): String =
        ctx.getString(CONSENT_PURPOSES.firstOrNull { it.code == purpose }?.description ?: R.string.consent_individual_desc)
}