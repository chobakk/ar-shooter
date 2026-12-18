package com.arshooter.game

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Local-network play with no internet: one phone hosts (often on its hotspot), others join.
 * Plain TCP with one text line per message. Process-wide so the lobby and fight screens share it.
 */
object Net {
    const val PORT = 47777
    enum class Role { NONE, HOST, CLIENT }

    @Volatile var role = Role.NONE; private set
    @Volatile var myId = 0                       // host is 0; clients get 1, 2, 3 from the host
    @Volatile var pvp = false
    val incoming = ConcurrentLinkedQueue<Pair<Int, String>>()   // (from id, line); "X" = that peer left
    private val peers = ConcurrentHashMap<Int, (String) -> Unit>()   // id -> how to send that peer a line
    private var relay: Relay? = null
    private val relayIds = ConcurrentHashMap<String, Int>()          // online: player key -> peer id
    private val nextId = AtomicInteger(1)
    private var server: ServerSocket? = null
    private var socket: Socket? = null

    val peerCount get() = peers.size

    fun host() {
        close()
        role = Role.HOST; myId = 0
        val ss = ServerSocket(PORT).also { server = it }
        thread(isDaemon = true, name = "net-accept") {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                if (peers.size >= 3) { s.close(); continue }        // 4 players max
                s.tcpNoDelay = true
                val id = nextId.getAndIncrement()
                val out = PrintWriter(s.getOutputStream(), true)
                peers[id] = { out.println(it) }
                out.println("I $id ${if (pvp) 1 else 0}")
                reader(s, id)
            }
        }
    }

    /** Blocking; call off the main thread. Throws if the host can't be reached. */
    fun join(address: String) {
        close()
        val s = Socket().apply { connect(InetSocketAddress(address, PORT), 5000); tcpNoDelay = true }
        socket = s; role = Role.CLIENT
        val out = PrintWriter(s.getOutputStream(), true)
        peers[0] = { out.println(it) }
        reader(s, 0)
    }

    /** Host over the internet: messages go through the online service's room instead of a socket. */
    fun hostOnline(room: String) {
        close()
        role = Role.HOST; myId = 0
        relay = Relay(room, HOST_KEY) { from, line ->
            if (line == "J") {
                if (relayIds.containsKey(from) || peers.size >= 3) return@Relay
                val id = nextId.getAndIncrement(); relayIds[from] = id
                peers[id] = { relay?.post(from, it) }
                relay?.post(from, "I $id ${if (pvp) 1 else 0}")
            } else {
                val id = relayIds[from] ?: return@Relay
                if (line == "Q") { relayIds.remove(from); peers.remove(id); incoming.add(id to "X") } else incoming.add(id to line)
            }
        }
    }

    /** Join an online room as myKey (this phone's player id). */
    fun joinOnline(room: String, myKey: String) {
        close()
        role = Role.CLIENT
        relay = Relay(room, myKey) { from, line ->
            if (from != HOST_KEY) return@Relay
            when {
                line.startsWith("I ") -> { val p = line.split(' '); myId = p[1].toInt(); pvp = p.getOrNull(2) == "1" }
                line == "Q" -> { peers.remove(0); incoming.add(0 to "X") }
                else -> incoming.add(0 to line)
            }
        }
        peers[0] = { relay?.post(HOST_KEY, it) }
        relay?.post(HOST_KEY, "J")
    }

    private fun reader(s: Socket, id: Int) = thread(isDaemon = true, name = "net-read-$id") {
        try {
            BufferedReader(InputStreamReader(s.getInputStream())).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (role == Role.CLIENT && line.startsWith("I ")) {
                        val p = line.split(' '); myId = p[1].toInt(); pvp = p.getOrNull(2) == "1"
                    } else incoming.add(id to line)
                }
            }
        } catch (_: Exception) {}
        peers.remove(id); incoming.add(id to "X")
        runCatching { s.close() }
    }

    fun send(id: Int, line: String) { peers[id]?.let { runCatching { it(line) } } }
    fun broadcast(line: String) { for (p in peers.values) runCatching { p(line) } }

    val online get() = relay != null

    fun close() {
        relay?.let { r -> if (role == Role.HOST) r.closeRoom() else r.post(HOST_KEY, "Q"); r.stop() }
        relay = null; relayIds.clear()
        runCatching { server?.close() }; runCatching { socket?.close() }
        server = null; socket = null; peers.clear(); incoming.clear(); role = Role.NONE; myId = 0; nextId.set(1)
    }

    const val HOST_KEY = "host"
}

