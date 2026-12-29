package cz.bazar.android.util

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import cz.bazar.android.api.BazarClient
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * WebSocket pro živé zprávy a upozornění — obdoba webového `/ws` (autentizace
 * první zprávou `{type:"auth", token}`). Když spojení vypadne, zkouší se
 * znovu připojit; polling v obrazovkách zůstává jako záložní.
 */
object Realtime {
    const val ACTION_EVENT = "cz.bazar.android.REALTIME_EVENT"
    const val EXTRA_TYPE = "type"

    private val client = OkHttpClient()
    private val handler = Handler(Looper.getMainLooper())
    private var socket: WebSocket? = null
    private var appContext: Context? = null
    private var active = false
    private var currentToken: String? = null
    private var reconnect: Runnable? = null

    @Synchronized
    fun connect(context: Context) {
        val app = context.applicationContext
        val bazar = BazarClient.get(app)
        val token = bazar.token()
        if (!bazar.isLoggedIn() || token.isNullOrBlank()) {
            disconnect()
            return
        }
        if (active && currentToken == token && socket != null) return
        disconnectInternal()
        appContext = app
        currentToken = token
        active = true
        open(bazar, token)
    }

    private fun open(bazar: BazarClient, token: String) {
        if (!active) return
        val base = bazar.baseUrl().trimEnd('/')
        val wsUrl = (if (base.startsWith("https://")) "wss://" else "ws://") +
            base.removePrefix("https://").removePrefix("http://") + "/ws"
        val request = Request.Builder().url(wsUrl).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!active) {
                    webSocket.close(1000, null)
                    return
                }
                val auth = JsonObject().apply {
                    addProperty("type", "auth")
                    addProperty("token", token)
                }
                webSocket.send(auth.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val type = try {
                    val json = JsonParser.parseString(text)
                    if (json.isJsonObject) J.str(json.asJsonObject, "type") else ""
                } catch (_: Exception) {
                    ""
                }
                if (type.isEmpty() || type == "pong" || type == "auth_error") return
                appContext?.let { ctx ->
                    ctx.sendBroadcast(Intent(ACTION_EVENT).setPackage(ctx.packageName).putExtra(EXTRA_TYPE, type))
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) socket = null
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket === webSocket) socket = null
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!active) return
        reconnect?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            if (!active) return@Runnable
            val ctx = appContext ?: return@Runnable
            val bazar = BazarClient.get(ctx)
            val token = bazar.token()
            if (!bazar.isLoggedIn() || token.isNullOrBlank()) {
                disconnectInternal()
                return@Runnable
            }
            currentToken = token
            open(bazar, token)
        }
        reconnect = runnable
        handler.postDelayed(runnable, 5_000L)
    }

    @Synchronized
    fun disconnect() {
        active = false
        disconnectInternal()
    }

    private fun disconnectInternal() {
        reconnect?.let { handler.removeCallbacks(it) }
        reconnect = null
        currentToken = null
        val ws = socket
        socket = null
        try {
            ws?.close(1000, "disconnect")
        } catch (_: Exception) {
            // už zavřeno
        }
    }
}
