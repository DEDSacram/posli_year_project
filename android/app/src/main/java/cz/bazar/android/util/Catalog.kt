package cz.bazar.android.util

/** Sdílené číselníky a texty — stejné hodnoty i popisky jako na webu (`components/options.ts`, `Chat.tsx`). */
object Catalog {

    val CATEGORIES: List<Pair<String, String>> = listOf(
        "elektronika" to "Elektronika",
        "sport" to "Sport",
        "nabytok" to "Nábytek",
        "moda" to "Móda",
        "auto" to "Auto-moto",
        "dum" to "Dům a zahrada",
        "ostatni" to "Ostatní",
    )

    /** Pro spinnery: první položka je prázdná („Vyberte…“ / „Všechny kategorie“). */
    val CATEGORY_VALUES: List<String> = listOf("") + CATEGORIES.map { it.first }
    val CATEGORY_LABELS: List<String> = listOf("Všechny kategorie") + CATEGORIES.map { it.second }
    val SELL_CATEGORY_LABELS: List<String> = listOf("Vyberte…") + CATEGORIES.map { it.second }

    fun catLabel(code: String?): String {
        if (code.isNullOrBlank()) return "—"
        return CATEGORIES.firstOrNull { it.first == code }?.second ?: code
    }

    val CONDITIONS: List<String> = listOf("Nové", "Výborný", "Velmi dobrý", "Dobrý")
    val CONDITION_VALUES: List<String> = listOf("") + CONDITIONS
    val CONDITION_LABELS: List<String> = listOf("Vyberte…") + CONDITIONS

    val SORTS: List<Pair<String, String>> = listOf(
        "relevance" to "Relevance",
        "newest" to "Nejnovější",
        "priceAsc" to "Nejlevnější",
        "priceDesc" to "Nejdražší",
    )
    val SORT_VALUES: List<String> = SORTS.map { it.first }
    val SORT_LABELS: List<String> = SORTS.map { it.second }

    private val STATUS_LABELS = mapOf(
        "active" to "Aktivní",
        "reserved" to "Rezervováno",
        "completed" to "Prodáno",
        "cancelled" to "Zrušeno",
        "withdrawn" to "Odstoupeno",
        "removed" to "Odstraněno",
        "deleted" to "Smazáno",
    )

    fun listingStatusLabel(status: String?): String =
        STATUS_LABELS[status.orEmpty()] ?: status.orEmpty().ifEmpty { "Aktivní" }

    const val INTEREST_TEMPLATE = "Dobrý den, mám o vaši nabídku zájem. Je ještě dostupná?"

    val BUYER_QUICK_REPLIES: List<String> = listOf(
        "Je to ještě dostupné?",
        "Šla by sleva?",
        "Kdy by bylo možné předání?",
        "Pošlete prosím více fotek.",
    )

    val SELLER_QUICK_REPLIES: List<String> = listOf(
        "Ano, je stále k dispozici.",
        "Děkuji za zájem, domluvme se.",
        "Kdy by se vám hodilo předání?",
        "Mohu poslat více fotek.",
    )

    val CONSENT_PURPOSES: List<Pair<String, Pair<String, String>>> = listOf(
        "marketing" to ("Marketing" to "Souhlas se zasíláním obchodních sdělení."),
        "cookies" to ("Cookies" to "Souhlas s ukládáním cookies v prohlížeči."),
        "analytics" to ("Analytika" to "Souhlas s měřením návštěvnosti."),
        "location" to ("Poloha" to "Souhlas se zadáváním polohy u inzerátů."),
    )

    fun consentLabel(purpose: String): String =
        CONSENT_PURPOSES.firstOrNull { it.first == purpose }?.second?.first ?: purpose

    fun consentDescription(purpose: String): String =
        CONSENT_PURPOSES.firstOrNull { it.first == purpose }?.second?.second ?: "Individuální souhlas."
}
