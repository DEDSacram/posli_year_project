package cz.bazar.android.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.AlertCounts
import cz.bazar.android.util.Alerts
import cz.bazar.android.util.Favorites
import cz.bazar.android.util.Realtime
import cz.bazar.android.util.SystemBars

/**
 * Hlavní obrazovka se spodní navigací podle webu: Domů (feed + hledání),
 * Prodat, Oblíbené a Více (profilový hub s upozorněními a účtem).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var nav: BottomNavigationView
    private var pendingTabId: Int? = null
    private var pendingCopyId: Long? = null
    private var alertCounts: AlertCounts = AlertCounts.NONE

    private val handler = Handler(Looper.getMainLooper())
    private val pollAlerts = object : Runnable {
        override fun run() {
            refreshAlerts()
            handler.postDelayed(this, ALERTS_POLL_MS)
        }
    }

    private val favReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshFavoritesBadge()
        }
    }

    private val realtimeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshAlerts()
            (supportFragmentManager.findFragmentById(R.id.container) as? MoreFragment)
                ?.refreshFromRealtime()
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
            refreshAlerts()
            refreshFavoritesBadge()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        SystemBars.apply(this)

        nav = findViewById(R.id.bottom_nav)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        nav.itemIconTintList = ColorStateList(
            states,
            intArrayOf(ContextCompat.getColor(this, R.color.navy), ContextCompat.getColor(this, R.color.text_muted)),
        )
        nav.itemTextColor = ColorStateList(
            states,
            intArrayOf(ContextCompat.getColor(this, R.color.navy), ContextCompat.getColor(this, R.color.text_muted)),
        )
        nav.itemActiveIndicatorColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.navy_soft))
        nav.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.white))
        nav.elevation = 0f

        if (savedInstanceState == null) {
            pendingCopyId = intent.getLongExtra(SellFragment.EXTRA_COPY_ID, -1L).takeIf { it > 0L }
        } else {
            // Kopie z odkazu se nečte znovu z intentu (formulář ji už mohl dostat);
            // platí jen ta, která ještě čekala (např. na přihlášení).
            pendingCopyId = savedInstanceState.getLong(STATE_PENDING_COPY, -1L).takeIf { it > 0L }
            pendingTabId = savedInstanceState.getInt(STATE_PENDING_TAB, 0).takeIf { it != 0 }
        }
        val requestedTab = intent.getIntExtra(EXTRA_TAB, 0).takeIf { it != 0 }

        findViewById<View>(R.id.brandbar).setOnClickListener {
            nav.selectedItemId = R.id.tab_home
        }

        nav.setOnItemSelectedListener { item ->
            // Prodej vyžaduje přihlášení; oblíbené fungují i hostovi (lokálně).
            val protectedTab = item.itemId == R.id.tab_sell
            if (protectedTab && !BazarClient.get(this).isLoggedIn()) {
                pendingTabId = item.itemId
                authLauncher.launch(Intent(this, AuthActivity::class.java))
                return@setOnItemSelectedListener false
            }
            openTab(item.itemId)
            true
        }

        if (savedInstanceState == null) {
            val start = when {
                pendingCopyId != null -> R.id.tab_sell
                requestedTab == R.id.tab_home || requestedTab == R.id.tab_sell ||
                        requestedTab == R.id.tab_fav || requestedTab == R.id.tab_more -> requestedTab
                else -> R.id.tab_home
            }
            if (start == R.id.tab_sell && !BazarClient.get(this).isLoggedIn()) {
                pendingTabId = R.id.tab_sell
                authLauncher.launch(Intent(this, AuthActivity::class.java))
                nav.selectedItemId = R.id.tab_home
            } else {
                nav.selectedItemId = start
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Záložka, na kterou se má přepnout po přihlášení (přihlášení mohlo
        // proběhnout, zatímco se tato obrazovka otáčela na pozadí).
        pendingTabId?.let { outState.putInt(STATE_PENDING_TAB, it) }
        pendingCopyId?.let { outState.putLong(STATE_PENDING_COPY, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val copyId = intent.getLongExtra(SellFragment.EXTRA_COPY_ID, -1L)
        if (copyId > 0L) {
            pendingCopyId = copyId
            selectTab(R.id.tab_sell)
            return
        }
        val requested = intent.getIntExtra(EXTRA_TAB, 0)
        if (requested != 0) selectTab(requested)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            favReceiver,
            IntentFilter(Favorites.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            realtimeReceiver,
            IntentFilter(Realtime.ACTION_EVENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStop() {
        try {
            unregisterReceiver(favReceiver)
        } catch (_: Exception) {
            // nebyl zaregistrován
        }
        try {
            unregisterReceiver(realtimeReceiver)
        } catch (_: Exception) {
            // nebyl zaregistrován
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(pollAlerts)
        handler.post(pollAlerts)
        refreshFavoritesBadge()
        Realtime.connect(this)
    }

    override fun onPause() {
        handler.removeCallbacks(pollAlerts)
        super.onPause()
    }

    private fun openTab(tabId: Int) {
        val fragment: Fragment = when (tabId) {
            R.id.tab_sell -> {
                val copyId = pendingCopyId
                pendingCopyId = null
                // Odkaz na kopii je spotřebovaný — jinak by ho formulář (čte i intent)
                // po otočení telefonu nebo dalším otevření záložky načetl znovu.
                intent.removeExtra(SellFragment.EXTRA_COPY_ID)
                if (copyId != null && copyId > 0L) SellFragment.newCopyInstance(copyId) else SellFragment()
            }
            R.id.tab_fav -> FavoritesFragment()
            R.id.tab_more -> MoreFragment()
            else -> HomeFragment()
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.container, fragment)
            .commit()
    }

    /** Přepne spodní záložku (např. z prázdného stavu Oblíbených nebo účtu). */
    fun selectTab(tabId: Int) {
        if (tabId == R.id.tab_sell && !BazarClient.get(this).isLoggedIn()) {
            pendingTabId = tabId
            authLauncher.launch(Intent(this, AuthActivity::class.java))
            return
        }
        if (nav.selectedItemId == tabId) openTab(tabId) else nav.selectedItemId = tabId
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
                backgroundColor = ContextCompat.getColor(this@MainActivity, R.color.brand)
            }
        } else {
            nav.removeBadge(R.id.tab_more)
        }
        (supportFragmentManager.findFragmentById(R.id.container) as? MoreFragment)?.showAlerts(counts)
    }

    private fun refreshFavoritesBadge() {
        val client = BazarClient.get(this)
        Favorites.loadIds(this, client) { ids ->
            if (isFinishing || isDestroyed) return@loadIds
            if (ids.isNotEmpty()) {
                nav.getOrCreateBadge(R.id.tab_fav).apply {
                    number = ids.size
                    isVisible = true
                    backgroundColor = ContextCompat.getColor(this@MainActivity, R.color.brand)
                }
            } else {
                nav.removeBadge(R.id.tab_fav)
            }
        }
    }

    companion object {
        private const val ALERTS_POLL_MS = 20_000L
        private const val STATE_PENDING_TAB = "main_pending_tab"
        private const val STATE_PENDING_COPY = "main_pending_copy"
        const val EXTRA_TAB = "tab_id"

        /** Otevře hlavní obrazovku na zvolené záložce (např. z účtu / obchodů). */
        fun openTab(context: Context, tabId: Int) {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_TAB, tabId)
            context.startActivity(intent)
        }

        fun openHome(context: Context) = openTab(context, R.id.tab_home)

        /** Otevře Prodat s předvyplněnou kopií existujícího inzerátu (`?copy=id` na webu). */
        fun openSellCopy(context: Context, listingId: Long) {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(SellFragment.EXTRA_COPY_ID, listingId)
            context.startActivity(intent)
        }
    }
}