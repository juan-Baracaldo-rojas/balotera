package com.bingo.balotera

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.*
import android.os.*
import io.ktor.server.application.*
import io.ktor.server.cio.CIO
import io.ktor.server.engine.*
import io.ktor.server.plugins.origin
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.time.Duration

class TableService : Service() {
    private var server: ApplicationEngine? = null
    private val failures = HashMap<String, Pair<Int, Long>>() // ip -> intentos, bloqueado hasta
    private val nsdListener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(i: NsdServiceInfo) {}
        override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
        override fun onServiceUnregistered(i: NsdServiceInfo) {}
        override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
    }
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("mesa", "Mesa abierta", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "mesa").setContentTitle("Balotera: mesa abierta")
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)

        server = embeddedServer(CIO, port = Game.PORT, host = "0.0.0.0") {
            install(WebSockets) { pingPeriod = Duration.ofSeconds(5); timeout = Duration.ofSeconds(10) }
            routing { webSocket("/bingo") { client(this, call.request.origin.remoteHost) } }
        }.start(wait = false)

        // El anuncio lleva nombre y cupos, nunca el código
        val info = NsdServiceInfo().apply {
            serviceName = "Mesa Bingo"; serviceType = "_bingo._tcp"; port = Game.PORT
            setAttribute("cupos", Game.MAX.toString())
        }
        getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener)
    }

    private suspend fun client(ws: DefaultWebSocketServerSession, ip: String) {
        val out = Channel<String>(Channel.UNLIMITED)
        val writer = ws.launch { for (m in out) ws.send(Frame.Text(m)); ws.close() }
        var player: Player? = null
        try {
            for (f in ws.incoming) {
                if (f !is Frame.Text) continue
                val j = runCatching { JSONObject(f.readText()) }.getOrNull() ?: continue
                withContext(Dispatchers.Main) {
                    fun reject(why: String) { out.trySend(Game.msg("rechazado").put("motivo", why).toString()); out.close() }
                    val p = player
                    when (j.optString("tipo")) {
                        "unirse" -> {
                            val now = SystemClock.elapsedRealtime()
                            val (tries, until) = failures[ip] ?: (0 to 0L)
                            val id = j.optString("dispositivo")
                            if (now < until) reject("Demasiados intentos. Espera 1 minuto")
                            else if (id.isBlank()) reject("Falta el identificador")
                            else {
                                val (joined, why) = Game.join(id, j.optString("nombre", "Jugador").take(20), j.optString("codigo"), out)
                                player = joined
                                if (joined != null) failures.remove(ip) else {
                                    if (why == "Código incorrecto")
                                        failures[ip] = if (tries + 1 >= 5) 0 to now + 60_000 else tries + 1 to 0L
                                    reject(why)
                                }
                            }
                        }
                        "elegir_tarjetas" -> if (p?.out === out) Game.chooseCards(p, j.optInt("cantidad", 2))
                        "bingo" -> j.optJSONArray("carton")?.let { a ->
                            if (p?.out === out) Game.claim(p, List(a.length()) { a.optInt(it) }) }
                    }
                    Unit
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { player?.let { Game.disconnected(it, out) } }
            out.close(); writer.cancel()
        }
    }

    override fun onDestroy() {
        runCatching { getSystemService(NsdManager::class.java).unregisterService(nsdListener) }
        val s = server
        Thread { s?.stop(500, 1000) }.start() // deja salir el aviso mesa_cerrada
        super.onDestroy()
    }
}
