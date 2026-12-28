package cz.bazar.android.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.SystemBars
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate

/** Přihlášení a registrace — stejná pole a validace jako web (`Auth.tsx`). */
class AuthActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private lateinit var progress: ProgressBar
    private lateinit var submit: MaterialButton
    private lateinit var authMode: MaterialButtonToggleGroup
    private lateinit var registerFields: LinearLayout
    private lateinit var passwordHint: TextView
    private lateinit var authTitle: TextView
    private lateinit var errorView: TextView
    private lateinit var footerSwitch: TextView
    private var tabLogin: MaterialButton? = null
    private var tabRegister: MaterialButton? = null
    private lateinit var email: EditText
    private lateinit var password: EditText
    private lateinit var firstName: EditText
    private lateinit var lastName: EditText
    private lateinit var sellerType: Spinner
    private var registerMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_auth)
        SystemBars.apply(this)
        client = BazarClient.get(this)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }

        email = findViewById(R.id.email)
        password = findViewById(R.id.password)
        firstName = findViewById(R.id.first_name)
        lastName = findViewById(R.id.last_name)
        sellerType = findViewById(R.id.seller_type)
        registerFields = findViewById(R.id.register_fields)
        passwordHint = findViewById(R.id.password_hint)
        authMode = findViewById(R.id.auth_mode)
        authTitle = findViewById(R.id.auth_title)
        errorView = findViewById(R.id.error)
        footerSwitch = findViewById(R.id.footer_switch)
        tabLogin = findViewById(R.id.tab_login)
        tabRegister = findViewById(R.id.tab_register)
        submit = findViewById(R.id.btn_submit)
        progress = findViewById(R.id.progress)

        sellerType.adapter = cz.bazar.android.util.Widgets.spinnerAdapter(
            this,
            listOf(getString(R.string.seller_type_private), getString(R.string.seller_type_trader_long)),
        )

        authMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) setMode(checkedId == R.id.tab_register)
        }
        footerSwitch.setOnClickListener {
            val target = if (registerMode) R.id.tab_login else R.id.tab_register
            authMode.check(target)
        }
        submit.setOnClickListener { submitForm() }

        // Po otočení telefonu zůstat v režimu, který měl uživatel otevřený.
        val startRegister = if (savedInstanceState?.containsKey(STATE_REGISTER) == true) {
            savedInstanceState.getBoolean(STATE_REGISTER)
        } else {
            intent.getBooleanExtra(EXTRA_REGISTER, false)
        }
        authMode.check(if (startRegister) R.id.tab_register else R.id.tab_login)
        setMode(startRegister)
        // E-mail z odkazu jen poprvé — po otočení platí to, co uživatel napsal.
        if (savedInstanceState == null) intent.getStringExtra("email")?.let { email.setText(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_REGISTER, registerMode)
    }

    private fun setMode(register: Boolean) {
        registerMode = register
        registerFields.visibility = if (register) View.VISIBLE else View.GONE
        passwordHint.visibility = if (register) View.VISIBLE else View.GONE
        authTitle.text = if (register) getString(R.string.auth_register_title) else getString(R.string.auth_login_title)
        submit.setText(if (register) R.string.register else R.string.login)
        footerSwitch.text = if (register) getString(R.string.auth_switch_to_login) else getString(R.string.auth_switch_to_register)
        errorView.visibility = View.GONE
        paintTabs()
    }

    private fun paintTabs() {
        val selectedColor = android.content.res.ColorStateList.valueOf(
            androidx.core.content.ContextCompat.getColor(this, R.color.navy),
        )
        val unselectedColor = android.content.res.ColorStateList.valueOf(
            androidx.core.content.ContextCompat.getColor(this, R.color.white),
        )
        val white = android.content.res.ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(this, R.color.white))
        val navy = android.content.res.ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(this, R.color.navy))
        tabLogin?.let {
            it.backgroundTintList = if (registerMode) unselectedColor else selectedColor
            it.setTextColor(if (registerMode) navy else white)
        }
        tabRegister?.let {
            it.backgroundTintList = if (registerMode) selectedColor else unselectedColor
            it.setTextColor(if (registerMode) white else navy)
        }
    }

    private fun submitForm() {
        errorView.visibility = View.GONE
        val emailValue = email.text.toString().trim()
        val passwordValue = password.text.toString()
        val commonError = Validate.email(emailValue) ?: Validate.password(passwordValue)
        if (commonError != null) {
            showError(commonError.text(this))
            return
        }
        if (registerMode) {
            val first = firstName.text.toString().trim()
            val last = lastName.text.toString().trim()
            val nameError = Validate.personName(R.string.field_first_name, first)
                ?: Validate.personName(R.string.field_last_name, last)
            if (nameError != null) {
                showError(nameError.text(this))
                return
            }
            val displayName = "$first $last"
            val seller = if (sellerType.selectedItemPosition == 1) "trader" else "private"
            val body = mapOf(
                "email" to emailValue,
                "password" to passwordValue,
                "displayName" to displayName,
                "sellerType" to seller,
            )
            busy(true, getString(R.string.registering))
            client.api().register(body).enqueue(authCallback(getString(R.string.error_register), getString(R.string.registering)))
        } else {
            val body = mapOf("email" to emailValue, "password" to passwordValue)
            busy(true, getString(R.string.logging_in))
            client.api().login(body).enqueue(authCallback(getString(R.string.error_login), getString(R.string.logging_in)))
        }
    }

    private fun showError(message: String) {
        errorView.text = message
        errorView.visibility = View.VISIBLE
    }

    private fun authCallback(fallback: String, busyLabel: String): Ui<JsonObject> =
        object : Ui<JsonObject>(this, fallback) {
            override fun settle() = busy(false, busyLabel)

            override fun ok(body: JsonObject) {
                client.saveAuth(
                    J.lng(body, "id"),
                    J.str(body, "token"),
                    J.str(body, "refreshToken"),
                )
                setResult(RESULT_OK)
                finish()
            }

            override fun httpError(response: retrofit2.Response<JsonObject>) {
                busy(false, busyLabel)
                val msg = J.errMsg(response, fallback)
                errorView.text = msg
                errorView.visibility = View.VISIBLE
            }
        }

    private fun busy(value: Boolean, label: String) {
        progress.visibility = if (value) View.VISIBLE else View.GONE
        submit.isEnabled = !value
        submit.text = if (value) label else getString(if (registerMode) R.string.register else R.string.login)
    }

    companion object {
        const val EXTRA_REGISTER = "register"
        private const val STATE_REGISTER = "auth_register_mode"

        fun open(ctx: Context, register: Boolean = false) {
            ctx.startActivity(
                Intent(ctx, AuthActivity::class.java).putExtra(EXTRA_REGISTER, register),
            )
        }
    }
}