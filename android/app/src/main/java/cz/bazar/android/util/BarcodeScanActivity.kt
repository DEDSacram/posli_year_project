package cz.bazar.android.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/**
 * Jednoduchá aktivita pro zadání/sken čárového kódu (EAN/UPC/ISBN).
 * Pokud máte v Gradle `com.google.mlkit:barcode-scanning` + CameraX,
 * můžete sem připojit `BarcodeScanning.getClient()` a zavolat `finishWithCode(rawValue)`.
 */
class BarcodeScanActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val input = EditText(this).apply {
            hint = "EAN / UPC / ISBN kód"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val confirm = Button(this).apply {
            text = "Použít kód"
            setOnClickListener {
                val code = input.text.toString().trim()
                if (code.isNotEmpty()) finishWithCode(code)
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(input)
            addView(confirm)
        }
        setContentView(box)
    }

    private fun finishWithCode(code: String) {
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_BARCODE, code))
        finish()
    }

    companion object {
        const val EXTRA_BARCODE = "barcode"
    }
}