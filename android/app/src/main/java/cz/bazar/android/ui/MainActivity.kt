package cz.bazar.android.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient

/** Hlavní obrazovka se spodní navigací (domů / hledat / prodat / oblíbené / více). */
class MainActivity : AppCompatActivity() {

    private lateinit var nav: BottomNavigationView
    private var pendingTabId: Int? = null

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

        val client = BazarClient.get(this)

        findViewById<View>(R.id.brandbar).setOnClickListener {
            nav.selectedItemId = R.id.tab_home
        }

        nav.setOnItemSelectedListener { item ->
            // Oblíbené fungují i hostovi (lokálně); prodej vyžaduje přihlášení.
            val protectedTab = item.itemId == R.id.tab_sell

            if (protectedTab && !client.isLoggedIn()) {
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
}