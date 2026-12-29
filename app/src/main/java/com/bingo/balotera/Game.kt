package com.bingo.balotera

import android.app.Application
import android.content.Context
import android.media.*
import android.os.*
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.*
import androidx.room.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.*
import java.security.SecureRandom
import java.util.*

@Entity data class Snapshot(@PrimaryKey val id: Int = 1, val json: String)
@Dao interface SnapshotDao {
    @Query("SELECT * FROM Snapshot WHERE id=1") fun load(): Snapshot?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun save(s: Snapshot)
}
@Database(entities = [Snapshot::class], version = 1, exportSchema = false)
abstract class Db : RoomDatabase() { abstract fun dao(): SnapshotDao }

class App : Application() { override fun onCreate() { super.onCreate(); Game.init(this) } }

enum class Figure(val label: String, val masks: List<List<Int>>) {
    LINEA("Línea", (0..4).map { r -> (0..4).map { r * 5 + it } } + (0..4).map { c -> (0..4).map { it * 5 + c } } +
        listOf(listOf(0, 6, 12, 18, 24), listOf(4, 8, 12, 16, 20))),
    ESQUINAS("Cuatro esquinas", listOf(listOf(0, 4, 20, 24))),
    L("Letra L", listOf(listOf(0, 5, 10, 15, 20, 21, 22, 23, 24))),
    X("Letra X", listOf(listOf(0, 6, 12, 18, 24, 4, 8, 16, 20))),
    T("Letra T", listOf(listOf(0, 1, 2, 3, 4, 7, 12, 17, 22))),
    LLENO("Cartón lleno", listOf((0..24).toList()))
}

class Player(val id: String, var name: String) {
    var cards = listOf<List<Int>>()   // 25 números por filas, 0 = casilla libre
    var active = false                // participa en la ronda actual
    var out: Channel<String>? = null  // null = desconectado
}
data class Winner(val name: String, val card: List<Int>)

fun letter(n: Int) = "BINGO"[(n - 1) / 15].toString()

/** Estado único de la mesa. Se usa solo desde el hilo principal. */
object Game {
    const val PORT = 8765
    const val MAX = 12
    var rev by mutableIntStateOf(0); private set
    var code = ""; var prize = ""; var figure = Figure.LINEA
    var running = false; var roundId = 0; var muted = false
    var auto = false; var seconds = 5
    val balls = mutableListOf<Int>()
    val players = LinkedHashMap<String, Player>()
    var winners = listOf<Winner>()
    private val random = SecureRandom()
    private val scope = MainScope()
    @OptIn(ExperimentalCoroutinesApi::class) private val io = Dispatchers.IO.limitedParallelism(1)
    private var autoJob: Job? = null
    private lateinit var app: Context
    private lateinit var db: Db
    private var tts: TextToSpeech? = null

