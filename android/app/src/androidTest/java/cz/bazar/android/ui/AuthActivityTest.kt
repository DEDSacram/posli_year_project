package cz.bazar.android.ui

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import org.hamcrest.Matchers.not
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI testy přihlašovací obrazovky. Kontrolují jen to, co se děje před odesláním
 * na server (validace formuláře, přepnutí na registraci), takže nepotřebují běžící backend.
 */
@RunWith(AndroidJUnit4::class)
class AuthActivityTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var scenario: ActivityScenario<AuthActivity>

    @Before
    fun setUp() {
        BazarClient.get(ctx).clearAuth()
        scenario = ActivityScenario.launch(AuthActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    private fun submit() {
        closeSoftKeyboard()
        onView(withId(R.id.btn_submit)).perform(scrollTo(), click())
    }

    private fun assertError(text: String) {
        onView(withId(R.id.error)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(R.id.error)).check(matches(withText(text)))
    }

    @Test
    fun invalidEmail_showsEmailError() {
        onView(withId(R.id.email)).perform(replaceText("jan@"))
        onView(withId(R.id.password)).perform(replaceText("dlouheheslo"))
        submit()

        assertError(ctx.getString(R.string.err_email))
    }

    @Test
    fun shortPassword_showsPasswordError() {
        onView(withId(R.id.email)).perform(replaceText("jan.novak@email.cz"))
        onView(withId(R.id.password)).perform(replaceText("kratke"))
        submit()

        assertError(ctx.getString(R.string.err_password))
    }

    @Test
    fun registerFields_hiddenInLoginAndShownAfterSwitch() {
        onView(withId(R.id.first_name)).check(matches(not(isDisplayed())))

        onView(withId(R.id.footer_switch)).perform(scrollTo(), click())

        onView(withId(R.id.auth_title)).check(matches(withText(R.string.auth_register_title)))
        onView(withId(R.id.first_name)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(R.id.last_name)).perform(scrollTo()).check(matches(isDisplayed()))
    }

    @Test
    fun register_withoutName_showsNameError() {
        onView(withId(R.id.footer_switch)).perform(scrollTo(), click())
        onView(withId(R.id.email)).perform(replaceText("jan.novak@email.cz"))
        onView(withId(R.id.password)).perform(replaceText("dlouheheslo"))
        submit()

        val expected = ctx.getString(R.string.err_field_required, ctx.getString(R.string.field_first_name))
        assertError(expected)
    }

    @Test
    fun rotation_keepsRegisterModeAndTypedEmail() {
        onView(withId(R.id.footer_switch)).perform(scrollTo(), click())
        onView(withId(R.id.email)).perform(replaceText("jan.novak@email.cz"))

        // Simuluje otočení telefonu: aktivita se zničí a vytvoří znovu.
        scenario.recreate()

        onView(withId(R.id.auth_title)).check(matches(withText(R.string.auth_register_title)))
        onView(withId(R.id.first_name)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(R.id.email)).check(matches(withText("jan.novak@email.cz")))
    }
}