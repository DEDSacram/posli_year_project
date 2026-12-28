package cz.bazar.android.ui

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.GuestFavorites
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.not
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI testy hlavní obrazovky pro nepřihlášeného uživatele (host):
 * spodní navigace, skryté položky v menu Více a vynucení přihlášení u Prodat.
 * Backend nemusí běžet — kontroluje se jen to, co aplikace ukáže sama.
 */
@RunWith(AndroidJUnit4::class)
class MainNavigationTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        BazarClient.get(ctx).clearAuth()
        GuestFavorites.clear(ctx)
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun startsOnHomeWithSearchField() {
        onView(withId(R.id.q)).check(matches(isDisplayed()))
    }

    @Test
    fun bottomNavigation_switchesBetweenTabs() {
        onView(withId(R.id.tab_fav)).perform(click())
        onView(allOf(withId(R.id.title), isDescendantOfA(withId(R.id.container))))
            .check(matches(isDisplayed()))

        onView(withId(R.id.tab_more)).perform(click())
        onView(withId(R.id.guest_card)).check(matches(isDisplayed()))

        onView(withId(R.id.tab_home)).perform(click())
        onView(withId(R.id.q)).check(matches(isDisplayed()))
    }

    @Test
    fun moreTab_guestSeesLoginButNotAccountOrAdmin() {
        onView(withId(R.id.tab_more)).perform(click())

        onView(withId(R.id.btn_login)).check(matches(isDisplayed()))
        onView(withId(R.id.btn_account)).check(matches(not(isDisplayed())))
        onView(withId(R.id.btn_admin)).check(matches(not(isDisplayed())))
    }

    @Test
    fun sellTab_asGuest_opensLogin() {
        onView(withId(R.id.tab_sell)).perform(click())

        // Prodat je chráněná záložka — místo formuláře se otevře přihlášení.
        onView(withId(R.id.auth_title)).check(matches(isDisplayed()))
    }

    @Test
    fun home_invalidZip_showsErrorWithoutSearching() {
        onView(withId(R.id.zip)).perform(scrollTo(), replaceText("abc"))
        closeSoftKeyboard()
        onView(withId(R.id.btn_geo)).perform(scrollTo(), click())

        onView(withId(R.id.geo_error)).check(matches(isDisplayed()))
        onView(withId(R.id.geo_error)).check(matches(withText(R.string.location_zip_invalid)))
    }

    @Test
    fun favorites_guestWithoutSaved_showsEmptyState() {
        onView(withId(R.id.tab_fav)).perform(click())

        onView(withId(R.id.empty_box)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(R.id.btn_browse)).check(matches(isDisplayed()))
    }

    @Test
    fun favorites_browseButton_returnsHome() {
        onView(withId(R.id.tab_fav)).perform(click())
        onView(withId(R.id.btn_browse)).perform(scrollTo(), click())

        onView(withId(R.id.q)).check(matches(isDisplayed()))
    }

    @Test
    fun moreTab_loginButton_opensLoginForm() {
        onView(withId(R.id.tab_more)).perform(click())
        onView(withId(R.id.btn_login)).perform(scrollTo(), click())

        onView(withId(R.id.auth_title)).check(matches(withText(R.string.auth_login_title)))
        onView(withId(R.id.first_name)).check(matches(not(isDisplayed())))
    }

    @Test
    fun moreTab_registerButton_opensRegistrationForm() {
        onView(withId(R.id.tab_more)).perform(click())
        onView(withId(R.id.btn_register)).perform(scrollTo(), click())

        onView(withId(R.id.auth_title)).check(matches(withText(R.string.auth_register_title)))
        onView(withId(R.id.first_name)).perform(scrollTo()).check(matches(isDisplayed()))
    }
}