package cz.bazar.android.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.TypedValue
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
 * Karta inzerátu na Home / Hledání / Oblíbených — obsah a akce jako web
 * (`ListingCard.tsx`), jen přeuspořádané pro úzký displej: fotka nahoře,
 * text, cena, akce, náhledy a prodejce pod sebou.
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
        val canBuy = isActive && !isOwner

        val imgMain = view.findViewById<ImageView>(R.id.img_main)
        (imgMain as? cz.bazar.android.util.AspectImageView)?.aspectRatio = 16f / 9f
        val imgEmpty = view.findViewById<TextView>(R.id.img_empty)
        if (images.isNotEmpty()) {
            val first = images[0]
            ImageLoader.load(
                imgMain,
                // Na webu je fotka karty malá (thumb), na telefonu ale zabírá celou šířku
                // displeje — thumb (≤ 320 px) by byl rozmazaný, proto medium.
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

        view.findViewById<TextView>(R.id.title).apply {
            text = title
            setOnClickListener { DetailActivity.open(activity, id) }
        }
        view.findViewById<TextView>(R.id.desc).text = J.str(item, "description")
        view.findViewById<TextView>(R.id.meta).text =
            activity.getString(R.string.card_meta, J.str(item, "condition"), Catalog.catLabel(activity, J.str(item, "category")), J.str(item, "city"))
        view.findViewById<TextView>(R.id.price).text = J.price(J.dec(item, "priceCzk"))

        val primary = view.findViewById<MaterialButton>(R.id.btn_primary)
        when {
            canBuy -> {
                primary.text = activity.getString(R.string.buy_now)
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

        val fav = view.findViewById<MaterialButton>(R.id.btn_fav)
        fun paintFav(isFav: Boolean) {
            fav.text = if (isFav) activity.getString(R.string.in_fav_check) else activity.getString(R.string.add_fav)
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

        val contact = view.findViewById<MaterialButton>(R.id.btn_contact)
        if (canBuy) {
            contact.visibility = View.VISIBLE
            contact.setOnClickListener { ListingActions.contact(activity, client, item, sendInterest = true) }
        } else {
            contact.visibility = View.GONE
            val lp = fav.layoutParams as LinearLayout.LayoutParams
            lp.weight = 1f
            fav.layoutParams = lp
        }

        val thumbs = view.findViewById<LinearLayout>(R.id.thumbs)
        thumbs.removeAllViews()
        if (images.isNotEmpty()) {
            images.take(3).forEach { img ->
                val iv = ImageView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(Widgets.dp(activity, 34), Widgets.dp(activity, 34)).apply {
                        marginEnd = Widgets.dp(activity, 3)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = null
                    setBackgroundResource(R.drawable.bg_thumb_normal)
                    setPadding(0, 0, 0, 0)
                    setOnClickListener { DetailActivity.open(activity, id) }
                }
                ImageLoader.load(iv, ImageLoader.url(client.baseUrl(), id, J.lng(img, "id"), ImageVariant.THUMB), client)
                thumbs.addView(iv)
            }
        } else {
            thumbs.visibility = View.GONE
        }

        val sellerView = view.findViewById<TextView>(R.id.seller)
        sellerView.text = activity.getString(R.string.seller_label, J.str(item, "sellerName").ifEmpty { "#$sellerId" })
        sellerView.setOnClickListener { ProfileActivity.open(activity, sellerId) }
        val ratingView = view.findViewById<TextView>(R.id.rating)
        SellerInfoCache.rating(client, sellerId) { rating ->
            if (rating != null && rating.count > 0) {
                ratingView.text = SellerInfoCache.stars(rating.average)
                ratingView.visibility = View.VISIBLE
            } else {
                ratingView.visibility = View.GONE
            }
        }

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = Widgets.dp(activity, 16) }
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
        val canBuy = isActive && !isOwner

        view.findViewById<View>(R.id.qv_close).setOnClickListener { dialog.dismiss() }
        view.findViewById<TextView>(R.id.qv_title).text = title
        view.findViewById<TextView>(R.id.qv_price).text = J.price(J.dec(item, "priceCzk"))
        val sellerName = J.str(item, "sellerName").ifEmpty { "#$sellerId" }
        view.findViewById<TextView>(R.id.qv_meta).text =
            activity.getString(R.string.quick_view_meta, J.str(item, "condition"), J.str(item, "city"), sellerName)
        view.findViewById<TextView>(R.id.qv_desc).text = J.str(item, "description")

        val images = J.arr(item, "images")
        val image = view.findViewById<ImageView>(R.id.qv_image)
        if (images.isNotEmpty()) {
            // Rychlý náhled je větší než karta — medium jako na webu (QuickView).
            ImageLoader.load(image, ImageLoader.url(client.baseUrl(), id, J.lng(images[0], "id"), ImageVariant.MEDIUM), client)
        } else {
            view.findViewById<View>(R.id.qv_no_image).visibility = View.VISIBLE
            image.setImageDrawable(null)
        }
        val ratingView = view.findViewById<TextView>(R.id.qv_rating)
        SellerInfoCache.rating(client, sellerId) { r ->
            if (r != null && r.count > 0) {
                ratingView.text = "${SellerInfoCache.stars(r.average)} (${r.count}×)"
                ratingView.visibility = View.VISIBLE
            } else ratingView.visibility = View.GONE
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
                btn.layoutParams = LinearLayout.LayoutParams(0, Widgets.dp(activity, 44), weight).apply {
                    if (idx > 0) marginStart = Widgets.dp(activity, 6)
                }
                row.addView(btn)
            }
            actions.addView(row)
        }
        fun favButton(): MaterialButton {
            val b = Widgets.button(activity, if (favState) activity.getString(R.string.in_fav_check) else activity.getString(R.string.add_fav), Widgets.Btn.GRAY)
            b.setOnClickListener {
                Favorites.toggle(
                    activity, client, id, favState,
                    onDone = { now ->
                        favState = now
                        b.text = if (now) activity.getString(R.string.in_fav_check) else activity.getString(R.string.add_fav)
                        onChanged()
                    },
                    onError = { msg -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() },
                )
            }
            return b
        }

        if (canBuy) {
            val buy = Widgets.button(activity, activity.getString(R.string.buy_now), Widgets.Btn.PRIMARY)
            buy.setOnClickListener {
                dialog.dismiss()
                ListingActions.buy(activity, client, item) { onChanged() }
            }
            val fav = favButton()
            addRow(buy to 1f, fav to 1f)
            val contact = Widgets.button(activity, activity.getString(R.string.interested_short), Widgets.Btn.OUTLINE)
            contact.setOnClickListener {
                dialog.dismiss()
                ListingActions.contact(activity, client, item, sendInterest = true)
            }
            val detail = Widgets.button(activity, activity.getString(R.string.open_detail), Widgets.Btn.OUTLINE_GRAY)
            detail.setOnClickListener {
                dialog.dismiss()
                DetailActivity.open(activity, id)
            }
            addRow(contact to 1f, detail to 1f)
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
                addRow(edit to 1f, fav to 1f)
            } else {
                val fav = favButton()
                addRow(fav to 1f)
            }
            val detail = Widgets.button(activity, activity.getString(R.string.open_detail), Widgets.Btn.OUTLINE_GRAY)
            detail.setOnClickListener {
                dialog.dismiss()
                DetailActivity.open(activity, id)
            }
            addRow(detail to 1f)
        }
        dialog.setOnDismissListener { onChanged() }
        dialog.show()
    }
}