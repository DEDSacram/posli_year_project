package cz.bazar.android.util

import android.os.Handler
import android.os.Looper
import com.google.gson.JsonObject
import cz.bazar.android.api.BazarClient
import java.util.concurrent.ConcurrentHashMap

/** Krátká TTL cache hodnocení a odznaků prodejce (60 s) — jako web `widgets.tsx`. */
object SellerInfoCache {
    data class Rating(val average: Double, val count: Int)

    private val handler = Handler(Looper.getMainLooper())
    private data class Entry<T>(val value: T, val at: Long)
    private val ratings = ConcurrentHashMap<Long, Entry<Rating>>()
    private val badges = ConcurrentHashMap<Long, Entry<JsonObject>>()
    private const val TTL_MS = 60_000L

    fun rating(client: BazarClient, userId: Long, callback: (Rating?) -> Unit) {
        val cached = ratings[userId]
        if (cached != null && System.currentTimeMillis() - cached.at < TTL_MS) {
            callback(cached.value)
            return
        }
        client.api().rating(userId).enqueue(object : retrofit2.Callback<JsonObject> {
            override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                val body = response.body()
                if (response.isSuccessful && body != null) {
                    val r = Rating(J.dbl(body, "average", 0.0), J.integer(body, "count"))
                    ratings[userId] = Entry(r, System.currentTimeMillis())
                    handler.post { callback(r) }
                } else {
                    handler.post { callback(null) }
                }
            }

            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                handler.post { callback(null) }
            }
        })
    }

    fun badges(client: BazarClient, userId: Long, callback: (JsonObject?) -> Unit) {
        val cached = badges[userId]
        if (cached != null && System.currentTimeMillis() - cached.at < TTL_MS) {
            callback(cached.value)
            return
        }
        client.api().badges(userId).enqueue(object : retrofit2.Callback<JsonObject> {
            override fun onResponse(call: retrofit2.Call<JsonObject>, response: retrofit2.Response<JsonObject>) {
                val body = response.body()
                if (response.isSuccessful && body != null) {
                    badges[userId] = Entry(body, System.currentTimeMillis())
                    handler.post { callback(body) }
                } else {
                    handler.post { callback(null) }
                }
            }

            override fun onFailure(call: retrofit2.Call<JsonObject>, t: Throwable) {
                handler.post { callback(null) }
            }
        })
    }

    fun bust(userId: Long) {
        ratings.remove(userId)
        badges.remove(userId)
    }

    fun stars(rating: Double): String {
        val full = Math.round(rating).toInt().coerceIn(0, 5)
        return "★".repeat(full) + "☆".repeat(5 - full)
    }
}
