package com.bingo.balotera

import android.content.Intent
import android.os.*
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.net.NetworkInterface

val Night = Color(0xFF14163A); val Gold = Color(0xFFFFC93C); val Coral = Color(0xFFFF5D73)
fun colorOf(n: Int) = listOf(Color(0xFF2F80ED), Coral, Color(0xFF8E5BD9), Color(0xFF1E9E6A), Color(0xFFE07B00))[(n - 1) / 15]

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) perms += "android.permission.POST_NOTIFICATIONS"
        if (Build.VERSION.SDK_INT >= 37) perms += "android.permission.ACCESS_LOCAL_NETWORK"
        if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 1)
        startForegroundService(Intent(this, TableService::class.java))
        setContent {
            MaterialTheme(darkColorScheme(primary = Gold, onPrimary = Night, background = Night, surface = Night,
                onBackground = Color.White, onSurface = Color.White)) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }

    @Composable fun Screen() {
        Game.rev // se redibuja con cada cambio
        Content()
        LaunchedEffect(Game.running) {
            if (Game.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private var tab by mutableIntStateOf(0)
    private var confirm by mutableStateOf<Pair<String, () -> Unit>?>(null)

    @Composable fun Content() {
        Game.rev
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScrollableTabRow(tab, edgePadding = 0.dp) {
                listOf("Sala", "Premio", "Sorteo", "Tablero", "Jugadores").forEachIndexed { i, t ->
                    Tab(tab == i, { tab = i }, text = { Text(t) }) }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (Game.winners.isNotEmpty()) WinnerView() else when (tab) {
                    0 -> Lobby(); 1 -> PrizeView(); 2 -> Draw(); 3 -> Board(); else -> Players()
                }
            }
        }
        confirm?.let { (text, action) ->
            AlertDialog({ confirm = null }, title = { Text(text) },
                confirmButton = { TextButton({ confirm = null; action() }) { Text("Sí") } },
                dismissButton = { TextButton({ confirm = null }) { Text("No") } })
        }
    }

    @Composable fun Big(text: String, enabled: Boolean = true, onClick: () -> Unit) =
        Button(onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled) { Text(text, fontSize = 20.sp) }

    @Composable fun Lobby() {
        Game.rev
        val ips = remember { runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filter { it.address.size == 4 }.map { "${it.hostAddress}:${Game.PORT}" } }
            .getOrDefault(emptyList()) }
        Text("Mesa Bingo", fontSize = 24.sp)
        Text(Game.code.chunked(3).joinToString(" "), color = Gold, fontSize = 64.sp, fontWeight = FontWeight.Black)
        Text(if (ips.isEmpty()) "Sin red: activa la zona Wi-Fi o conéctate a un router"
             else "Conexión manual:\n" + ips.joinToString("\n"))
        Text("Jugadores: ${Game.players.size} / ${Game.MAX}", fontSize = 20.sp)
        Game.players.values.forEach { Text(it.name) }
        Big("Iniciar ronda", !Game.running && Game.players.values.any { it.cards.isNotEmpty() }) { Game.start(); tab = 2 }
        OutlinedButton({ confirm = "¿Cambiar el código?" to Game::changeCode }, enabled = !Game.running) { Text("Cambiar código") }
        TextButton({ confirm = "¿Cerrar la mesa? Se borran los datos" to {
            Game.closeTable(); stopService(Intent(this, TableService::class.java)); finish() } }) { Text("Cerrar mesa", color = Coral) }
    }

    @Composable fun Grid(cells: Set<Int>, size: Dp) = Column {
        repeat(5) { r -> Row { repeat(5) { c ->
            Box(Modifier.size(size).padding(1.dp).background(if (r * 5 + c in cells) Gold else Color.DarkGray)) } } }
    }

    @Composable fun PrizeView() {
        Game.rev
        var text by remember { mutableStateOf(Game.prize) }
        OutlinedTextField(text, { text = it; Game.prize = it }, Modifier.fillMaxWidth(), enabled = !Game.running, label = { Text("Premio de la ronda") })
        Figure.entries.forEach { f ->
            Row(Modifier.fillMaxWidth().clickable(enabled = !Game.running) { Game.figure = f; Game.refresh() }
                .border(2.dp, if (Game.figure == f) Gold else Color.Transparent).padding(8.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(f.label, fontSize = 20.sp); Grid(f.masks.first().toSet(), 12.dp)
            }
        }
    }

    @Composable fun Ball(n: Int, size: Dp) = Box(Modifier.size(size).clip(CircleShape).background(colorOf(n)), Alignment.Center) {
        Text("${letter(n)}\n$n", color = Color.White, fontSize = (size.value / 4).sp, lineHeight = (size.value / 3.5f).sp,
            fontWeight = FontWeight.Black, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }

    private val spin = Animatable(0f)
    @Composable fun Draw() {
        Game.rev
        LaunchedEffect(Game.balls.size) { if (Game.running) { spin.snapTo(0f); spin.animateTo(720f, tween(900)) } }
        Text("Premio: ${Game.prize.ifBlank { "simbólico" }} · ${Game.figure.label}", color = Gold)
        // Balotera girando
        Box(Modifier.size(130.dp).rotate(spin.value).border(5.dp, Gold, CircleShape)) {
            listOf(Alignment.TopCenter, Alignment.CenterStart, Alignment.CenterEnd, Alignment.BottomCenter).forEachIndexed { i, a ->
                Box(Modifier.align(a).padding(14.dp).size(30.dp).clip(CircleShape).background(colorOf(i * 15 + 1))) }
        }
        Game.balls.lastOrNull()?.let { Ball(it, 150.dp) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Game.balls.takeLast(5).reversed().forEach { Ball(it, 54.dp) } }
        Text("${Game.balls.size} / 75")
        if (!Game.running) Big("Iniciar ronda", Game.players.values.any { it.cards.isNotEmpty() }) { Game.start() }
        Big("Sacar", Game.running && !Game.auto) { Game.draw() }
        Big(if (Game.auto) "Pausa" else if (Game.balls.isEmpty()) "Automático" else "Reanudar automático", Game.running) { Game.toggleAuto() }
        Text("Cada ${Game.seconds} segundos")
        var s by remember { mutableFloatStateOf(Game.seconds.toFloat()) }
        Slider(s, { s = it; Game.seconds = it.toInt() }, valueRange = 3f..15f, steps = 11, onValueChangeFinished = Game::refresh)
        Row {
            TextButton({ Game.muted = !Game.muted; Game.refresh() }) { Text(if (Game.muted) "Activar sonido" else "Silenciar") }
            TextButton({ confirm = "¿Anular la ronda?" to { Game.reset(true) } }, enabled = Game.running) { Text("Anular ronda", color = Coral) }
        }
    }

    @Composable fun Board() = Row(Modifier.fillMaxWidth()) {
        Game.rev
        repeat(5) { c -> Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("BINGO"[c].toString(), color = colorOf(c * 15 + 1), fontSize = 28.sp, fontWeight = FontWeight.Black)
            (c * 15 + 1..c * 15 + 15).forEach { n ->
                Box(Modifier.padding(2.dp).size(38.dp).clip(CircleShape)
                    .background(if (n in Game.balls) colorOf(n) else Color.White.copy(alpha = .08f)), Alignment.Center) { Text("$n") }
            }
        } }
    }

    @Composable fun Players() {
        Game.rev
        if (Game.players.isEmpty()) Text("Aún no hay jugadores")
        Game.players.values.toList().forEach { p ->
            val state = if (p.out == null) "desconectado" else if (p.cards.isEmpty()) "conectado" else "listo"
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("${p.name}\n${p.cards.size} tarjetas · $state")
                TextButton({ confirm = "¿Expulsar a ${p.name}?" to { Game.kick(p) } }, enabled = !Game.running) { Text("Expulsar", color = Coral) }
            }
        }
    }

    @Composable fun WinnerView() {
        Game.rev
        val scale = remember { Animatable(.3f) }
        LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = .3f)) }
        Text(if (Game.winners.size > 1) "🎉 ¡Empate! 🎉" else "🎉 ¡BINGO! 🎉", Modifier.scale(scale.value), color = Gold, fontSize = 44.sp)
        Text("Premio: ${Game.prize.ifBlank { "simbólico" }}")
        Game.winners.forEach { w ->
            Text(w.name, fontSize = 28.sp)
            Column { w.card.chunked(5).forEach { row -> Row { row.forEach { n ->
                Box(Modifier.size(52.dp).padding(2.dp).background(if (n == 0 || n in Game.balls) Gold else Color.DarkGray), Alignment.Center) {
                    Text(if (n == 0) "★" else "$n", color = if (n == 0 || n in Game.balls) Night else Color.White, fontSize = 20.sp) } } } } }
        }
        Big("Nueva ronda") { Game.reset(false); tab = 1 }
    }
}
