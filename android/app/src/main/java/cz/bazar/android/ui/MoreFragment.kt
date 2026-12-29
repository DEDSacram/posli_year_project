package cz.bazar.android.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.AlertCounts
import cz.bazar.android.util.Alerts
import cz.bazar.android.util.J
import cz.bazar.android.util.Realtime
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Více = profilový hub podle webového menu: jméno, přehled nepřečtených
 * upozornění a zpráv, odkazy na účet / zprávy / obchody / oblíbené / administraci,
 * odhlášení, přihlášení/registrace pro hosta a nastavení adresy serveru.
 */
class MoreFragment : Fragment() {

    private data class AlertRow(
        val kind: String,
        val id: Long,
        val title: String,
        val subtitle: String,
        val listingId: Long,
        val convId: Long,
    )

    private lateinit var client: BazarClient
    private lateinit var root: View
    private lateinit var guestCard: View
    private lateinit var loggedBox: View
    private lateinit var avatar: TextView
    private lateinit var userName: TextView
    private lateinit var userSubtitle: TextView
    private lateinit var alertsTitle: TextView
    private lateinit var alertsEmpty: TextView
    private lateinit var alertsList: LinearLayout
    private lateinit var btnReadAll: TextView
    private lateinit var btnChats: TextView
    private lateinit var btnAdmin: TextView
    private lateinit var dividerAdmin: View

