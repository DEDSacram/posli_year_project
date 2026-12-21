package cz.bazar.android.util

import android.app.Activity
import android.content.Context
import com.google.gson.JsonObject
import cz.bazar.android.api.BazarClient
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/** Počty nepřečtených upozornění na zlevnění a nepřečtených konverzací. */
data class AlertCounts(val notifications: Int, val chats: Int) {
    val total: Int get() = notifications + chats

    companion object {
        val NONE = AlertCounts(0, 0)
    }
}

/**
 * Nepřečtená upozornění a zprávy — obdoba webového `alerts.tsx`.
 *
 * Nepřečtená upozornění na zlevnění vrací server (`/notifications/unread-count`).
 * Backend nemá doručenky zpráv, proto si (stejně jako web v localStorage) pamatujeme
 * ID naposledy viděné zprávy v každé konverzaci. Klíč obsahuje ID uživatele, aby se
 * na jednom telefonu nemíchaly účty.
 */
object Alerts {

    private const val PREFS = "chat_seen"

    /** Zapamatuje si, že uživatel v konverzaci viděl zprávy až po [messageId]. */
    fun markConversationSeen(context: Context, userId: Long?, conversationId: Long, messageId: Long) {
        if (userId == null || messageId < 0) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = key(userId, conversationId)
        if (messageId > prefs.getLong(key, -1L)) prefs.edit().putLong(key, messageId).apply()
    }

    fun seenMessageId(context: Context, userId: Long, conversationId: Long): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(key(userId, conversationId), -1L)

    /** Zda je konverzace ze souhrnu nepřečtená (poslední zpráva je cizí a novější než viděná). */
    fun isUnread(summary: JsonObject, myId: Long, seenId: (Long) -> Long): Boolean {
        val last = summary.get("lastMessage")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        if (J.lng(last, "senderId") == myId) return false
        return J.lng(last, "id") > seenId(J.lng(summary, "conversationId"))
    }

    /** Počet nepřečtených konverzací ze souhrnu `/chat/conversations/summary`. */
    fun unreadChats(summaries: List<JsonObject>, myId: Long, seenId: (Long) -> Long): Int =
        summaries.count { isUnread(it, myId, seenId) }

    /**
     * Načte oba počty (dva dotazy souběžně) a výsledek vrátí na UI vlákně.
     * Chyby tiše ignoruje — odznak se jen neaktualizuje (polling to zkusí znovu).
     */
    fun load(activity: Activity, client: BazarClient, onResult: (AlertCounts) -> Unit) {
        val myId = client.userId()
        if (!client.isLoggedIn() || myId == null) {
            onResult(AlertCounts.NONE)
            return
        }
        var notifications: Int? = null
        var chats: Int? = null
        var pending = 2

        fun finish() {
            pending--
            if (pending > 0 || activity.isFinishing || activity.isDestroyed) return
            // Když jeden z dotazů selže, započítáme jen ten úspěšný.
            if (notifications == null && chats == null) return
            onResult(AlertCounts(notifications ?: 0, chats ?: 0))
        }

        client.api().unreadCount().enqueue(
            quiet(activity, { body -> notifications = J.integer(body, "unread") }, ::finish),
        )
        client.api().conversationSummary().enqueue(
            quiet(
                activity,
                { body ->
                    chats = unreadChats(J.data(body), myId) { conv ->
                        seenMessageId(activity, myId, conv)
                    }
                },
                ::finish,
            ),
        )
    }

    private fun quiet(
        activity: Activity,
        onOk: (JsonObject) -> Unit,
        done: () -> Unit,
    ): Callback<JsonObject> = object : Callback<JsonObject> {
        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
            activity.runOnUiThread {
                val body = response.body()
                if (response.isSuccessful && body != null) onOk(body)
                done()
            }
        }

        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
            activity.runOnUiThread { done() }
        }
    }

    private fun key(userId: Long, conversationId: Long) = "u${userId}_c$conversationId"
}