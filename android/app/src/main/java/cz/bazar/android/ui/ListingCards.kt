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
            text = activity.getString(R.string.seller_label, J.str(item, "sellerName").ifEmpty { "#$sellerId" })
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
        view.findViewById<TextView>(R.id.meta).text = activity.getString(
            R.string.card_meta_line,
            J.str(item, "condition"),
            Catalog.catLabel(activity, J.str(item, "category")),
        )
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

        val quick = view.findViewById<MaterialButton>(R.id.btn_quick)
        quick.contentDescription = activity.getString(R.string.quick_view_named, title)
        quick.setOnClickListener { QuickViewDialog.show(activity, client, item, favoriteIds.contains(id)) { onChanged() } }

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

/** Rychlý náhled inzerátu bez odchodu z výpisu — obdoba webového `QuickView.tsx`. */
object QuickViewDialog {
    fun show(
        activity: AppCompatActivity,
        client: BazarClient,
        item: JsonObject,
        initiallyFavorite: Boolean,
        onChanged: () -> Unit,
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_quick_view, null)
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(activity).setView(view).create()
        val id = J.lng(item, "id")
        val sellerId = J.lng(item, "sellerId")
        val title = J.str(item, "title")
        val isOwner = client.isLoggedIn() && client.userId() == sellerId
        val status = J.str(item, "status").ifEmpty { "active" }
        val isActive = status == "active"
        val reserved = isActive && J.bool(item, "reserved")
        val reservedForMe = reserved && J.bool(item, "reservedForMe")
        val reservedForOther = reserved && !reservedForMe && !isOwner
        val canBuy = isActive && !isOwner

        view.findViewById<View>(R.id.qv_close).setOnClickListener { dialog.dismiss() }
        view.findViewById<TextView>(R.id.qv_title).text = title
        view.findViewById<TextView>(R.id.qv_price).text = J.price(J.dec(item, "priceCzk"))
        val sellerName = J.str(item, "sellerName").ifEmpty { "#$sellerId" }
        view.findViewById<TextView>(R.id.qv_meta).text =
            activity.getString(R.string.quick_view_meta, J.str(item, "condition"), J.str(item, "city"), sellerName)
        view.findViewById<TextView>(R.id.qv_desc).text = J.str(item, "description")

        val reservedView = view.findViewById<TextView>(R.id.qv_reserved)
        if (reserved) {
            reservedView.visibility = View.VISIBLE
            reservedView.text = when {
                reservedForMe -> activity.getString(R.string.reserved_for_you)
                isOwner && J.str(item, "reservedBuyerName").isNotBlank() ->
                    activity.getString(R.string.reserved_for_named, J.str(item, "reservedBuyerName"))
                else -> activity.getString(R.string.reserved_short)
            }
        }

        val images = J.arr(item, "images")
        val image = view.findViewById<ImageView>(R.id.qv_image)
        (image as? cz.bazar.android.util.AspectImageView)?.aspectRatio = 4f / 3f
        val counter = view.findViewById<TextView>(R.id.qv_counter)
        val prev = view.findViewById<TextView>(R.id.qv_prev)
        val next = view.findViewById<TextView>(R.id.qv_next)
        var activeIndex = 0
        fun paintImage() {
            if (images.isEmpty()) {
                view.findViewById<View>(R.id.qv_no_image).visibility = View.VISIBLE
                image.setImageDrawable(null)
                prev.visibility = View.GONE
                next.visibility = View.GONE
                counter.visibility = View.GONE
                return
            }
            val idx = activeIndex.coerceIn(0, images.lastIndex)
            ImageLoader.load(
                image,
                ImageLoader.url(client.baseUrl(), id, J.lng(images[idx], "id"), ImageVariant.MEDIUM),
                client,
            )
            val multiple = images.size > 1
            prev.visibility = if (multiple) View.VISIBLE else View.GONE
            next.visibility = if (multiple) View.VISIBLE else View.GONE
            counter.visibility = if (multiple) View.VISIBLE else View.GONE
            counter.text = "${idx + 1} / ${images.size}"
        }
        prev.setOnClickListener {
            if (images.isNotEmpty()) {
                activeIndex = (activeIndex - 1 + images.size) % images.size
                paintImage()
            }
        }
        next.setOnClickListener {
            if (images.isNotEmpty()) {
                activeIndex = (activeIndex + 1) % images.size
                paintImage()
            }
        }
        paintImage()

