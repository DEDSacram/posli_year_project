package cz.bazar.android.util

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient

/**
 * Oblíbené sjednocené pro hosta (lokální SharedPreferences) i přihlášeného
 * (backend `/favorites`). Při přihlášení se hostova srdíčka sloučí do profilu —
 * stejně jako webový `components/favs.ts`.
 */
object Favorites {
    const val ACTION_CHANGED = "cz.bazar.android.FAVORITES_CHANGED"
    private val main = Handler(Looper.getMainLooper())
    private var merging = false
    private val mergeWaiters = ArrayList<() -> Unit>()

    fun notifyChanged(context: Context) {
        context.applicationContext.sendBroadcast(
            Intent(ACTION_CHANGED).setPackage(context.packageName),
        )
    }

    /** Načte ID oblíbených (host lokálně, uživatel ze serveru po slití hostových). */
    fun loadIds(context: Context, client: BazarClient, onResult: (Set<Long>) -> Unit) {
        if (!client.isLoggedIn()) {
            onResult(GuestFavorites.ids(context).toSet())
            return
        }
        mergeGuest(context, client) {
            client.api().favoriteIds().enqueue(object : retrofit2.Callback<JsonObject> {
                override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                    val body = response.body()
                    val ids = if (response.isSuccessful && body != null) J.longs(body, "ids").toSet() else emptySet()
                    main.post { onResult(ids) }
                }

                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                    main.post { onResult(emptySet()) }
                }
            })
        }
    }

    private fun mergeGuest(context: Context, client: BazarClient, done: () -> Unit) {
        if (!client.isLoggedIn()) {
            done()
            return
        }
        val guestIds = GuestFavorites.ids(context)
        if (guestIds.isEmpty()) {
            done()
            return
        }
        synchronized(this) {
            if (merging) {
                mergeWaiters.add(done)
                return
            }
            merging = true
        }
        val remaining = intArrayOf(guestIds.size)
        val finishOne = {
            remaining[0]--
            if (remaining[0] <= 0) {
                GuestFavorites.clear(context)
                notifyChanged(context)
                val waiters = synchronized(this) {
                    merging = false
                    mergeWaiters.toList().also { mergeWaiters.clear() }
                }
                main.post {
                    done()
                    waiters.forEach { it() }
                }
            }
        }
        for (id in guestIds) {
            client.api().addFavorite(id).enqueue(object : retrofit2.Callback<JsonObject> {
                override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) = finishOne()
                override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) = finishOne()
            })
        }
    }

    fun toggle(
        context: Context,
        client: BazarClient,
        listingId: Long,
        currentlyFavorite: Boolean,
        onDone: (Boolean) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!client.isLoggedIn()) {
            val now = GuestFavorites.toggle(context, listingId)
            notifyChanged(context)
            onDone(now)
            return
        }
        val call = if (currentlyFavorite) client.api().removeFavorite(listingId) else client.api().addFavorite(listingId)
        call.enqueue(object : retrofit2.Callback<JsonObject> {
            override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                if (response.isSuccessful) {
                    notifyChanged(context)
                    main.post { onDone(!currentlyFavorite) }
                } else {
                    val msg = J.errMsg(response, context.getString(R.string.error_action_failed))
                    main.post { onError(msg) }
                }
            }

            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                main.post { onError(context.getString(R.string.error_network, t.message)) }
            }
        })
    }

    fun remove(
        context: Context,
        client: BazarClient,
        listingId: Long,
        notify: Boolean = true,
        onDone: () -> Unit = {},
    ) {
        if (!client.isLoggedIn()) {
            GuestFavorites.remove(context, listingId)
            if (notify) notifyChanged(context)
            onDone()
            return
        }
        client.api().removeFavorite(listingId).enqueue(object : retrofit2.Callback<JsonObject> {
            override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                if (notify) notifyChanged(context)
                main.post { onDone() }
            }

            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                main.post { onDone() }
            }
        })
    }

    /** Odebere všechny oblíbené (host i účet). */
    fun clearAll(context: Context, client: BazarClient, onDone: () -> Unit) {
        if (!client.isLoggedIn()) {
            GuestFavorites.clear(context)
            notifyChanged(context)
            onDone()
            return
        }
        client.api().favoriteIds().enqueue(object : retrofit2.Callback<JsonObject> {
            override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                val body = response.body()
                val ids = if (response.isSuccessful && body != null) J.longs(body, "ids") else emptyList()
                if (ids.isEmpty()) {
                    notifyChanged(context)
                    main.post { onDone() }
                    return
                }
                val remaining = intArrayOf(ids.size)
                for (id in ids) {
                    client.api().removeFavorite(id).enqueue(object : retrofit2.Callback<JsonObject> {
                        override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                            if (--remaining[0] == 0) {
                                notifyChanged(context)
                                main.post { onDone() }
                            }
                        }

                        override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                            if (--remaining[0] == 0) {
                                notifyChanged(context)
                                main.post { onDone() }
                            }
                        }
                    })
                }
            }

            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                main.post { onDone() }
            }
        })
    }
}