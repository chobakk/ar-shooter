package com.arshooter.game

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/**
 * The online service (a Firebase Realtime Database, used through its plain REST API so no SDK is needed).
 * Holds: presence/<bucket>/<playerId> (blurred position, nickname, level, time), invites/<playerId>/<fromId>,
 * and rooms/<room>/<inboxKey>/<msg> for online fights. Nothing here is secret: the database rules limit what
 * can be written, and positions are blurred before they leave the phone (see Presence).
 */
object Online {
    // shortcut: set once the user creates the database; empty = online features show "being set up".
    const val DB = ""
    val ready get() = DB.isNotEmpty()

    data class Player(val id: String, val name: String, val level: Int, val lat: Double, val lon: Double, val time: Long)
    data class Invite(val from: String, val name: String, val level: Int, val room: String, val mode: Mode, val lat: Double, val lon: Double)

    fun url(path: String) = "${DB.trimEnd('/')}/$path.json"

    fun request(method: String, path: String, body: String? = null): String {
        val c = (URL(url(path)).openConnection() as HttpURLConnection)
        c.connectTimeout = 8000; c.readTimeout = 10000
        // HttpURLConnection has no PATCH; Firebase accepts the method override header.
        if (method == "PATCH") { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", "PATCH") } else c.requestMethod = method
        if (body != null) {
            c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code >= 400) error("Online service said $code: $text")
        return text
    }

    /** Shows this phone on the map of nearby players. Blocking: call off the main thread. */
    fun publish(id: String, name: String, level: Int, lat: Double, lon: Double, oldBucket: String?): String {
        val b = Presence.bucket(lat, lon)
        if (oldBucket != null && oldBucket != b) runCatching { request("DELETE", "presence/$oldBucket/$id") }
        val o = JSONObject().put("n", name).put("l", level).put("la", Presence.blur(lat)).put("lo", Presence.blur(lon))
            .put("t", JSONObject().put(".sv", "timestamp"))
        request("PUT", "presence/$b/$id", o.toString())
        return b
    }

    fun unpublish(id: String, bucket: String) = runCatching { request("DELETE", "presence/$bucket/$id") }

    /** Other players seen in the last two minutes within about 1-2 km. Blocking. */
    fun nearby(myId: String, lat: Double, lon: Double): List<Player> {
        val now = System.currentTimeMillis()
        return Presence.bucketsAround(lat, lon).flatMap { b ->
            val txt = runCatching { request("GET", "presence/$b") }.getOrDefault("null")
            if (txt == "null") emptyList() else JSONObject(txt).let { o ->
                o.keys().asSequence().mapNotNull { id ->
                    val p = o.optJSONObject(id) ?: return@mapNotNull null
                    Player(id, Presence.cleanName(p.optString("n", "?")), p.optInt("l", 1), p.optDouble("la"), p.optDouble("lo"), p.optLong("t"))
                }.toList()
            }
        }.filter { it.id != myId && now - it.time < Presence.STALE_MS && !it.lat.isNaN() }
            .sortedBy { WorldGen.distanceM(lat, lon, it.lat, it.lon) }
    }

    fun invite(to: String, myId: String, name: String, level: Int, room: String, mode: Mode, lat: Double, lon: Double) {
        val o = JSONObject().put("n", name).put("l", level).put("r", room).put("m", mode.name)
            .put("la", Presence.blur(lat)).put("lo", Presence.blur(lon)).put("t", JSONObject().put(".sv", "timestamp"))
        request("PUT", "invites/$to/$myId", o.toString())
    }

    /** Reads and clears invites sent to me in the last two minutes. Blocking. */
    fun takeInvites(myId: String): List<Invite> {
        val txt = runCatching { request("GET", "invites/$myId") }.getOrDefault("null")
        if (txt == "null") return emptyList()
        runCatching { request("DELETE", "invites/$myId") }
        val o = JSONObject(txt); val now = System.currentTimeMillis()
        return o.keys().asSequence().mapNotNull { from ->
            val p = o.optJSONObject(from) ?: return@mapNotNull null
            if (now - p.optLong("t") > Presence.STALE_MS) return@mapNotNull null
            val mode = runCatching { Mode.valueOf(p.optString("m")) }.getOrDefault(Mode.WAVES)
            Invite(from, Presence.cleanName(p.optString("n", "?")), p.optInt("l", 1), p.optString("r"), mode, p.optDouble("la"), p.optDouble("lo"))
        }.filter { it.room.matches(Regex("[A-Za-z0-9]{6,24}")) }.toList()
    }

    fun newId() = (1..12).map { "abcdefghijkmnpqrstuvwxyz23456789".random() }.joinToString("")
}

/**
 * One phone's mailbox in an online room. post() only queues; a sender thread batches lines per
 * recipient about 15 times a second. A listener thread follows our inbox with Firebase's event
 * stream and clears messages once handled, so the room stays small.
 */
class Relay(private val room: String, private val me: String, private val onLine: (from: String, line: String) -> Unit) {
    private val out = ConcurrentHashMap<String, ConcurrentLinkedQueue<String>>()
    private val handled = ConcurrentLinkedQueue<String>()
    private val seen = HashSet<String>()
    @Volatile private var running = true
    @Volatile private var stream: HttpURLConnection? = null