        val ratingView = view.findViewById<TextView>(R.id.qv_rating)
        ratingView.text = activity.getString(R.string.rating_empty)
        SellerInfoCache.rating(client, sellerId) { r ->
            if (r != null && r.count > 0) {
                ratingView.text = activity.getString(
                    R.string.rating_label_value_count,
                    activity.getString(R.string.role_seller),
                    SellerInfoCache.formatRating(r.average),
                    r.count,
                )
            } else if (r != null) {
                ratingView.text = activity.getString(R.string.rating_seller_empty)
            }
        }

        val actions = view.findViewById<LinearLayout>(R.id.qv_actions)
        var favState = initiallyFavorite
        fun addRow(vararg buttons: Pair<MaterialButton, Float>) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Widgets.dp(activity, 6) }
            }
            buttons.forEachIndexed { idx, (btn, weight) ->
                btn.layoutParams = LinearLayout.LayoutParams(0, Widgets.dp(activity, 42), weight).apply {
                    if (idx > 0) marginStart = Widgets.dp(activity, 6)
                }
                row.addView(btn)
            }
            actions.addView(row)
        }
        fun favButton(): MaterialButton {
            val b = Widgets.button(
                activity,
                if (favState) "★" else "☆",
                Widgets.Btn.OUTLINE_GRAY,
            )
            b.contentDescription = activity.getString(if (favState) R.string.remove_fav else R.string.add_fav)
            b.setOnClickListener {
                Favorites.toggle(
                    activity, client, id, favState,
                    onDone = { now ->
                        favState = now
                        b.text = if (now) "★" else "☆"
                        b.contentDescription = activity.getString(if (now) R.string.remove_fav else R.string.add_fav)
                        onChanged()
                    },
                    onError = { msg -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() },
                )
            }
            return b
        }

        if (canBuy) {
            val buy = Widgets.button(
                activity,
                if (reservedForOther) activity.getString(R.string.reserved_other)
                else if (reservedForMe) activity.getString(R.string.reserved_for_you)
                else activity.getString(R.string.buy_now),
                Widgets.Btn.PRIMARY,
            )
            if (reservedForOther) {
                buy.isEnabled = false
            } else {
                buy.setOnClickListener {
                    dialog.dismiss()
                    ListingActions.buy(activity, client, item) { onChanged() }
                }
            }
            val fav = favButton()
            addRow(buy to 3f, fav to 1f)
        } else {
            if (!isActive) {
                val notice = Widgets.tv(
                    activity,
                    activity.getString(R.string.listing_inactive, Catalog.listingStatusLabel(activity, status)),
                    13f, R.color.text_muted,
                ).apply {
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_box_gray_bg)
                    setPadding(Widgets.dp(activity, 10), Widgets.dp(activity, 8), Widgets.dp(activity, 10), Widgets.dp(activity, 8))
                }
                actions.addView(notice, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Widgets.dp(activity, 6) })
            }
            if (isOwner && isActive) {
                val edit = Widgets.button(activity, activity.getString(R.string.edit_listing), Widgets.Btn.NAVY)
                edit.setOnClickListener {
                    dialog.dismiss()
                    EditActivity.open(activity, id)
                }
                val fav = favButton()
                addRow(edit to 3f, fav to 1f)
            } else {
                val fav = favButton()
                addRow(fav to 1f)
            }
        }
        val detail = Widgets.button(activity, activity.getString(R.string.open_detail), Widgets.Btn.OUTLINE_GRAY)
        detail.setOnClickListener {
            dialog.dismiss()
            DetailActivity.open(activity, id)
        }
        addRow(detail to 1f)
        dialog.setOnDismissListener { onChanged() }
        dialog.show()
    }
}
