package cz.bazar.android.ui

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Czk
import cz.bazar.android.util.J
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/** Akce kupujícího u inzerátu — stejné pořadí API volání jako web `listingActions.tsx`. */
object ListingActions {

    fun requireLogin(activity: Activity, client: BazarClient): Boolean {
        if (client.isLoggedIn()) return true
        Toast.makeText(activity, R.string.login_required, Toast.LENGTH_LONG).show()
        AuthActivity.open(activity)
        return false
    }

    fun buy(activity: Activity, client: BazarClient, item: JsonObject, onFinished: () -> Unit = {}) {
        if (!requireLogin(activity, client)) return
        // Existující rezervace (tlačítko „Rezervováno pro vás“) jen otevře chat bez další zprávy.
        if (J.bool(item, "reservedForMe")) {
            contact(activity, client, item, sendInterest = false)
            return
        }
        val id = J.lng(item, "id")
        apiCall(activity, client.api().reserve(mapOf("listingId" to id)), activity.getString(R.string.error_reserve)) { tx ->
            val txId = J.lng(tx, "id")
            // Zprávu posíláme jen při skutečném vzniku rezervace, ne při idempotentním opakování.
            val created = J.bool(tx, "created")
            client.api().conversation(mapOf("listingId" to id)).enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    val conv = response.body()
                    if (!response.isSuccessful || conv == null) {
                        toast(activity, J.errMsg(response, activity.getString(R.string.error_chat)))
                        return
                    }
                    val convId = J.lng(conv, "id")
                    if (!created) {
                        activity.runOnUiThread {
                            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                            onFinished()
                            ChatActivity.openThread(activity, convId)
                        }
                        return
                    }
                    val message = activity.getString(
                        R.string.msg_reserve,
                        J.str(item, "title"),
                        J.price(J.dec(item, "priceCzk")),
                        txId,
                    )
                    client.api().message(mapOf("conversationId" to convId, "bodyText" to message))
                        .enqueue(object : Callback<JsonObject> {
                            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                                activity.runOnUiThread {
                                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                    onFinished()
                                    ChatActivity.openThread(activity, convId)
                                }
                            }

                            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                                activity.runOnUiThread {
                                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                    onFinished()
                                    ChatActivity.openThread(activity, convId)
                                }
                            }
                        })
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, activity.getString(R.string.error_network, t.message), Toast.LENGTH_LONG).show()
                    }
                }
            })
        }
    }

    /** Otevře konverzaci; při [sendInterest] pošle předvyplněnou zprávu zájmu (jako web). */
    fun contact(activity: Activity, client: BazarClient, item: JsonObject, sendInterest: Boolean) {
        if (!requireLogin(activity, client)) return
        val id = J.lng(item, "id")
        client.api().conversation(mapOf("listingId" to id)).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val conv = response.body()
                if (!response.isSuccessful || conv == null) {
                    activity.runOnUiThread { Toast.makeText(activity, J.errMsg(response, activity.getString(R.string.error_chat)), Toast.LENGTH_LONG).show() }
                    return
                }
                val convId = J.lng(conv, "id")
                if (!sendInterest) {
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) ChatActivity.openThread(activity, convId)
                    }
                    return
                }
                client.api().message(mapOf("conversationId" to convId, "bodyText" to activity.getString(R.string.msg_interest)))
                    .enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed) ChatActivity.openThread(activity, convId)
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed) ChatActivity.openThread(activity, convId)
                            }
                        }
                    })
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                activity.runOnUiThread { Toast.makeText(activity, activity.getString(R.string.error_network, t.message), Toast.LENGTH_LONG).show() }
            }
        })
    }

    fun makeOffer(activity: Activity, client: BazarClient, item: JsonObject, rawPrice: String) {
        if (!requireLogin(activity, client)) return
        val price = Czk.parse(rawPrice)
        if (price == null || price < Czk.MIN) {
            Toast.makeText(activity, R.string.offer_required, Toast.LENGTH_LONG).show()
            return
        }
        val id = J.lng(item, "id")
        client.api().conversation(mapOf("listingId" to id)).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val conv = response.body()
                if (!response.isSuccessful || conv == null) {
                    activity.runOnUiThread { Toast.makeText(activity, J.errMsg(response, activity.getString(R.string.error_chat)), Toast.LENGTH_LONG).show() }
                    return
                }
                val convId = J.lng(conv, "id")
                val message = activity.getString(R.string.msg_offer, J.price(price), J.str(item, "title"))
                client.api().message(
                    mapOf("conversationId" to convId, "bodyText" to message, "offerPriceCzk" to price),
                )
                    .enqueue(object : Callback<JsonObject> {
                        override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed) ChatActivity.openThread(activity, convId)
                            }
                        }

                        override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed) ChatActivity.openThread(activity, convId)
                            }
                        }
                    })
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                activity.runOnUiThread { Toast.makeText(activity, activity.getString(R.string.error_network, t.message), Toast.LENGTH_LONG).show() }
            }
        })
    }

    private fun apiCall(
        activity: Activity,
        call: Call<JsonObject>,
        fallback: String,
        onOk: (JsonObject) -> Unit,
    ) {
        call.enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (response.isSuccessful && body != null) onOk(body)
                    else Toast.makeText(activity, J.errMsg(response, fallback), Toast.LENGTH_LONG).show()
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed)
                        Toast.makeText(activity, activity.getString(R.string.error_network, t.message), Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun toast(activity: Activity, message: String) {
        activity.runOnUiThread { Toast.makeText(activity, message, Toast.LENGTH_LONG).show() }
    }
}