    fun init(c: Context) {
        app = c
        db = Room.databaseBuilder(c, Db::class.java, "bingo.db").allowMainThreadQueries().build()
        tts = TextToSpeech(c) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale("es", "CO") }
        db.dao().load()?.let { restore(JSONObject(it.json)) }
        if (code.isEmpty()) { code = newCode(); changed() }
    }
    private fun newCode() = "%06d".format(random.nextInt(1_000_000))
    private fun ints(a: JSONArray) = List(a.length()) { a.getInt(it) }

    private fun changed() {
        rev++
        val j = JSONObject().put("code", code).put("prize", prize).put("figure", figure.name)
            .put("running", running).put("round", roundId).put("balls", JSONArray(balls))
            .put("players", JSONArray(players.values.map { p ->
                JSONObject().put("id", p.id).put("name", p.name).put("active", p.active).put("cards", cardsJson(p.cards)) }))
            .put("winners", JSONArray(winners.map { JSONObject().put("name", it.name).put("card", JSONArray(it.card)) }))
        val text = j.toString()
        scope.launch(io) { db.dao().save(Snapshot(json = text)) }
    }
    private fun restore(j: JSONObject) {
        code = j.getString("code"); prize = j.getString("prize"); figure = Figure.valueOf(j.getString("figure"))
        running = j.getBoolean("running"); roundId = j.getInt("round"); balls.addAll(ints(j.getJSONArray("balls")))
        val ps = j.getJSONArray("players")
        for (i in 0 until ps.length()) ps.getJSONObject(i).let { o ->
            val cs = o.getJSONArray("cards")
            players[o.getString("id")] = Player(o.getString("id"), o.getString("name")).apply {
                active = o.getBoolean("active"); cards = List(cs.length()) { ints(cs.getJSONArray(it)) } }
        }
        val ws = j.getJSONArray("winners")
        winners = List(ws.length()) { ws.getJSONObject(it).let { o -> Winner(o.getString("name"), ints(o.getJSONArray("card"))) } }
    }

    fun msg(type: String) = JSONObject().put("tipo", type)
    private fun cardsJson(c: List<List<Int>>) = JSONArray(c.map { JSONArray(it) })
    private fun send(p: Player, m: JSONObject) { p.out?.trySend(m.toString()) }
    private fun broadcast(m: JSONObject) = players.values.forEach { send(it, m) }
    private fun roundMsg() = msg("ronda_iniciada").put("figura", figure.name).put("premio", prize).put("ronda", roundId)
    private fun winnerMsg() = msg("ganador").put("ganadores", JSONArray(winners.map {
        JSONObject().put("nombre", it.name).put("carton", JSONArray(it.card)) }))

    private fun newCards(count: Int, owner: Player): List<List<Int>> {
        val used = players.values.filter { it !== owner }.flatMap { it.cards }.toMutableSet()
        return List(count) {
            var card: List<Int>
            do {
                val cols = List(5) { c -> (c * 15 + 1..c * 15 + 15).toMutableList().also { Collections.shuffle(it, random) }.take(5).sorted() }
                card = List(25) { i -> if (i == 12) 0 else cols[i % 5][i / 5] }
            } while (!used.add(card))
            card
        }
    }

    /** Devuelve el jugador, o null y el motivo del rechazo. */
    fun join(id: String, name: String, c: String, out: Channel<String>): Pair<Player?, String> {
        if (c != code) return null to "Código incorrecto"
        if (players[id] == null && players.size >= MAX) return null to "La mesa está llena"
        val p = players.getOrPut(id) { Player(id, name) }
        p.out?.close(); p.name = name; p.out = out
        send(p, msg("aceptado").put("mesa", "Mesa Bingo").put("enRonda", running))
        if (p.cards.isNotEmpty()) send(p, msg("tarjetas").put("cartones", cardsJson(p.cards)))
        send(p, msg("estado").put("balotas", JSONArray(balls)).put("enRonda", running)
            .put("figura", figure.name).put("premio", prize).put("ronda", roundId))
        if (winners.isNotEmpty()) send(p, winnerMsg())
        changed(); return p to ""
    }
    fun chooseCards(p: Player, n: Int) {
        // Durante la ronda no se cambian cartones ya asignados
        if (p.cards.isEmpty() || !running) p.cards = newCards(n.coerceIn(1, 3), p)
        send(p, msg("tarjetas").put("cartones", cardsJson(p.cards))); changed()
    }
    fun disconnected(p: Player, out: Channel<String>) { if (p.out === out) { p.out = null; rev++ } }

    fun start() {
        if (running || winners.isNotEmpty() || players.values.none { it.cards.isNotEmpty() }) return
        players.values.forEach { it.active = it.cards.isNotEmpty() }
        running = true; roundId++; broadcast(roundMsg()); changed()
    }
    fun draw() {
        if (!running || balls.size == 75) return
        val n = (1..75).filter { it !in balls }.let { it[random.nextInt(it.size)] }
        balls.add(n)
        broadcast(msg("balota").put("letra", letter(n)).put("numero", n).put("orden", balls.size))
        if (!muted) {
            tts?.speak("${letter(n)} $n", TextToSpeech.QUEUE_FLUSH, null, "b$n")
            ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { t ->
                t.startTone(ToneGenerator.TONE_PROP_BEEP, 120); scope.launch { delay(300); t.release() } }
            app.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        changed()
    }
    fun toggleAuto() {
        if (auto) return pause()
        if (!running) return
        auto = true; rev++
        autoJob = scope.launch { while (running && balls.size < 75) { draw(); delay(seconds * 1000L) }; pause() }
    }
    fun pause() { auto = false; autoJob?.cancel(); rev++ }
    fun refresh() { rev++ }

    fun claim(p: Player, card: List<Int>) {
        if (!running || !p.active || card !in p.cards) return
        // Balota (orden) con la que cada cartón completó la figura; null si no la tiene
        fun done(c: List<Int>) = figure.masks.mapNotNull { m ->
            val at = m.map { if (c[it] == 0) -1 else balls.indexOf(c[it]).takeIf { i -> i >= 0 } }
            if (at.any { it == null }) null else at.maxOf { it!! }
        }.minOrNull()
        if (done(card) == null) return send(p, msg("rechazado").put("motivo", "La figura aún no está completa"))
        val all = players.values.filter { it.active }.flatMap { pl -> pl.cards.mapNotNull { c -> done(c)?.let { Triple(pl.name, c, it) } } }
        val first = all.minOf { it.third }
        winners = all.filter { it.third == first }.map { Winner(it.first, it.second) }
        running = false; pause(); broadcast(winnerMsg()); changed()
    }
    /** Nueva ronda o anulación: reinicia balotas y entrega cartones nuevos. */
    fun reset(voided: Boolean) {
        pause(); if (voided) broadcast(msg("ronda_anulada"))
        running = false; balls.clear(); winners = emptyList()
        players.values.forEach { p -> p.active = false; if (p.cards.isNotEmpty()) chooseCards(p, p.cards.size) }
        changed()
    }
    fun kick(p: Player) {
        if (running) return
        send(p, msg("rechazado").put("motivo", "Fuiste retirado de la mesa")); p.out?.close(); players.remove(p.id); changed()
    }
    fun changeCode() { if (!running) { code = newCode(); changed() } }
    fun closeTable() {
        pause(); broadcast(msg("mesa_cerrada")); players.values.forEach { it.out?.close() }
        players.clear(); balls.clear(); winners = emptyList(); running = false; prize = ""; code = newCode(); changed()
    }
}
