package cz.bazar.android.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import cz.bazar.android.R
import cz.bazar.android.api.BazarClient
import cz.bazar.android.util.J
import cz.bazar.android.util.Ui
import cz.bazar.android.util.Validate

/**
 * Přihlášení a registrace.
 */
class AuthActivity : AppCompatActivity() {

    private lateinit var client: BazarClient
    private lateinit var progress: ProgressBar
    private lateinit var submitButtonRef: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_auth)

        client = BazarClient.get(this)

        findViewById<View>(R.id.btn_back).setOnClickListener {
            finish()
        }
        val email = findViewById<EditText>(R.id.email)
        val password = findViewById<EditText>(R.id.password)
        val confirmPassword = findViewById<EditText>(R.id.confirm_password)
        val firstName = findViewById<EditText>(R.id.first_name)
        val lastName = findViewById<EditText>(R.id.last_name)
        val trader = findViewById<CheckBox>(R.id.trader)
        val registerFields = findViewById<LinearLayout>(R.id.register_fields)
        val authMode = findViewById<RadioGroup>(R.id.auth_mode)
        val submit = findViewById<Button>(R.id.btn_submit)
        submitButtonRef = submit
        progress = findViewById(R.id.progress)

        // Přepínání mezi přihlášením a registrací
        authMode.setOnCheckedChangeListener { _, checkedId ->
            val isRegister = checkedId == R.id.tab_register
            registerFields.visibility =
                if (isRegister) View.VISIBLE else View.GONE
            submit.setText(
                if (isRegister) R.string.register
                else R.string.login
            )
        }

        // Odeslání formuláře
        submit.setOnClickListener {
            val emailValue = email.text.toString().trim()
            val passwordValue = password.text.toString()
            val isRegister =
                authMode.checkedRadioButtonId == R.id.tab_register

            // Společná validace
            val commonError = listOf(
                Validate.email(emailValue),
                Validate.password(passwordValue),
            ).firstOrNull { it.isNotEmpty() }

            if (commonError != null) {
                toast(commonError)
                return@setOnClickListener
            }

            if (isRegister) {
                val firstNameValue = firstName.text.toString().trim()
                val lastNameValue = lastName.text.toString().trim()
                val confirmPasswordValue = confirmPassword.text.toString()

                if (confirmPasswordValue != passwordValue) {
                    toast("Hesla se neshodují.")
                    return@setOnClickListener
                }

                if (firstNameValue.isEmpty() || lastNameValue.isEmpty()) {
                    toast("Vyplň jméno i příjmení.")
                    return@setOnClickListener
                }

                val displayName = "$firstNameValue $lastNameValue"

                val nameError = Validate.displayName(displayName)

                if (nameError.isNotEmpty()) {
                    toast(nameError)
                    return@setOnClickListener
                }

                val body = mapOf(
                    "email" to emailValue,
                    "password" to passwordValue,
                    "displayName" to displayName,
                    "sellerType" to if (trader.isChecked) "trader" else "private",
                )

                busy(true)
                client.api().register(body).enqueue(
                    authCallback("Registrace selhala")
                )

            } else {

                val body = mapOf(
                    "email" to emailValue,
                    "password" to passwordValue,
                )

                busy(true)
                client.api().login(body).enqueue(
                    authCallback("Přihlášení selhalo")
                )
            }
        }

        // Předvyplnění emailu, pokud byl předán
        intent.getStringExtra("email")?.let {
            email.setText(it)
        }
    }

    private fun authCallback(fallback: String): Ui<JsonObject> =
        object : Ui<JsonObject>(this, fallback) {

            override fun settle() {
                busy(false)
            }

            override fun ok(body: JsonObject) {
                client.saveAuth(
                    J.lng(body, "id"),
                    J.str(body, "token"),
                    J.str(body, "refreshToken"),
                )
                setResult(RESULT_OK)
                finish()
            }
        }

    private fun busy(value: Boolean) {
        progress.visibility =
            if (value) View.VISIBLE else View.GONE
        if (::submitButtonRef.isInitialized) submitButtonRef.isEnabled = !value
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(
            this,
            message,
            android.widget.Toast.LENGTH_LONG
        ).show()
    }

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(
                Intent(ctx, AuthActivity::class.java)
            )
        }
    }
}