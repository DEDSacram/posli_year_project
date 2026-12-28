package cz.bazar.android.ui

import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import cz.bazar.android.R
import cz.bazar.android.util.Files
import cz.bazar.android.util.ImageCompressor
import cz.bazar.android.util.ImageLoader
import cz.bazar.android.util.Photos
import cz.bazar.android.util.Widgets

/**
 * Výběr nových fotek před publikací / uložením úprav — náhledy, hlavní fotka,
 * mazání a změna pořadí (← →) jako webový `ImagePicker.tsx`. Fotky se předávají
 * hostiteli; nahrávají se až při publikaci / uložení.
 */
class PhotoStrip(
    private val activity: AppCompatActivity,
    private val root: View,
    private val existingCount: () -> Int = { 0 },
    private val onPickClick: () -> Unit,
    private val onChanged: () -> Unit = {},
) {
    private val title: TextView = root.findViewById(R.id.photos_title)
    private val row: LinearLayout = root.findViewById(R.id.photos_row)
    private val items = ArrayList<Uri>()

    init {
        render()
    }

    fun uris(): List<Uri> = items.toList()

    /**
     * Obnoví vybrané fotky po znovuvytvoření obrazovky (otočení telefonu) — bez
     * opakované kontroly a hlášek, fotky už jednou kontrolou prošly.
     */
    fun restoreUris(uris: List<Uri>) {
        items.clear()
        items.addAll(uris.take(Photos.MAX_PHOTOS))
        render()
        onChanged()
    }

    fun clear() {
        items.clear()
        render()
        onChanged()
    }

    fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val errors = ArrayList<String>()
        for (uri in uris) {
            if (existingCount() + items.size >= Photos.MAX_PHOTOS) {
                errors.add(activity.resources.getQuantityString(R.plurals.photos_max, Photos.MAX_PHOTOS, Photos.MAX_PHOTOS))
                break
            }
            val rawMime = activity.contentResolver.getType(uri).orEmpty().lowercase()
            val name = displayName(uri) ?: "fotka"
            val mime = if (rawMime in ALLOWED) rawMime else sniffImage(uri)
            if (mime !in ALLOWED) {
                errors.add(activity.getString(R.string.photo_bad_type, name))
                continue
            }
            val size = Files.uriSize(activity.contentResolver, uri) ?: 0L
            if (size > ImageCompressor.MAX_INPUT_BYTES) {
                errors.add(activity.getString(R.string.photo_too_big_named, name))
                continue
            }
            items.add(uri)
        }
        if (errors.isNotEmpty()) {
            Toast.makeText(activity, errors.joinToString("\n"), Toast.LENGTH_LONG).show()
        }
        render()
        onChanged()
    }

    private fun displayName(uri: Uri): String? = try {
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun render() {
        val dp = { v: Int -> Widgets.dp(activity, v) }
        title.text = if (items.isEmpty()) activity.getString(R.string.photos_title) else activity.getString(R.string.photos_strip_title, items.size, Photos.MAX_PHOTOS)
        row.removeAllViews()

        items.forEachIndexed { index, uri ->
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(82), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            }

            val preview = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(82), dp(82))
                background = ContextCompat.getDrawable(
                    activity,
                    if (index == 0) R.drawable.bg_thumb_selected else R.drawable.bg_thumb_normal,
                )
                clipToOutline = true
            }
            val image = cz.bazar.android.util.AspectImageView(activity).apply {
                aspectRatio = 1f
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = activity.getString(R.string.photo_n, index + 1)
            }
            ImageLoader.loadLocal(activity, image, uri)
            preview.addView(image)

            if (index == 0) {
                preview.addView(TextView(activity).apply {
                    text = activity.getString(R.string.photo_main)
                    textSize = 8.5f
                    setTextColor(ContextCompat.getColor(activity, R.color.white))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_chip_brand)
                    setPadding(dp(4), dp(1), dp(4), dp(1))
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START,
                    ).apply { setMargins(dp(4), dp(4), 0, 0) }
                })
            }
            preview.addView(TextView(activity).apply {
                text = "✕"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(activity, R.color.white))
                background = ContextCompat.getDrawable(activity, R.drawable.bg_circle_dark)
                layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(3), dp(3), 0)
                }
                contentDescription = activity.getString(R.string.photo_remove_n, index + 1)
                setOnClickListener {
                    items.removeAt(index)
                    render()
                    onChanged()
                }
            })
            box.addView(preview)

            val arrows = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(dp(82), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(3)
                }
            }
            val left = arrowButton("←", index > 0) {
                if (index > 0) {
                    val moved = items.removeAt(index)
                    items.add(index - 1, moved)
                    render()
                    onChanged()
                }
            }
            val right = arrowButton("→", index < items.size - 1) {
                if (index < items.size - 1) {
                    val moved = items.removeAt(index)
                    items.add(index + 1, moved)
                    render()
                    onChanged()
                }
            }
            arrows.addView(left, LinearLayout.LayoutParams(0, dp(24), 1f).apply { marginEnd = dp(2) })
            arrows.addView(right, LinearLayout.LayoutParams(0, dp(24), 1f))
            box.addView(arrows)
            row.addView(box)
        }

        if (existingCount() + items.size < Photos.MAX_PHOTOS) {
            val add = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(82), dp(82 + 3 + 24)).apply { marginEnd = dp(0) }
            }
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = ContextCompat.getDrawable(activity, R.drawable.bg_add_photo)
                layoutParams = LinearLayout.LayoutParams(dp(82), dp(82))
                isClickable = true
                setOnClickListener { onPickClick() }
            }
            tile.addView(TextView(activity).apply {
                text = "+"
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            })
            tile.addView(TextView(activity).apply {
                text = activity.getString(R.string.photos_add)
                textSize = 10.5f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            })
            add.addView(tile)
            row.addView(add)
        }
    }

    private fun arrowButton(label: String, enabled: Boolean, onClick: () -> Unit): TextView =
        TextView(activity).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(activity, R.drawable.bg_input)
            setTextColor(ContextCompat.getColor(activity, if (enabled) R.color.navy else R.color.text_light))
            alpha = if (enabled) 1f else 0.4f
            isEnabled = enabled
            isClickable = enabled
            setOnClickListener { onClick() }
        }

    private fun sniffImage(uri: Uri): String {
        return try {
            val head = ByteArray(12)
            val n = activity.contentResolver.openInputStream(uri)?.use { it.read(head) } ?: 0
            if (n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) return "image/jpeg"
            if (n >= 4 && head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte() &&
                head[2] == 'N'.code.toByte() && head[3] == 'G'.code.toByte()) return "image/png"
            if (n >= 12 && head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() &&
                head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte() &&
                head[8] == 'W'.code.toByte() && head[9] == 'E'.code.toByte() &&
                head[10] == 'B'.code.toByte() && head[11] == 'P'.code.toByte()) return "image/webp"
            ""
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private val ALLOWED = setOf("image/jpeg", "image/png", "image/webp")
    }
}