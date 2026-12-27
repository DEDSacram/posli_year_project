package cz.bazar.android.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Favorites
import cz.bazar.android.util.J
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Uložené inzeráty — přihlášený je má v profilu, host lokálně (po přihlášení
 * se sloučí). Obsahuje cenu po poklesu, nedostupné inzeráty a hromadné odebrání
 * stejně jako web `Favorites.tsx`.
 */
class FavoritesFragment : Fragment() {

    private lateinit var client: BazarClient
    private lateinit var title: TextView
    private lateinit var btnClear: TextView
    private lateinit var subtitle: TextView
    private lateinit var bannerDrop: TextView
    private lateinit var loading: TextView
    private lateinit var bannerMissing: View
    private lateinit var missingText: TextView
    private lateinit var btnRemoveMissing: TextView
    private lateinit var emptyBox: View
    private lateinit var list: LinearLayout
    private lateinit var emptyMissing: TextView
    private lateinit var cards: ListingCards

    private var ids: Set<Long> = emptySet()
    private var missingIds: List<Long> = emptyList()
    private var loadingNow = false
    private var seq = 0
    private var suppressReload = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isAdded && !suppressReload) load()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.fragment_favorites, container, false)
        client = BazarClient.get(requireContext())
        title = view.findViewById(R.id.title)
        btnClear = view.findViewById(R.id.btn_clear)
        subtitle = view.findViewById(R.id.subtitle)
        bannerDrop = view.findViewById(R.id.banner_drop)
        loading = view.findViewById(R.id.loading)
        bannerMissing = view.findViewById(R.id.banner_missing)
        missingText = view.findViewById(R.id.missing_text)
        btnRemoveMissing = view.findViewById(R.id.btn_remove_missing)
        emptyBox = view.findViewById(R.id.empty_box)
        list = view.findViewById(R.id.list)
        emptyMissing = view.findViewById(R.id.empty_missing)
        cards = ListingCards(requireActivity() as androidx.appcompat.app.AppCompatActivity, client, list) { load() }

        view.findViewById<MaterialButton>(R.id.btn_browse).setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.tab_home)
        }
        btnClear.setOnClickListener { confirmClear() }
        btnRemoveMissing.setOnClickListener {
            if (::client.isInitialized) removeMissing()
        }
        return view
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            requireContext(),
            receiver,
            IntentFilter(Favorites.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStop() {
        try {
            requireContext().unregisterReceiver(receiver)
        } catch (_: Exception) {
            // ignore
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        client = BazarClient.get(requireContext())
        load()
    }

    private fun load() {
        if (!isAdded || loadingNow) return
        loadingNow = true
        val mySeq = ++seq
        loading.visibility = View.VISIBLE
        client = BazarClient.get(requireContext())
        Favorites.loadIds(requireContext(), client) { loadedIds ->
            if (!isAdded || mySeq != seq) return@loadIds
            ids = loadedIds
            if (loadedIds.isEmpty()) {
                loadingNow = false
                loading.visibility = View.GONE
                render(emptyList(), emptyList())
                return@loadIds
            }
            if (client.isLoggedIn()) loadServer(loadedIds, mySeq) else loadGuest(loadedIds, mySeq)
        }
    }

    private fun loadServer(loadedIds: Set<Long>, mySeq: Int) {
        client.api().favorites().enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                activity?.runOnUiThread {
                    if (!isAdded || mySeq != seq) return@runOnUiThread
                    loadingNow = false
                    loading.visibility = View.GONE
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        render(emptyList(), emptyList())
                        return@runOnUiThread
                    }
                    val rows = J.data(body)
                    val visible = rows.filter { !J.bool(it, "removed") }
                    val missing = rows.filter { J.bool(it, "removed") }.map { J.lng(it, "id") }
                    render(visible, missing)
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                activity?.runOnUiThread {
                    if (!isAdded || mySeq != seq) return@runOnUiThread
                    loadingNow = false
                    loading.visibility = View.GONE
                    render(emptyList(), emptyList())
                }
            }
        })
    }

    private fun loadGuest(loadedIds: Set<Long>, mySeq: Int) {
        val ordered = loadedIds.toList()
        val found = arrayOfNulls<JsonObject>(ordered.size)
        val gone = ArrayList<Long>()
        var remaining = ordered.size
        fun done() {
            if (remaining > 0) return
            activity?.runOnUiThread {
                if (!isAdded || mySeq != seq) return@runOnUiThread
                loadingNow = false
                loading.visibility = View.GONE
                val items = found.filterNotNull()
                val missing = ordered.filterIndexed { idx, _ -> found[idx] == null }
                render(items, missing)
            }
        }
        ordered.forEachIndexed { idx, id ->
            client.api().listing(id).enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    val body = response.body()
                    if (response.isSuccessful && body != null) found[idx] = body
                    remaining--
                    done()
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    remaining--
                    done()
                }
            })
        }
    }

    private fun render(items: List<JsonObject>, missing: List<Long>) {
        missingIds = missing
        title.text = if (ids.isNotEmpty()) "Uložené inzeráty (${ids.size})" else "Uložené inzeráty"
        btnClear.visibility = if (ids.isNotEmpty()) View.VISIBLE else View.GONE
        subtitle.text = if (client.isLoggedIn()) {
            "Uloženo ve vašem profilu — uvidíte je na každém zařízení po přihlášení. Když prodejce sníží cenu, dostanete o tom upozornění v menu profilu."
        } else {
            "Nejste přihlášeni — srdíčka se drží jen v tomto prohlížeči. Po přihlášení se přesunou do profilu."
        }

        val drops = items.count { (J.dec(it, "priceDrop")?.signum() ?: 0) > 0 }
        if (drops > 0) {
            bannerDrop.visibility = View.VISIBLE
            bannerDrop.text = "🏷️ U $drops uložených inzerátů klesla cena od uložení. Upozornění najdete také v menu profilu."
        } else bannerDrop.visibility = View.GONE

        if (ids.isEmpty()) {
            emptyBox.visibility = View.VISIBLE
            bannerMissing.visibility = View.GONE
            emptyMissing.visibility = View.GONE
            list.removeAllViews()
            return
        }
        emptyBox.visibility = View.GONE

        if (missing.isNotEmpty()) {
            bannerMissing.visibility = View.VISIBLE
            missingText.text = "${missing.size}× uložený inzerát už není dostupný (prodaný/smazaný)."
        } else bannerMissing.visibility = View.GONE

        cards.render(items, ids)
        if (items.isEmpty() && missing.isNotEmpty()) {
            emptyMissing.visibility = View.VISIBLE
        } else emptyMissing.visibility = View.GONE
    }

    private fun removeMissing() {
        val targets = missingIds
        if (targets.isEmpty()) return
        suppressReload = true
        var remaining = targets.size
        for (id in targets) {
            Favorites.remove(requireContext(), client, id, notify = false) {
                remaining--
                if (remaining <= 0 && isAdded) {
                    suppressReload = false
                    Favorites.notifyChanged(requireContext())
                    load()
                }
            }
        }
    }

    private fun confirmClear() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle("Odebrat všechny uložené inzeráty?")
            .setPositiveButton("Odebrat vše") { _, _ ->
                Favorites.clearAll(requireContext(), client) {
                    client.api().markAllNotificationsRead().enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) = Unit
                        override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
                    })
                    (activity as? MainActivity)?.refreshAlerts()
                    if (isAdded) load()
                }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }
}
