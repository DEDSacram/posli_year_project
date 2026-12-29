package cz.bazar.android.util

import android.os.Handler
import android.os.Looper
import com.google.gson.JsonObject
import cz.bazar.android.api.BazarClient
import java.util.concurrent.ConcurrentHashMap

/** Krátká TTL cache hodnocení a odznaků prodejce (60 s) — jako web `widgets.tsx`. */
object SellerInfoCache {
    data class Rating(
        val average: Double,
        val count: Int,
        val buyerAverage: Double = 0.0,
        val buyerCount: Int = 0,
    )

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
                    val sellerAvg = J.dbl(body, "sellerAverage", J.dbl(body, "average", 0.0))
                    val sellerCount = if (body.has("sellerCount")) J.integer(body, "sellerCount") else J.integer(body, "count")
                    val r = Rating(
                        average = sellerAvg,
                        count = sellerCount,
                        buyerAverage = J.dbl(body, "buyerAverage", 0.0),
                        buyerCount = J.integer(body, "buyerCount"),
                    )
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

    /** Hodnocení jako 4/5 nebo 4.5/5 (max. jedno desetinné místo). */
    fun formatRating(rating: Double): String {
        val rounded = Math.round(rating.coerceIn(0.0, 5.0) * 10.0) / 10.0
        val number = if (rounded == Math.floor(rounded)) rounded.toInt().toString()
        else String.format(java.util.Locale.US, "%.1f", rounded)
        return "$number/5"
    }

    fun stars(rating: Double): String = "★ ${formatRating(rating)}"
}