/**
 * Shared coordinates: every phone starts its fight standing at the same spot facing the same way
 * and taps START there. That pose becomes (0,0) facing +z on every phone; heights are above the floor.
 */
class Align(private val ox: Float, private val oz: Float, private val yaw0: Float) {
    private val c = cos(yaw0); private val s = sin(yaw0)
    fun toShared(x: Float, z: Float): Pair<Float, Float> { val dx = x - ox; val dz = z - oz; return (dx * c - dz * s) to (dx * s + dz * c) }
    fun toLocal(x: Float, z: Float): Pair<Float, Float> = (ox + x * c + z * s) to (oz - x * s + z * c)
    fun dirToShared(x: Float, z: Float) = (x * c - z * s) to (x * s + z * c)
    fun dirToLocal(x: Float, z: Float) = (x * c + z * s) to (-x * s + z * c)
    fun yawToLocal(y: Float) = y + yaw0
    fun yawToShared(y: Float) = y - yaw0

    companion object {
        fun from(cam: FloatArray, fwd: FloatArray) = Align(cam[0], cam[2], atan2(fwd[0], fwd[2]))
    }
}

/** Runs on the render thread each frame: applies network messages to the game and sends ours. */
class MpLink(private val game: Game, private val name: String) {
    var align: Align? = null
    private var sendTimer = 0f
    private val f = { v: Float -> "%.2f".format(java.util.Locale.US, v) }

    fun step(dt: Float, cam: FloatArray) {
        val a = align ?: return
        val floor = game.floorY
        if (floor.isNaN()) return
        while (true) {
            val (from, line) = Net.incoming.poll() ?: break
            runCatching { if (Net.role == Net.Role.HOST) hostMsg(a, from, line, floor) else clientMsg(a, line, floor) }
        }
        sendTimer -= dt
        if (Net.role == Net.Role.CLIENT) game.pvp = Net.pvp   // the host's setting arrives after we join
        if (Net.role == Net.Role.HOST) {
            for ((id, d) in game.outDamage) Net.send(id, "D $d")
            for ((id, head, xp) in game.outHits) Net.send(id, "H ${if (head) 1 else 0} $xp")
            game.outDamage.clear(); game.outHits.clear()
            if (sendTimer <= 0f) { sendTimer = 1f / 15f; hostSnapshot(a, cam, floor) }
        } else {
            while (true) {
                val s = game.outShots.removeFirstOrNull() ?: break
                val (ox, oz) = a.toShared(s[0], s[2]); val (dx, dz) = a.dirToShared(s[3], s[5])
                Net.send(0, "S ${f(ox)} ${f(s[1] - floor)} ${f(oz)} ${f(dx)} ${f(s[4])} ${f(dz)} ${s[6].toInt()}")
            }
            if (sendTimer <= 0f) {
                sendTimer = 1f / 15f
                val (x, z) = a.toShared(cam[0], cam[2])
                Net.send(0, "P ${f(x)} ${f(cam[1] - floor)} ${f(z)} ${game.hp.toInt()} $name")
            }
        }
    }

    // Names travel inside comma/semicolon lists, so keep only safe characters.
    private fun tagName(s: String) = s.replace('_', ' ').filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(16)

