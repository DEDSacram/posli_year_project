package cz.bazar.android.util

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Obsah obrazovky nesmí zalézt pod horní lištu Androidu (hodiny, baterie),
 * spodní navigaci ani pod klávesnici.
 *
 * Od Androidu 15 (targetSdk 35) kreslí systém aplikaci vždy až k okrajům displeje
 * („edge-to-edge“) a o odsazení se musí postarat aplikace sama. Na starších verzích
 * zapneme stejný režim ručně, aby se aplikace chovala všude stejně.
 *
 * Volá se v každé aktivitě hned po `setContentView(...)`.
 */
object SystemBars {

    fun apply(activity: Activity) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { view: View, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            // Otevřená klávesnice nahrazuje spodní lištu — formulář a chat zůstanou nad ní.
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
    }
}