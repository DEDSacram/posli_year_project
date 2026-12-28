package cz.bazar.android.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Všechna upozornění na zlevnění uložených inzerátů. Stejná data jako
 * inline seznam v profilovém menu na webu, na Androidu i jako samostatná stránka.
 */
class NotificationsActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private lateinit var count: TextView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notifications)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }

        if (!client.isLoggedIn()) {
            Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show()
            AuthActivity.open(this)
            finish()
            return
        }

        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        count = findViewById(R.id.count)
        progress = findViewById(R.id.progress)

        findViewById<MaterialButton>(R.id.read_all).setOnClickListener {
            client.api().markAllNotificationsRead().enqueue(
                object : Ui<JsonObject>(this, getString(R.string.error_mark_read)) {
                    override fun ok(body: JsonObject) {
                        Toast.makeText(
                            this@NotificationsActivity,
                            getString(R.string.marked_read, J.integer(body, "marked")),
                            Toast.LENGTH_SHORT,
                        ).show()
                        load()
                    }
                },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (::client.isInitialized && client.isLoggedIn()) load()
    }

    private fun load() {
        progress.visibility = View.VISIBLE
        client.api().notifications(null).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    val body = response.body()
                    if (!response.isSuccessful || body == null) {
                        list.removeAllViews()
                        empty.text = J.errMsg(response, getString(R.string.notifications_error_load))
                        empty.visibility = View.VISIBLE
                        return@runOnUiThread
                    }
                    render(J.data(body))
                }
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    list.removeAllViews()
                    empty.text = getString(R.string.error_network, t.message)
                    empty.visibility = View.VISIBLE
                }
            }
        })
    }

    private fun render(data: List<JsonObject>) {
        val dp = { v: Int -> Widgets.dp(this, v) }
        list.removeAllViews()
        val unread = data.count { !J.bool(it, "read") }
        count.text = getString(R.string.notifications_count, unread)
        empty.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
        empty.text = getString(R.string.no_notifications)
        for (n in data) {
            val id = J.lng(n, "id")
            val isUnread = !J.bool(n, "read")
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@NotificationsActivity, R.drawable.bg_card)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
                isClickable = true
                setOnClickListener {
                    if (isUnread) {
                        client.api().markNotificationRead(id).enqueue(object : Callback<JsonObject> {
                            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) = Unit
                            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
                        })
                    }
                    DetailActivity.open(this@NotificationsActivity, J.lng(n, "listingId"))
                }
            }
            val title = Widgets.tv(
                this,
                (if (isUnread) "● " else "○ ") + J.str(n, "title").ifEmpty { getString(R.string.price_drop_title) },
                14f,
                R.color.text_primary,
                isUnread,
            )
            card.addView(title)
            val old = J.dec(n, "oldPriceCzk")
            val new = J.dec(n, "newPriceCzk")
            val subtitle = if (old != null && new != null && old.signum() > 0 && new.signum() > 0) {
                getString(R.string.price_drop_text, J.price(old), J.price(new))
            } else ""
            if (subtitle.isNotEmpty()) {
                card.addView(Widgets.tv(this, subtitle, 12f, R.color.text_muted).apply {
                    setPadding(0, dp(2), 0, 0)
                })
            }
            list.addView(card)
        }
    }

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, NotificationsActivity::class.java))
        }
    }
}