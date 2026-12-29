package cz.bazar.android.ui

import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Dates
import cz.bazar.android.util.J
import cz.bazar.android.util.SellerInfoCache
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets

/**
 * Karty recenzí jako webový `VerifiedReview` + akce prodejce (veřejná odpověď
 * jednou a námitka proti hodnocení). Používá detail inzerátu i veřejný profil.
 */
class ReviewsRenderer(
    private val activity: AppCompatActivity,
    private val client: BazarClient,
    private val container: LinearLayout,
    private val emptyText: String,
    private val onChanged: () -> Unit,
) {
    fun render(reviews: List<JsonObject>, showUpheldNote: Boolean = false) {
        container.removeAllViews()
        if (reviews.isEmpty()) {
            container.addView(Widgets.tv(activity, emptyText, 14f, R.color.text_muted))
            return
        }
        val me = client.userId()
        for (r in reviews) {
            container.addView(reviewCard(r, me, showUpheldNote))
        }
    }

    private fun reviewCard(r: JsonObject, me: Long?, showUpheldNote: Boolean): View {
        val dp = { v: Int -> Widgets.dp(activity, v) }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(activity, R.drawable.bg_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rating = J.integer(r, "rating")
        header.addView(Widgets.tv(activity, "★ ${SellerInfoCache.formatRating(rating.toDouble())}", 14f, R.color.green, true))
        if (J.bool(r, "verifiedPurchase")) {
            header.addView(Widgets.tv(activity, activity.getString(R.string.review_verified_purchase), 12f, R.color.green).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        }
        when (J.str(r, "disputeStatus")) {
            "open" -> header.addView(Widgets.badge(activity, activity.getString(R.string.review_dispute_open), R.drawable.bg_chip_amber_soft, R.color.amber_dark).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(6) }
            })
            "rejected" -> header.addView(Widgets.badge(activity, activity.getString(R.string.review_dispute_rejected), R.drawable.bg_chip_gray_soft, R.color.text_primary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(6) }
            })
        }
        card.addView(header)

        card.addView(Widgets.tv(activity, J.str(r, "text"), 14f, R.color.text_primary).apply {
            setPadding(0, dp(4), 0, 0)
        })

        val response = J.str(r, "responseText")
        if (response.isNotBlank()) {
            val reply = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            reply.addView(View(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.border))
                layoutParams = LinearLayout.LayoutParams(dp(2), LinearLayout.LayoutParams.MATCH_PARENT)
            })
            val text = Widgets.tv(activity, activity.getString(R.string.review_seller_reply, response), 13f, R.color.text_primary).apply {
                setPadding(dp(8), 0, 0, 0)
            }
            text.setTypeface(text.typeface, android.graphics.Typeface.NORMAL)
            reply.addView(text)
            card.addView(reply)
        }

        if (showUpheldNote && J.str(r, "disputeStatus") == "upheld") {
            card.addView(Widgets.tv(activity, activity.getString(R.string.review_dispute_upheld, Dates.day(J.str(r, "createdAt"))), 11f, R.color.text_light).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }

        val reviewId = J.lng(r, "id")
        if (me != null && J.lng(r, "revieweeId") == me) {
            if (response.isBlank()) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }
                val input = EditText(activity).apply {
                    hint = activity.getString(R.string.reply_hint)
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_input)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    minHeight = dp(40)
                }
                val send = Widgets.button(activity, activity.getString(R.string.reply), Widgets.Btn.OUTLINE, small = true)
                send.setOnClickListener {
                    val text = input.text.toString().trim()
                    if (text.isEmpty()) {
                        Toast.makeText(activity, activity.getString(R.string.review_reply_required), Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    send.isEnabled = false
                    client.api().respond(reviewId, mapOf("text" to text)).enqueue(
                        object : Ui<JsonObject>(activity, activity.getString(R.string.review_error_reply)) {
                            override fun settle() {
                                send.isEnabled = true
                            }

                            override fun ok(body: JsonObject) {
                                Toast.makeText(activity, activity.getString(R.string.review_reply_saved), Toast.LENGTH_SHORT).show()
                                onChanged()
                            }
                        },
                    )
                }
                row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                })
                row.addView(send)
                card.addView(row)
            }

            if (J.str(r, "disputeStatus") != "open") {
                val toggle = Widgets.tv(activity, activity.getString(R.string.review_dispute_btn), 12f, R.color.text_muted).apply {
                    setPadding(0, dp(8), 0, 0)
                    isClickable = true
                    setOnClickListener { }
                }
                val disputeBox = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_box_gray_bg)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(6) }
                }
                disputeBox.addView(Widgets.tv(
                    activity,
                    activity.getString(R.string.review_dispute_info),
                    12f, R.color.text_muted,
                ))
                val reason = EditText(activity).apply {
                    hint = activity.getString(R.string.dispute_hint)
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                    minLines = 3
                    gravity = Gravity.TOP
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_input)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(6) }
                }
                val send = Widgets.button(activity, activity.getString(R.string.review_dispute_submit), Widgets.Btn.NAVY, small = true)
                send.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
                send.setOnClickListener {
                    val text = reason.text.toString().trim()
                    if (text.length < 10) {
                        Toast.makeText(activity, R.string.dispute_too_short, Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    send.isEnabled = false
                    client.api().disputeReview(reviewId, mapOf("reason" to text)).enqueue(
                        object : Ui<JsonObject>(activity, activity.getString(R.string.review_error_dispute)) {
                            override fun settle() {
                                send.isEnabled = true
                            }

                            override fun ok(body: JsonObject) {
                                Toast.makeText(activity, R.string.dispute_sent, Toast.LENGTH_LONG).show()
                                onChanged()
                            }
                        },
                    )
                }
                disputeBox.addView(reason)
                disputeBox.addView(send)
                toggle.setOnClickListener {
                    disputeBox.visibility = if (disputeBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
                card.addView(toggle)
                card.addView(disputeBox)
            }
        }
        return card
    }
}