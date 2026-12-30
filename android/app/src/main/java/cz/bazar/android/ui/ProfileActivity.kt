package cz.bazar.android.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Dates
import cz.bazar.android.util.J
import cz.bazar.android.util.SellerInfoCache
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Veřejný profil prodejce — hodnocení, odznaky, datum registrace, recenze
 * s odpověďmi/námitkami a vlastní přehled hodnocení (jako web `Profile.tsx`).
 */
class ProfileActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private var sellerId = -1L
    private lateinit var sellerRenderer: ReviewsRenderer
    private lateinit var buyerRenderer: ReviewsRenderer
    private var firstResume = true
    private var ratingCount = 0
    private var ratingAverage = 0.0
    private var buyerRatingCount = 0
    private var buyerRatingAverage = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        sellerId = intent.getLongExtra("id", -1)

        sellerRenderer = ReviewsRenderer(
            this,
            client,
            findViewById<LinearLayout>(R.id.reviews_seller),
            getString(R.string.profile_no_reviews),
        ) { loadReviews() }
        buyerRenderer = ReviewsRenderer(
            this,
            client,
            findViewById<LinearLayout>(R.id.reviews_buyer),
            getString(R.string.profile_no_buyer_reviews),
        ) { loadReviews() }

        findViewById<View>(R.id.btn_deals).setOnClickListener { DealsActivity.open(this) }
        loadProfile()
        loadRating()
        loadBadges()
        loadReviews()
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) {
            firstResume = false
            return
        }
        loadRating()
        loadReviews()
    }

    private fun loadProfile() {
        client.api().user(sellerId).enqueue(object : Ui<JsonObject>(this, getString(R.string.error_profile_not_loaded)) {
            override fun ok(body: JsonObject) {
                findViewById<TextView>(R.id.name).text = J.str(body, "displayName").ifEmpty { getString(R.string.user_fallback) }
                val created = J.str(body, "createdAt")
                findViewById<TextView>(R.id.joined).text = getString(R.string.profile_member_since, Dates.day(created))
            }

            override fun httpError(response: Response<JsonObject>) {
                findViewById<TextView>(R.id.name).text = getString(R.string.error_profile_not_loaded)
            }
        })
    }

    private fun loadRating() {
        SellerInfoCache.rating(client, sellerId) { r ->
            if (isFinishing || isDestroyed) return@rating
            ratingCount = r?.count ?: 0
            ratingAverage = r?.average ?: 0.0
            buyerRatingCount = r?.buyerCount ?: 0
            buyerRatingAverage = r?.buyerAverage ?: 0.0
            paintRatings()
            paintOwner()
        }
    }

    private fun paintRatings() {
        val sellerView = findViewById<TextView>(R.id.rating_seller)
        val buyerView = findViewById<TextView>(R.id.rating_buyer)
        sellerView.text = if (ratingCount > 0) {
            getString(
                R.string.profile_rating_seller_value,
                SellerInfoCache.formatRating(ratingAverage),
                ratingCount,
            )
        } else getString(R.string.profile_rating_seller_empty)
        buyerView.text = if (buyerRatingCount > 0) {
            getString(
                R.string.profile_rating_buyer_value,
                SellerInfoCache.formatRating(buyerRatingAverage),
                buyerRatingCount,
            )
        } else getString(R.string.profile_rating_buyer_empty)
    }

    private fun loadBadges() {
        val scroll = findViewById<View>(R.id.badges_scroll)
        val row = findViewById<LinearLayout>(R.id.badges)
        scroll.visibility = View.GONE
        row.removeAllViews()
        SellerInfoCache.badges(client, sellerId) { b ->
            if (isFinishing || isDestroyed || b == null) return@badges
            row.removeAllViews()
            val dp = { v: Int -> Widgets.dp(this, v) }
            fun addChip(text: String, bgRes: Int, textColorRes: Int) {
                val chip = Widgets.badge(this, text, bgRes, textColorRes)
                chip.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(4) }
                row.addView(chip)
            }
            if (J.bool(b, "trader")) addChip(getString(R.string.seller_type_trader), R.drawable.bg_chip_navy, R.color.white)
            else addChip(getString(R.string.seller_type_private), R.drawable.bg_chip_gray, R.color.text_primary)
            if (J.bool(b, "verifiedTrader")) addChip(getString(R.string.badge_verified_trader), R.drawable.bg_chip_navy, R.color.white)
            if (J.bool(b, "trustedSeller")) addChip(getString(R.string.badge_trusted_seller), R.drawable.bg_chip_gold, R.color.white)
            if (J.bool(b, "highlyRated")) addChip(getString(R.string.badge_high_rating), R.drawable.bg_chip_gold, R.color.white)
            if (J.bool(b, "experienced")) addChip(getString(R.string.badge_experienced), R.drawable.bg_chip_gold, R.color.white)
            if (J.bool(b, "cleanRecord")) addChip(getString(R.string.badge_no_complaints), R.drawable.bg_chip_green, R.color.white)
            scroll.visibility = if (row.childCount > 0) View.VISIBLE else View.GONE
        }
    }

    private fun loadReviews() {
        client.api().reviews(sellerId, "seller", null, 20).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    sellerRenderer.render(emptyList(), showUpheldNote = true)
                    return
                }
                sellerRenderer.render(J.data(body), showUpheldNote = true)
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
        client.api().reviews(sellerId, "buyer", null, 20).enqueue(object : Callback<JsonObject> {
            override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                val body = response.body()
                if (!response.isSuccessful || body == null) {
                    buyerRenderer.render(emptyList(), showUpheldNote = true)
                    return
                }
                buyerRenderer.render(J.data(body), showUpheldNote = true)
            }

            override fun onFailure(call: Call<JsonObject>, t: Throwable) = Unit
        })
    }

    private fun paintOwner() {
        val ownerBox = findViewById<View>(R.id.owner_box)
        val isOwner = client.isLoggedIn() && client.userId() == sellerId
        ownerBox.visibility = if (isOwner) View.VISIBLE else View.GONE
        if (isOwner) {
            val seller = if (ratingCount > 0) {
                getString(R.string.profile_your_rating, SellerInfoCache.formatRating(ratingAverage), ratingCount)
            } else {
                getString(R.string.profile_your_rating_none)
            }
            val buyer = if (buyerRatingCount > 0) {
                getString(R.string.profile_your_buyer_rating, SellerInfoCache.formatRating(buyerRatingAverage), buyerRatingCount)
            } else {
                getString(R.string.profile_your_buyer_rating_none)
            }
            findViewById<TextView>(R.id.owner_rating).text = "$seller\n$buyer"
        }
    }

    companion object {
        fun open(ctx: Context, userId: Long) {
            ctx.startActivity(
                Intent(ctx, ProfileActivity::class.java).putExtra("id", userId),
            )
        }
    }
}