    private var lastCounts: AlertCounts = AlertCounts.NONE
    private var alertsSeq = 0
    private var alertRows: List<AlertRow> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.fragment_more, container, false)
        root = view
        client = BazarClient.get(requireContext())
        guestCard = view.findViewById(R.id.guest_card)
        loggedBox = view.findViewById(R.id.logged_box)
        avatar = view.findViewById(R.id.avatar)
        userName = view.findViewById(R.id.user_name)
        userSubtitle = view.findViewById(R.id.user_subtitle)
        alertsTitle = view.findViewById(R.id.alerts_title)
        alertsEmpty = view.findViewById(R.id.alerts_empty)
        alertsList = view.findViewById(R.id.alerts_list)
        btnReadAll = view.findViewById(R.id.btn_read_all)
        btnChats = view.findViewById(R.id.btn_chats)
        btnAdmin = view.findViewById(R.id.btn_admin)
        dividerAdmin = view.findViewById(R.id.divider_admin)

        view.findViewById<View>(R.id.btn_login).setOnClickListener {
            AuthActivity.open(requireContext(), register = false)
        }
        view.findViewById<View>(R.id.btn_register).setOnClickListener {
            AuthActivity.open(requireContext(), register = true)
        }
        view.findViewById<View>(R.id.btn_account).setOnClickListener {
            startActivity(Intent(requireContext(), AccountActivity::class.java))
        }
        btnChats.setOnClickListener {
            startActivity(Intent(requireContext(), ChatActivity::class.java))
        }
        view.findViewById<View>(R.id.btn_deals).setOnClickListener {
            DealsActivity.open(requireContext())
        }
        view.findViewById<View>(R.id.btn_favorites).setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.tab_fav)
        }
        btnAdmin.setOnClickListener {
            startActivity(Intent(requireContext(), AdminActivity::class.java))
        }
        view.findViewById<View>(R.id.btn_logout).setOnClickListener { logout() }
        view.findViewById<View>(R.id.btn_all_alerts).setOnClickListener {
            NotificationsActivity.open(requireContext())
        }
        btnReadAll.setOnClickListener { markAllNotificationsRead() }

        val serverUrl = view.findViewById<EditText>(R.id.server_url)
        serverUrl.setText(client.baseUrl())
        view.findViewById<View>(R.id.btn_save_server).setOnClickListener {
            client.setBaseUrl(serverUrl.text.toString())
            client = BazarClient.get(requireContext())
            serverUrl.setText(client.baseUrl())
            Toast.makeText(requireContext(), getString(R.string.more_server_saved, client.baseUrl()), Toast.LENGTH_SHORT).show()
            refresh()
        }

        refresh()
        return view
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) {
            client = BazarClient.get(requireContext())
            refresh()
        }
    }

    fun refreshFromRealtime() {
        if (isAdded) refresh()
    }

    private fun refresh() {
        client = BazarClient.get(requireContext())
        val loggedIn = client.isLoggedIn()
        guestCard.visibility = if (loggedIn) View.GONE else View.VISIBLE
        loggedBox.visibility = if (loggedIn) View.VISIBLE else View.GONE
        if (!loggedIn) {
            alertsList.removeAllViews()
            return
        }
        alertsEmpty.visibility = View.VISIBLE
        alertsEmpty.text = getString(R.string.loading)
        btnAdmin.visibility = if (client.isAdmin()) View.VISIBLE else View.GONE
        dividerAdmin.visibility = if (client.isAdmin()) View.VISIBLE else View.GONE
        loadProfile()
        loadAlerts()
        showAlerts(lastCounts)
    }

    private fun loadProfile() {
        val id = client.userId() ?: return
        client.api().user(id).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    val body = response.body()
                    if (response.isSuccessful && body != null) {
                        val name = J.str(body, "displayName").ifEmpty { getString(R.string.account) }
                        userName.text = name
                        avatar.text = name.trim().take(1).uppercase().ifEmpty { "?" }
                        userSubtitle.text = getString(R.string.logged_in_as, id)
                    } else {
                        userName.text = getString(R.string.account)
                        avatar.text = "?"
                        userSubtitle.text = getString(R.string.logged_in_as, id)
                    }
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun loadAlerts() {
        val myId = client.userId() ?: return
        val seq = ++alertsSeq
        var notifications: List<JsonObject>? = null
        var summaries: List<JsonObject>? = null
        fun maybeFinish() {
            if (notifications == null || summaries == null) return
            activity?.runOnUiThread {
                if (!isAdded || seq != alertsSeq) return@runOnUiThread
                val rows = ArrayList<AlertRow>()
                var unreadNotifications = 0
                for (n in notifications.orEmpty()) {
                    if (J.bool(n, "read")) continue
                    unreadNotifications++
                    val old = J.dec(n, "oldPriceCzk")
                    val new = J.dec(n, "newPriceCzk")
                    val subtitle = if (old != null && new != null && old.signum() > 0 && new.signum() > 0) {
                        getString(R.string.price_drop_text, J.price(old), J.price(new))
                    } else {
                        ""
                    }
                    rows.add(
                        AlertRow(
                            kind = "notification",
                            id = J.lng(n, "id"),
                            title = J.str(n, "title").ifEmpty { getString(R.string.price_drop_title) },
                            subtitle = subtitle,
                            listingId = J.lng(n, "listingId"),
                            convId = -1L,
                        ),
                    )
                }
                var unreadChats = 0
                for (s in summaries.orEmpty()) {
                    val last = s.get("lastMessage")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    if (J.lng(last, "senderId") == myId) continue
                    val convId = J.lng(s, "conversationId")
                    if (J.lng(last, "id") <= Alerts.seenMessageId(requireContext(), myId, convId)) continue
                    unreadChats++
                    val listing = J.str(s, "listingTitle").ifEmpty { getString(R.string.listing_n_lower, J.lng(s, "listingId")) }
                    val preview = J.str(last, "bodyText").take(60)
                    rows.add(
                        AlertRow(
                            kind = "chat",
                            id = convId,
                            title = J.str(s, "otherDisplayName").ifEmpty { "#${J.lng(s, "otherUserId")}" },
                            subtitle = "$listing — $preview",
                            listingId = J.lng(s, "listingId"),
                            convId = convId,
                        ),
                    )
                }
                alertRows = rows
                lastCounts = AlertCounts(unreadNotifications, unreadChats)
                paintAlerts()
            }
        }
        client.api().notifications(null).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                notifications = if (response.isSuccessful) J.data(response.body()) else emptyList()
                maybeFinish()
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                notifications = emptyList()
                maybeFinish()
            }
        })
        client.api().conversationSummary().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                summaries = if (response.isSuccessful) J.data(response.body()) else emptyList()
                maybeFinish()
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                summaries = emptyList()
                maybeFinish()
            }
        })
    }

    private fun paintAlerts() {
        if (!::alertsList.isInitialized) return
        val unreadNotifications = alertRows.count { it.kind == "notification" }
        val unreadChats = alertRows.count { it.kind == "chat" }
        lastCounts = AlertCounts(unreadNotifications, unreadChats)
        alertsTitle.text = if (alertRows.isNotEmpty()) getString(R.string.notifications_with_count, alertRows.size) else getString(R.string.notifications)
        btnReadAll.visibility = if (unreadNotifications > 0) View.VISIBLE else View.GONE
        alertsEmpty.visibility = if (alertRows.isEmpty()) View.VISIBLE else View.GONE
        alertsEmpty.text = getString(R.string.no_new_notifications)
        alertsList.removeAllViews()
        for (row in alertRows) {
            val item = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, Widgets.dp(requireContext(), 8), 0, Widgets.dp(requireContext(), 8))
                isClickable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
            }
            item.addView(Widgets.tv(requireContext(), "${if (row.kind == "chat") "💬" else "🏷️"} ${row.title}", 14f, R.color.text_primary, true))
            if (row.subtitle.isNotEmpty()) {
                item.addView(Widgets.tv(requireContext(), row.subtitle, 12f, R.color.text_muted).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            item.setOnClickListener { openAlert(row) }
            alertsList.addView(item)
            alertsList.addView(View(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Widgets.dp(requireContext(), 1))
                setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.border_light))
            })
        }
        showAlerts(lastCounts)
    }

    private fun openAlert(row: AlertRow) {
        if (row.kind == "notification") {
            client.api().markNotificationRead(row.id).enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) = Unit
                override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
            })
            DetailActivity.open(requireContext(), row.listingId)
        } else {
            ChatActivity.openThread(requireContext(), row.convId)
        }
    }

    private fun markAllNotificationsRead() {
        client.api().markAllNotificationsRead().enqueue(object : Ui<JsonObject>(requireActivity(), getString(R.string.error_mark_read)) {
            override fun ok(body: JsonObject) {
                val marked = J.integer(body, "marked")
                Toast.makeText(requireContext(), getString(R.string.marked_read, marked), Toast.LENGTH_SHORT).show()
                (activity as? MainActivity)?.refreshAlerts()
                if (isAdded) loadAlerts()
            }
        })
    }

    private fun logout() {
        Realtime.disconnect()
        val rt = client.refreshToken()
        if (!rt.isNullOrBlank()) {
            try {
                client.api().logout(mapOf("refreshToken" to rt)).enqueue(object : Callback<JsonObject> {
                    override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) = Unit
                    override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
                })
            } catch (_: Exception) {
                // best effort
            }
        }
        client.clearAuth()
        (activity as? MainActivity)?.let { main ->
            main.refreshAlerts()
            main.selectTab(R.id.tab_home)
        }
    }

    /** Volá MainActivity po pollingu — aktualizuje počty u menu. */
    fun showAlerts(counts: AlertCounts) {
        lastCounts = counts
        if (!::btnChats.isInitialized) return
        val loggedIn = client.isLoggedIn()
        val chats = if (loggedIn) counts.chats else 0
        btnChats.text = if (chats > 0) resources.getQuantityString(R.plurals.more_messages_count, chats, chats) else getString(R.string.more_messages)
    }
}