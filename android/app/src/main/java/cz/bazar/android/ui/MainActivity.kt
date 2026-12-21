package cz.bazar.android.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.AlertCounts
import cz.bazar.android.util.Alerts

/** Hlavní obrazovka se spodní navigací (domů / hledat / prodat / oblíbené / více). */
class MainActivity : AppCompatActivity() {

    private lateinit var nav: BottomNavigationView
    private var pendingTabId: Int? = null

    /** Poslední známé počty nepřečtených — čte je i [MoreFragment]. */
    var alertCounts: AlertCounts = AlertCounts.NONE
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val pollAlerts = object : Runnable {
        override fun run() {
            refreshAlerts()
            handler.postDelayed(this, ALERTS_POLL_MS)
        }
    }

    private val authLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                pendingTabId?.let { tabId ->
                    nav.selectedItemId = tabId
                }
            }
            pendingTabId = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        nav = findViewById(R.id.bottom_nav)

        findViewById<View>(R.id.brandbar).setOnClickListener {
            nav.selectedItemId = R.id.tab_home
        }

        nav.setOnItemSelectedListener { item ->
            // Oblíbené fungují i hostovi (lokálně); prodej vyžaduje přihlášení.
            val protectedTab = item.itemId == R.id.tab_sell

            if (protectedTab && !BazarClient.get(this).isLoggedIn()) {
                pendingTabId = item.itemId

                authLauncher.launch(
                    Intent(this, AuthActivity::class.java)
                )
                return@setOnItemSelectedListener false
            }

            val fragment: Fragment = when (item.itemId) {
                R.id.tab_search -> SearchFragment()
                R.id.tab_sell -> SellFragment()
                R.id.tab_fav -> FavoritesFragment()
                R.id.tab_more -> MoreFragment()
                else -> FeedFragment()
            }
            supportFragmentManager.beginTransaction()
                .replace(R.id.container, fragment)
                .commit()
            true
        }

        if (savedInstanceState == null) {
            nav.selectedItemId = R.id.tab_home
        }
    }

    override fun onResume() {
        super.onResume()
        // Po návratu z chatu / upozornění / přihlášení hned přepočítat, pak průběžně.
        handler.removeCallbacks(pollAlerts)
        handler.post(pollAlerts)
    }

    override fun onPause() {
        handler.removeCallbacks(pollAlerts)
        super.onPause()
    }

    /** Načte počty nepřečtených a aktualizuje odznak na záložce Více. */
    fun refreshAlerts() {
        Alerts.load(this, BazarClient.get(this)) { counts -> showAlerts(counts) }
    }

    private fun showAlerts(counts: AlertCounts) {
        alertCounts = counts
        if (counts.total > 0) {
            nav.getOrCreateBadge(R.id.tab_more).apply {
                number = counts.total
                isVisible = true
            }
        } else {
            nav.removeBadge(R.id.tab_more)
        }
        (supportFragmentManager.findFragmentById(R.id.container) as? MoreFragment)?.showAlerts(counts)
    }

    companion object {
        private const val ALERTS_POLL_MS = 20_000L
    }
}