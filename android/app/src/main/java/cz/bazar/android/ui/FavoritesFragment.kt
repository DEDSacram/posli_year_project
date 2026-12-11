package cz.bazar.android.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.Ui

/** Oblíbené: přihlášený má v profilu (backend), host lokálně (po přihlášení se sloučí). */
class FavoritesFragment : Fragment() {

    private lateinit var client: BazarClient
    private lateinit var adapter: ListingAdapter
    private lateinit var progress: ProgressBar
    private lateinit var empty: TextView

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.fragment_list, container, false)
        client = BazarClient.get(requireContext())
        progress = view.findViewById(R.id.progress)
        empty = view.findViewById(R.id.empty)
        adapter = ListingAdapter(requireContext(), client) { item ->
            DetailActivity.open(requireContext(), J.lng(item, "id"))
        }
        view.findViewById<ListView>(R.id.list).adapter = adapter
        return view
    }

    override fun onResume() {
        super.onResume()
        client = BazarClient.get(requireContext())
        load()
    }

    private fun load() {
        if (!client.isLoggedIn()) {
            loadGuestListings()
            return
        }
        empty.setText(R.string.no_results)
        // Hostova lokální srdíčka sloučit do profilu (jednou), pak načíst ze serveru.
        val guestIds = cz.bazar.android.util.GuestFavorites.ids(requireContext())
        if (guestIds.isEmpty()) {
            loadServerFavorites()
            return
        }
        progress.visibility = View.VISIBLE
        var remaining = guestIds.size
        for (id in guestIds) {
            client.api().addFavorite(id).enqueue(
                object : Ui<JsonObject>(requireActivity(), "") {
                    override fun settle() {
                        remaining--
                        if (remaining == 0 && isAdded) {
                            cz.bazar.android.util.GuestFavorites.clear(requireContext())
                            loadServerFavorites()
                        }
                    }

                    override fun ok(body: JsonObject) = Unit
                    override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
                },
            )
        }
    }

    private fun loadServerFavorites() {
        progress.visibility = View.VISIBLE
        client.api().favorites().enqueue(
            object : Ui<JsonObject>(requireActivity(), "Načtení selhalo") {
                override fun settle() {
                    if (isAdded) progress.visibility = View.GONE
                }

                override fun ok(body: JsonObject) {
                    if (!isAdded) return
                    adapter.set(J.data(body))
                    empty.visibility = if (adapter.count == 0) View.VISIBLE else View.GONE
                }
            },
        )
    }

    /** Host nemá profil — inzeráty našich lokálních srdíček načteme veřejným API. */
    private fun loadGuestListings() {
        val ids = cz.bazar.android.util.GuestFavorites.ids(requireContext())
        if (ids.isEmpty()) {
            adapter.set(null)
            empty.setText(R.string.no_results)
            empty.visibility = View.VISIBLE
            return
        }
        empty.setText(R.string.no_results)
        progress.visibility = View.VISIBLE
        val collected = mutableListOf<JsonObject>()
        var remaining = ids.size
        for (id in ids) {
            client.api().listing(id).enqueue(
                object : Ui<JsonObject>(requireActivity(), "") {
                    override fun settle() {
                        remaining--
                        if (remaining == 0 && isAdded) {
                            progress.visibility = View.GONE
                            val ordered = ids.mapNotNull { wanted ->
                                collected.firstOrNull { J.lng(it, "id") == wanted }
                            }
                            adapter.set(ordered)
                            empty.visibility = if (adapter.count == 0) View.VISIBLE else View.GONE
                        }
                    }

                    override fun ok(body: JsonObject) {
                        collected.add(body)
                    }

                    override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = Unit
                },
            )
        }
    }
}