    init {
        thread(isDaemon = true, name = "relay-send") {
            var lastClean = 0L
            while (running) {
                for ((to, q) in out) {
                    val lines = generateSequence { q.poll() }.toList()
                    if (lines.isNotEmpty()) runCatching {
                        Online.request("POST", "rooms/$room/$to", JSONObject().put("f", me).put("l", lines.joinToString("\n")).toString())
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastClean > 1000 && handled.isNotEmpty()) {
                    lastClean = now
                    val o = JSONObject(); generateSequence { handled.poll() }.forEach { o.put(it, JSONObject.NULL) }
                    runCatching { Online.request("PATCH", "rooms/$room/$me", o.toString()) }
                }
                Thread.sleep(66)
            }
        }
        thread(isDaemon = true, name = "relay-listen") {
            while (running) {
                runCatching { listen() }
                if (running) Thread.sleep(1000)   // dropped: reconnect
            }
        }
    }

    fun post(to: String, line: String) { out.getOrPut(to) { ConcurrentLinkedQueue() }.add(line) }

    private fun listen() {
        val c = URL(Online.url("rooms/$room/$me")).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "text/event-stream"); c.connectTimeout = 8000; c.readTimeout = 60000
        c.instanceFollowRedirects = true
        stream = c
        BufferedReader(InputStreamReader(c.inputStream)).use { r ->
            var event = ""
            while (running) {
                val line = r.readLine() ?: break
                when {
                    line.startsWith("event:") -> event = line.substring(6).trim()
                    line.startsWith("data:") && (event == "put" || event == "patch") -> {
                        val d = JSONObject(line.substring(5).trim())
                        val path = d.optString("path", "/")
                        val data = d.opt("data")
                        if (path == "/") { if (data is JSONObject) data.keys().asSequence().sorted().forEach { take(it, data.optJSONObject(it)) } }
                        else take(path.trim('/').substringBefore('/'), data as? JSONObject)
                    }
                    line.startsWith("data:") && event == "cancel" -> break
                }
            }
        }
    }

    private fun take(key: String, msg: JSONObject?) {
        if (msg == null || !seen.add(key)) return
        handled.add(key)
        val from = msg.optString("f")
        for (l in msg.optString("l").split('\n')) if (l.isNotEmpty()) onLine(from, l)
    }

    /** Host only: tells everyone and deletes the room. */
    fun closeRoom() {
        for (k in out.keys) post(k, "Q")
        thread(isDaemon = true) { Thread.sleep(300); runCatching { Online.request("DELETE", "rooms/$room") } }
    }

    fun stop() {
        thread(isDaemon = true) { Thread.sleep(250); running = false; runCatching { stream?.disconnect() } }
    }
}
