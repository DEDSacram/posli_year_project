package cz.bazar.android.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.Catalog
import cz.bazar.android.util.Favorites
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.ImageVariant
import cz.bazar.android.util.J
import cz.bazar.android.util.SellerInfoCache
import cz.bazar.android.util.Widgets

/**
 * Kompaktní karta inzerátu na Home / Hledání / Oblíbených — obdoba webové
 * `ListingCard.tsx`: vlevo hlavní fotka + další fotky přímo pod ní, vpravo
 * titulek, prodejce s hodnocením, popis, vždy viditelná lokalita, cena a akce.
 */
class ListingCards(
    private val activity: AppCompatActivity,
    private val client: BazarClient,
    private val container: LinearLayout,
    private val onChanged: () -> Unit = {},
) {
    fun render(items: List<JsonObject>, favoriteIds: Set<Long>) {
        container.removeAllViews()
        for (item in items) addCard(item, favoriteIds)
    }

    fun addCard(item: JsonObject, favoriteIds: Set<Long>): View {
        val view = LayoutInflater.from(activity).inflate(R.layout.item_listing, container, false)
        val id = J.lng(item, "id")
        val sellerId = J.lng(item, "sellerId")
        val title = J.str(item, "title")
        val images = J.arr(item, "images")
        val isOwner = client.isLoggedIn() && client.userId() == sellerId
        val status = J.str(item, "status").ifEmpty { "active" }
        val isActive = status == "active"
        val reserved = isActive && J.bool(item, "reserved")
        val reservedForMe = reserved && J.bool(item, "reservedForMe")
        val reservedForOther = reserved && !reservedForMe && !isOwner
        val canBuy = isActive && !isOwner

        val imgMain = view.findViewById<ImageView>(R.id.img_main)
        (imgMain as? cz.bazar.android.util.AspectImageView)?.aspectRatio = 4f / 3f
        val imgEmpty = view.findViewById<TextView>(R.id.img_empty)
        if (images.isNotEmpty()) {
            val first = images[0]
            ImageLoader.load(
                imgMain,
                ImageLoader.url(client.baseUrl(), id, J.lng(first, "id"), ImageVariant.MEDIUM),
                client,
            )
        } else {
            imgEmpty.visibility = View.VISIBLE
            imgMain.setImageDrawable(null)
        }
        imgMain.setOnClickListener { DetailActivity.open(activity, id) }

        val priceDrop = J.dec(item, "priceDrop")
        if (priceDrop != null && priceDrop.signum() > 0) {
            view.findViewById<TextView>(R.id.tv_price_drop).apply {
                visibility = View.VISIBLE
                text = activity.getString(R.string.card_price_drop, J.price(priceDrop))
            }
        }
        val reservedBadge = view.findViewById<TextView>(R.id.tv_reserved)
        if (reserved) {
            reservedBadge.visibility = View.VISIBLE
            reservedBadge.text = when {
                reservedForMe -> activity.getString(R.string.reserved_for_you)
                isOwner && J.str(item, "reservedBuyerName").isNotBlank() ->
                    activity.getString(R.string.reserved_for_named, J.str(item, "reservedBuyerName"))
                else -> activity.getString(R.string.reserved_short)
            }
        }

        view.findViewById<TextView>(R.id.title).apply {
            text = title
            setOnClickListener { DetailActivity.open(activity, id) }
        }
        view.findViewById<TextView>(R.id.seller).apply {
            text = activity.getString(R.string.seller_label, J.str(item, "sellerName").ifEmpty { activity.getString(R.string.user_fallback) })
            setOnClickListener { ProfileActivity.open(activity, sellerId) }
        }
        val ratingView = view.findViewById<TextView>(R.id.rating)
        ratingView.text = activity.getString(R.string.rating_empty)
        SellerInfoCache.rating(client, sellerId) { rating ->
            if (rating != null && rating.count > 0) {
                ratingView.text = activity.getString(R.string.rating_value_count, SellerInfoCache.formatRating(rating.average), rating.count)
            } else if (rating != null) {
                ratingView.text = activity.getString(R.string.rating_empty)
                ratingView.setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            }
        }
        view.findViewById<TextView>(R.id.desc).text = J.str(item, "description")
        view.findViewById<TextView>(R.id.location).text =
            activity.getString(R.string.card_location, J.str(item, "city"))

        view.findViewById<TextView>(R.id.price).text = J.price(J.dec(item, "priceCzk"))

        val primary = view.findViewById<MaterialButton>(R.id.btn_primary)
        when {
            canBuy && reservedForOther -> {
                primary.text = activity.getString(R.string.reserved_other)
                primary.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(activity, R.color.surface_gray),
                )
                primary.setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
                primary.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.border))
                primary.strokeWidth = Widgets.dp(activity, 1)
                primary.isEnabled = false
            }
            canBuy -> {
                primary.text = if (reservedForMe) activity.getString(R.string.reserved_for_you) else activity.getString(R.string.buy_now)
                primary.setOnClickListener { ListingActions.buy(activity, client, item) }
            }
            isOwner && isActive -> {
                primary.text = activity.getString(R.string.edit_listing)
                primary.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.navy))
                primary.setOnClickListener { EditActivity.open(activity, id) }
            }
            else -> {
                primary.text = Catalog.listingStatusLabel(activity, status)
                primary.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.surface_gray))
                primary.setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
                primary.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.border))
                primary.strokeWidth = Widgets.dp(activity, 1)
                primary.isEnabled = false
            }
        }

        val message = view.findViewById<MaterialButton>(R.id.btn_contact)
        message.visibility = if (isOwner) View.GONE else View.VISIBLE
        message.contentDescription = activity.getString(R.string.write_seller)
        message.setOnClickListener {
            ListingActions.contact(activity, client, item, sendInterest = false)
        }

        val fav = view.findViewById<TextView>(R.id.btn_fav)
        fun paintFav(isFav: Boolean) {
            fav.text = if (isFav) "★" else "☆"
            fav.setTextColor(ContextCompat.getColor(activity, if (isFav) R.color.amber else R.color.text_muted))
            fav.contentDescription = activity.getString(if (isFav) R.string.remove_fav else R.string.add_fav)
            fav.tag = isFav
        }
        paintFav(favoriteIds.contains(id))
        fav.setOnClickListener {
            val currently = fav.tag as? Boolean ?: false
            Favorites.toggle(
                activity, client, id, currently,
                onDone = { now ->
                    paintFav(now)
                    onChanged()
                },
                onError = { msg -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() },
            )
        }

        // Další fotky přímo pod hlavní fotkou — bez duplicity hlavní.
        val thumbs = view.findViewById<LinearLayout>(R.id.thumbs)
        thumbs.removeAllViews()
        val extra = images.drop(1).take(3)
        val remaining = (images.size - 4).coerceAtLeast(0)
        if (extra.isEmpty()) thumbs.visibility = View.GONE
        extra.forEachIndexed { idx, img ->
            val box = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(Widgets.dp(activity, 33), Widgets.dp(activity, 33)).apply {
                    marginEnd = Widgets.dp(activity, 3)
                }
                setBackgroundResource(R.drawable.bg_thumb_normal)
                setOnClickListener { DetailActivity.open(activity, id) }
            }
            val iv = ImageView(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = null
            }
            ImageLoader.load(iv, ImageLoader.url(client.baseUrl(), id, J.lng(img, "id"), ImageVariant.THUMB), client)
            box.addView(iv)
            if (idx == 2 && remaining > 0) {
                box.addView(TextView(activity).apply {
                    text = "+$remaining"
                    textSize = 10f
                    setTextColor(ContextCompat.getColor(activity, R.color.white))
                    setBackgroundColor(0x73000000)
                    gravity = android.view.Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                })
            }
            thumbs.addView(box)
        }

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = Widgets.dp(activity, 10) }
        container.addView(view, lp)
        return view
    }
}
