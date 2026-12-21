package cz.bazar.android.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.AlertCounts

/** Více: moje obchody, chaty, účet, administrace, adresa serveru a přihlášení. */
class MoreFragment : Fragment() {

    private lateinit var client: BazarClient
    private lateinit var hello: TextView
    private lateinit var authButton: Button
    private lateinit var adminButton: Button
    private lateinit var root: View

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.fragment_more, container, false)
        root = view
        client = BazarClient.get(requireContext())
        hello = view.findViewById(R.id.hello)
        authButton = view.findViewById(R.id.btn_auth)
        adminButton = view.findViewById(R.id.btn_admin)

        val serverUrl = view.findViewById<EditText>(R.id.server_url)
        serverUrl.setText(client.baseUrl())

        view.findViewById<Button>(R.id.btn_chats).setOnClickListener {
            startActivity(Intent(requireContext(), ChatActivity::class.java))
        }
        view.findViewById<Button>(R.id.btn_deals).setOnClickListener {
            startActivity(Intent(requireContext(), DealsActivity::class.java))
        }
        view.findViewById<Button>(R.id.btn_notifications).setOnClickListener {
            startActivity(Intent(requireContext(), NotificationsActivity::class.java))
        }
        view.findViewById<Button>(R.id.btn_account).setOnClickListener {
            startActivity(Intent(requireContext(), AccountActivity::class.java))
        }
        adminButton.setOnClickListener {
            startActivity(Intent(requireContext(), AdminActivity::class.java))
        }
        view.findViewById<Button>(R.id.btn_save_server).setOnClickListener {
            client.setBaseUrl(serverUrl.text.toString())
            client = BazarClient.get(requireContext())
            Toast.makeText(requireContext(), "Uloženo: ${client.baseUrl()}", Toast.LENGTH_SHORT).show()
            refresh()
        }
        authButton.setOnClickListener {
            if (client.isLoggedIn()) {
                // Nejprve odhlásit na serveru (zneplatní refresh token), pak lokálně vyčistit.
                client.refreshToken()?.let { rt ->
                    try {
                        client.api().logout(mapOf("refreshToken" to rt)).enqueue(object : retrofit2.Callback<com.google.gson.JsonObject> {
                            override fun onResponse(call: retrofit2.Call<com.google.gson.JsonObject>, response: retrofit2.Response<com.google.gson.JsonObject>) { /* hotovo */ }
                            override fun onFailure(call: retrofit2.Call<com.google.gson.JsonObject>, t: Throwable) { /* offline — lokální vyčištění níže */ }
                        })
                    } catch (e: Exception) { /* best-effort */ }
                }
                client.clearAuth()
                refresh()
                (activity as? MainActivity)?.refreshAlerts()
            } else {
                startActivity(Intent(requireContext(), AuthActivity::class.java))
            }
        }

        refresh()
        return view
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        client = BazarClient.get(requireContext())
        val loggedIn = client.isLoggedIn()
        hello.text = if (loggedIn) {
            "Přihlášen (${client.userId()})"
        } else {
            "Nepřihlášen (host) — prohlížet lze bez účtu"
        }
        authButton.setText(if (loggedIn) R.string.logout else R.string.login)

        // Položky, které bez účtu nedávají smysl — host je nevidí vůbec.
        val visibility = if (loggedIn) View.VISIBLE else View.GONE
        adminButton.visibility = if (loggedIn && client.isAdmin()) View.VISIBLE else View.GONE
        for (id in LOGGED_IN_ONLY) {
            root.findViewById<View>(id).visibility = visibility
        }
        showAlerts((activity as? MainActivity)?.alertCounts ?: AlertCounts.NONE)
    }

    /** Počet nepřečtených u tlačítek Konverzace a Upozornění (volá i MainActivity). */
    fun showAlerts(counts: AlertCounts) {
        if (!::root.isInitialized) return
        val loggedIn = client.isLoggedIn()
        root.findViewById<Button>(R.id.btn_chats).text =
            withCount(getString(R.string.chats), if (loggedIn) counts.chats else 0)
        root.findViewById<Button>(R.id.btn_notifications).text =
            withCount(getString(R.string.notifications), if (loggedIn) counts.notifications else 0)
    }

    private fun withCount(label: String, count: Int): String =
        if (count > 0) getString(R.string.label_with_count, label, count) else label

    private companion object {
        val LOGGED_IN_ONLY = intArrayOf(
            R.id.btn_chats,
            R.id.btn_deals,
            R.id.btn_notifications,
            R.id.btn_account,
        )
    }
}