    private fun hostMsg(a: Align, from: Int, line: String, floor: Float) {
        val p = line.split(' ')
        when (p[0]) {
            "P" -> {
                val r = game.remotes.getOrPut(from) { RemotePlayer(from).also { game.events.add("join") } }
                val (x, z) = a.toLocal(p[1].toFloat(), p[3].toFloat())
                r.x = x; r.y = floor + p[2].toFloat(); r.z = z; r.hp = p[4].toFloat(); r.name = p.getOrElse(5) { "P$from" }.replace('_', ' ')
            }
            "S" -> {
                val (ox, oz) = a.toLocal(p[1].toFloat(), p[3].toFloat()); val (dx, dz) = a.dirToLocal(p[4].toFloat(), p[6].toFloat())
                game.remoteShot(from, floatArrayOf(ox, floor + p[2].toFloat(), oz), norm(floatArrayOf(dx, p[5].toFloat(), dz)), WeaponType.values()[p[7].toInt()])
            }
            "X" -> game.remotes.remove(from)
        }
    }

    private fun hostSnapshot(a: Align, cam: FloatArray, floor: Float) {
        val e = game.enemies.joinToString(";") {
            val (x, z) = a.toShared(it.x, it.z)
            "${it.id},${it.type.ordinal},${f(x)},${f(z)},${f(a.yawToShared(it.yaw))},${it.hp},${f(it.telegraph)},${f(it.deadFor)},${f(it.hitFlash)}"
        }
        Net.broadcast("E $e")
        val (hx, hz) = a.toShared(cam[0], cam[2])
        val players = listOf("0,${f(hx)},${f(cam[1] - floor)},${f(hz)},${game.hp.toInt()},${tagName(name)}") +
            game.remotes.values.map { r -> val (x, z) = a.toShared(r.x, r.z); "${r.id},${f(x)},${f(r.y - floor)},${f(z)},${r.hp.toInt()},${tagName(r.name)}" }
        Net.broadcast("L ${players.joinToString(";")}")
        Net.broadcast("W ${game.wave}")
        if (game.messageTime > 2.4f) Net.broadcast("M ${game.message}")
    }

    private fun clientMsg(a: Align, line: String, floor: Float) {
        val sp = line.indexOf(' ')
        val tag = if (sp < 0) line else line.substring(0, sp)
        val body = if (sp < 0) "" else line.substring(sp + 1)
        when (tag) {
            "E" -> {
                val seen = HashSet<Int>()
                if (body.isNotEmpty()) for (item in body.split(';')) {
                    val q = item.split(',')
                    val id = q[0].toInt(); seen.add(id)
                    val (x, z) = a.toLocal(q[2].toFloat(), q[3].toFloat())
                    val e = game.enemies.firstOrNull { it.id == id }
                        ?: Enemy(EnemyType.values()[q[1].toInt()], x, z).also { it.id = id; game.enemies.add(it) }
                    e.netX = x; e.netZ = z; e.yaw = a.yawToLocal(q[4].toFloat()); e.hp = q[5].toInt()
                    e.telegraph = q[6].toFloat(); e.deadFor = q[7].toFloat(); e.hitFlash = q[8].toFloat()
                }
                game.enemies.removeAll { it.id !in seen }
            }
            "L" -> {
                val seen = HashSet<Int>()
                for (item in body.split(';')) {
                    val q = item.split(','); val id = q[0].toInt()
                    if (id == Net.myId) continue
                    seen.add(id)
                    val r = game.remotes.getOrPut(id) { RemotePlayer(id).also { game.events.add("join") } }
                    val (x, z) = a.toLocal(q[1].toFloat(), q[3].toFloat())
                    r.x = x; r.y = floor + q[2].toFloat(); r.z = z; r.hp = q[4].toFloat()
                    q.getOrNull(5)?.let { r.name = it }
                }
                game.remotes.keys.retainAll(seen)
            }
            "D" -> game.takeHit(body.toInt())
            "H" -> { val q = body.split(' '); game.confirmHit(q[0] == "1", q[1].toInt()) }
            "W" -> game.wave = body.toInt()
            "M" -> { game.message = body; game.messageTime = 2.5f }
            "X" -> { game.message = "Host left the game"; game.messageTime = 99f }
        }
    }
}
