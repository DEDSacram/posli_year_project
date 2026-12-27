package cz.bazar.android.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.Widgets
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/**
 * Když se poloha inzerátu liší od profilu, nabídne její uložení do profilu —
 * obdobа webového `SaveLocationPrompt.tsx` (stejné hlášky a akce).
 */
class SaveLocationPrompt(
    private val activity: AppCompatActivity,
    private val container: LinearLayout,
    private val client: () -> BazarClient,
    private val onSaved: () -> Unit,
) {
    private var profile: JsonObject? = null
    private var pickedCity: String = ""
    private var pickedZip: String = ""
    private var dismissed = false
    private var doneText = ""
    private var errorText = ""
    private var saving = false

    fun setProfile(p: JsonObject?) {
        profile = p
        render()
    }

    fun onPlacePicked(city: String?, zip: String?) {
        pickedCity = city.orEmpty()
        pickedZip = zip.orEmpty()
        if (pickedCity.isBlank() && pickedZip.isBlank()) return
        dismissed = false
        doneText = ""
        errorText = ""
        render()
    }

    fun reset() {
        pickedCity = ""
        pickedZip = ""
        dismissed = false
        doneText = ""
        errorText = ""
        render()
    }

    private fun norm(s: String?): String = s.orEmpty().replace(Regex("\\s"), "").lowercase()

    private fun hasProfile(): Boolean = profile?.let { J.bool(it, "hasProfile") } == true

    private fun render() {
        container.removeAllViews()
        val hasPicked = pickedCity.isNotBlank() || pickedZip.isNotBlank()
        if (!hasPicked || dismissed) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        val dp = { v: Int -> Widgets.dp(activity, v) }
        if (doneText.isNotBlank()) {
            container.setBackgroundResource(R.drawable.bg_box_green_bg)
            val tv = Widgets.tv(activity, doneText, 13f, R.color.green_dark)
            container.setPadding(dp(12), dp(10), dp(12), dp(10))
            container.addView(tv)
            return
        }
        container.setBackgroundResource(R.drawable.bg_box_amber_bg)
        container.setPadding(dp(12), dp(10), dp(12), dp(10))
        val pickedLabel = listOf(pickedCity, pickedZip).filter { it.isNotBlank() }.joinToString(", ")
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val text = if (hasProfile()) {
            "Poloha inzerátu ($pickedLabel) se liší od profilu (${J.str(profile, "city")}, ${J.str(profile, "postalCode")}). Chcete profil aktualizovat?"
        } else {
            "Poloha inzerátu ($pickedLabel) — chcete si ji uložit do profilu pro příští inzeráty?"
        }
        box.addView(Widgets.tv(activity, text, 13f, R.color.text_primary))
        if (hasProfile()) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            val save = Widgets.button(
                activity,
                if (saving) "Ukládám…" else "Ano, změnit polohu v profilu",
                Widgets.Btn.OUTLINE, small = true,
            )
            save.isEnabled = !saving
            save.setOnClickListener { save() }
            val keep = Widgets.button(activity, "Nechat profil beze změny", Widgets.Btn.OUTLINE_GRAY, small = true)
            keep.setOnClickListener {
                dismissed = true
                render()
            }
            row.addView(save, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            })
            row.addView(keep, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(row)
        } else {
            val hint = Widgets.tv(activity, "Nejdřív si vyplňte daňový profil v Můj účet — pak si do něj polohu uložíte jedním klikem.", 12f, R.color.text_muted)
            hint.setPadding(0, dp(6), 0, 0)
            box.addView(hint)
            val link = Widgets.tv(activity, "→ Přejít do Můj účet", 13f, R.color.navy, true)
            link.setPadding(0, dp(6), 0, 0)
            link.setOnClickListener { activity.startActivity(android.content.Intent(activity, AccountActivity::class.java)) }
            box.addView(link)
        }
        if (errorText.isNotBlank()) {
            val err = Widgets.tv(activity, errorText, 12f, R.color.brand)
            err.setPadding(0, dp(4), 0, 0)
            box.addView(err)
        }
        container.addView(box)
    }

    private fun save() {
        saving = true
        errorText = ""
        render()
        client().api().saveLocation(mapOf("city" to pickedCity, "postalCode" to pickedZip.replace(Regex("\\s"), "")))
            .enqueue(object : Callback<JsonObject> {
                override fun onResponse(call: Call<JsonObject>, response: Response<JsonObject>) {
                    activity.runOnUiThread {
                        saving = false
                        if (response.isSuccessful) {
                            val label = listOf(pickedCity, pickedZip).filter { it.isNotBlank() }.joinToString(", ")
                            doneText = "Poloha $label uložena do profilu — příště se předvyplní."
                            render()
                            onSaved()
                        } else {
                            errorText = J.errMsg(response, "Uložení selhalo")
                            render()
                        }
                    }
                }

                override fun onFailure(call: Call<JsonObject>, t: Throwable) {
                    activity.runOnUiThread {
                        saving = false
                        errorText = "Síťová chyba: ${t.message}"
                        render()
                    }
                }
            })
    }
}
