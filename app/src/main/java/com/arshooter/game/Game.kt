package com.arshooter.game

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// Pure game logic, no Android or ARCore types, so it can be unit tested on a PC.
// World units are metres, y is up (ARCore world space).

enum class WeaponType(
    val label: String, val damage: Int, val pellets: Int, val spreadDeg: Float,
    val shotsPerSec: Float, val auto: Boolean, val mag: Int, val reloadSec: Float, val unlockLevel: Int,
) {
    SIDEARM("Sidearm", 25, 1, 0.6f, 5f, false, 12, 1.2f, 1),
    RIFLE("Assault rifle", 20, 1, 1.2f, 10f, true, 30, 2.0f, 1),
    SHOTGUN("Shotgun", 14, 8, 5f, 1.2f, false, 6, 2.5f, 8),
}

enum class EnemyType(
    val label: String, val hp: Int, val speed: Float, val keepDist: Float,
    val attackEvery: Float, val damage: Int, val xp: Int, val height: Float, val elite: Boolean,
) {
    GRUNT("Grunt", 60, 0.45f, 3.0f, 3.0f, 8, 10, 1.7f, false),
    RUSHER("Rusher", 40, 1.1f, 1.2f, 1.6f, 6, 12, 1.6f, false),
    HEAVY("Armoured heavy", 260, 0.3f, 3.5f, 3.5f, 15, 50, 1.95f, true),
    ZOMBIE("Zombie", 45, 0.8f, 0.8f, 1.4f, 10, 8, 1.7f, false),
}

enum class Mode(val label: String) { WAVES("Wave survival"), ZONE("Enemy zone"), ZOMBIES("Zombie infection") }

/** Skill-tree bonuses; each stat is capped at +15% (3 ranks x 5%). */
data class Perks(
    val reloadMul: Float = 1f, val eliteDmgMul: Float = 1f, val maxHpMul: Float = 1f,
    val regenDelay: Float = 5f, val telegraphBonus: Float = 0f, val radarRange: Float = 8f,
)

enum class Streak(val label: String, val kills: Int) {
    RADAR("Radar sweep", 3), SENTRY("Sentry turret", 5), DRONE("Attack drone", 7), AIRSTRIKE("Air strike", 10)
}

/** A box part of an enemy body, in the enemy's local frame (feet at origin, facing -z). */
class Part(val cx: Float, val cy: Float, val cz: Float, val sx: Float, val sy: Float, val sz: Float, val head: Boolean = false)

fun partsFor(t: EnemyType): List<Part> {
    // Proportions of the skeleton models (big skull, short body), as fractions of the enemy's height.
    val h = t.height
    val w = if (t.elite) 1.3f else 1f
    return listOf(
        Part(0f, 0.14f * h, 0f, 0.28f * h * w, 0.28f * h, 0.22f * h * w),              // legs
        Part(0f, 0.42f * h, 0f, 0.42f * h * w, 0.3f * h, 0.3f * h * w),                // torso
        Part(0f, 0.77f * h, 0f, 0.44f * h, 0.42f * h, 0.42f * h, head = true),         // skull
        Part(0.2f * h * w, 0.4f * h, -0.25f * h, 0.08f, 0.1f, 0.4f * h),               // weapon arm
    )
}

class Enemy(val type: EnemyType, var x: Float, var z: Float) {
    var hp = type.hp
    var yaw = 0f                 // radians, rotation about y; enemy faces -z rotated by yaw
    var attackTimer = type.attackEvery * (0.6f + Random.nextFloat() * 0.6f)
    var telegraph = -1f          // >=0 while winding up an attack
    var dodgeRefX = 0f; var dodgeRefY = 0f; var dodgeRefZ = 0f
    var deadFor = -1f            // >=0 once dead (death animation time)
    var hitFlash = 0f
    var rising = 0f              // >0 while climbing out of the ground after spawning; it can be shot but does not act
    val parts = partsFor(type)
    val alive get() = deadFor < 0f
}

data class HitResult(val enemy: Enemy, val dist: Float, val head: Boolean)

/** Ray vs the enemy's boxes. Returns distance to nearest hit or null. */
fun rayHit(e: Enemy, floorY: Float, ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): HitResult? {
    // Into enemy local space: translate, then rotate by -yaw about y.
    val c = cos(-e.yaw); val s = sin(-e.yaw)
    val tx = ox - e.x; val ty = oy - floorY; val tz = oz - e.z
    val lox = c * tx + s * tz; val loz = -s * tx + c * tz
    val ldx = c * dx + s * dz; val ldz = -s * dx + c * dz
    var best: HitResult? = null
    for (p in e.parts) {
        val t = slab(lox, ty, loz, ldx, dy, ldz, p) ?: continue
        if (best == null || t < best.dist) best = HitResult(e, t, p.head)
    }
    return best
}

private fun slab(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float, p: Part): Float? {
    var tmin = 0f; var tmax = 1000f
    val o = floatArrayOf(ox, oy, oz); val d = floatArrayOf(dx, dy, dz)
    val lo = floatArrayOf(p.cx - p.sx / 2, p.cy - p.sy / 2, p.cz - p.sz / 2)
    val hi = floatArrayOf(p.cx + p.sx / 2, p.cy + p.sy / 2, p.cz + p.sz / 2)
    for (i in 0..2) {
        if (abs(d[i]) < 1e-6f) {
            if (o[i] < lo[i] || o[i] > hi[i]) return null
        } else {
            var t1 = (lo[i] - o[i]) / d[i]; var t2 = (hi[i] - o[i]) / d[i]
            if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
            tmin = max(tmin, t1); tmax = min(tmax, t2)
            if (tmin > tmax) return null
        }
    }
    return tmin
}

/** Saved between sessions. */
interface SaveStore { fun load(): Pair<Int, Int>; fun save(level: Int, xp: Int) }

object Progression {
    const val MAX_LEVEL = 10
    fun xpToNext(level: Int) = 100 + 50 * (level - 1)
    /** XP earned outside a fight (loot crates, missions). Returns the new (level, xp). */
    fun add(level: Int, xp: Int, amount: Int): Pair<Int, Int> {
        var l = level; var x = xp + amount
        while (l < MAX_LEVEL && x >= xpToNext(l)) { x -= xpToNext(l); l++ }
        return l to if (l >= MAX_LEVEL) 0 else x
    }
}

class Game(
    private val store: SaveStore,
    private val rng: Random = Random.Default,
    val mode: Mode = Mode.WAVES,
    /** ZONE mode: waves to clear; elite zones get more heavies. */
    private val zoneWaves: Int = 3, private val eliteZone: Boolean = false,
    val perks: Perks = Perks(),
) {
    // ---- player
    val maxHp = 100f * perks.maxHpMul
    var hp = maxHp
    var sinceHurt = 99f
    var downTimer = -1f
    var level: Int; var xp: Int
    init { val (l, x) = store.load(); level = l.coerceIn(1, Progression.MAX_LEVEL); xp = x.coerceAtLeast(0) }

    // ---- weapons
    var weapon = WeaponType.RIFLE
    val ammo = WeaponType.values().associateWith { it.mag }.toMutableMap()
    var reloadLeft = 0f
    var cooldown = 0f
    var swapLeft = 0f
    private var lastPress = 0

    // ---- world
    val enemies = mutableListOf<Enemy>()
    var wave = 0
    var waveBreak = 3f
    private var toSpawn = mutableListOf<EnemyType>()
    private var spawnTimer = 0f
    var floorY = Float.NaN

    // ---- run results and stats (flushed to the profile for daily missions)
    var finished = false; var result = ""
    var kills = 0; var headshots = 0; var eliteKills = 0; var wavesCleared = 0
    var infection = 0f                   // zombie mode: 100 = turned, run over

    // ---- killstreaks
    var streak = 0
    val earned = mutableListOf<Streak>()
    var radarLeft = 0f; var sentryLeft = 0f; var droneLeft = 0f
    var sentryX = 0f; var sentryZ = 0f
    private var sentryCd = 0f; private var droneCd = 0f

    // ---- feedback for the HUD / sound (consumed by the renderer each frame)
    var hitMarker = 0f; var headMarker = false
    var recoil = 0f                      // 1 right after a shot, decays to 0 (drives the on-screen gun kick)
    var hurtFlash = 0f
    var message = ""; var messageTime = 0f
    val events = ArrayDeque<String>()   // "shot","shotgun","hit","head","kill","warn","hurt","reload","levelup","empty"

    fun unlocked() = WeaponType.values().filter { it.unlockLevel <= level }

    fun swapWeapon() {
        val list = unlocked()
        weapon = list[(list.indexOf(weapon) + 1) % list.size]
        swapLeft = 0.4f; reloadLeft = 0f
    }

    fun reload() {
        if (reloadLeft > 0f || ammo[weapon] == weapon.mag) return
        reloadLeft = weapon.reloadSec * perks.reloadMul; events.add("reload")
    }

    private fun say(m: String) { message = m; messageTime = 2.5f }

    /**
     * One tick. cam = camera position, fwd = unit forward vector of the camera.
     * triggerDown/pressCount come from the fire button.
     */
    fun update(dt: Float, cam: FloatArray, fwd: FloatArray, triggerDown: Boolean, pressCount: Int) {
        hitMarker = max(0f, hitMarker - dt); recoil = max(0f, recoil - dt * 8f); hurtFlash = max(0f, hurtFlash - dt)
        messageTime = max(0f, messageTime - dt)
        if (floorY.isNaN() || finished) return

        if (downTimer >= 0f) {
            downTimer -= dt
            if (downTimer < 0f) {
                if (mode == Mode.ZOMBIES) { end("Overrun on wave $wave"); return }
                hp = maxHp; enemies.clear(); toSpawn.clear(); wave = max(0, wave - 1); waveBreak = 2f; say("Back in. Wave ${wave + 1} restarts")
            }
            return
        }

        // weapon state
        cooldown = max(0f, cooldown - dt)
        if (swapLeft > 0f) swapLeft = max(0f, swapLeft - dt)
        if (reloadLeft > 0f) { reloadLeft -= dt; if (reloadLeft <= 0f) { reloadLeft = 0f; ammo[weapon] = weapon.mag } }
        val newPress = pressCount != lastPress
        lastPress = pressCount
        val wantFire = if (weapon.auto) triggerDown else newPress
        if (wantFire && cooldown <= 0f && swapLeft <= 0f && reloadLeft <= 0f) {
            if ((ammo[weapon] ?: 0) > 0) fire(cam, fwd) else { events.add("empty"); reload() }
        }

        // regen
        sinceHurt += dt
        if (sinceHurt > perks.regenDelay) hp = min(maxHp, hp + 10f * dt)

        updateStreaks(dt, cam)
        updateEnemies(dt, cam)
        updateWaves(dt, cam, fwd)
    }

    private fun fire(cam: FloatArray, fwd: FloatArray) {
        ammo[weapon] = ammo.getValue(weapon) - 1
        cooldown = 1f / weapon.shotsPerSec
        recoil = 1f
        events.add(if (weapon == WeaponType.SHOTGUN) "shotgun" else "shot")
        // Basis around the forward vector for spread.
        val up = if (abs(fwd[1]) > 0.95f) floatArrayOf(1f, 0f, 0f) else floatArrayOf(0f, 1f, 0f)
        val r = norm(cross(fwd, up)); val u = cross(r, fwd)
        var anyHit = false; var anyHead = false
        repeat(weapon.pellets) {
            val a = Math.toRadians((rng.nextFloat() * 2 - 1) * weapon.spreadDeg.toDouble()).toFloat()
            val b = Math.toRadians((rng.nextFloat() * 2 - 1) * weapon.spreadDeg.toDouble()).toFloat()
            val d = norm(floatArrayOf(fwd[0] + r[0] * a + u[0] * b, fwd[1] + r[1] * a + u[1] * b, fwd[2] + r[2] * a + u[2] * b))
            var best: HitResult? = null
            for (e in enemies) if (e.alive) {
                val h = rayHit(e, floorY, cam[0], cam[1], cam[2], d[0], d[1], d[2]) ?: continue
                if (best == null || h.dist < best.dist) best = h
            }
            best?.let { h ->
                val falloff = if (weapon == WeaponType.SHOTGUN) (1.4f - h.dist * 0.12f).coerceIn(0.3f, 1.4f) else 1f
                val elite = if (h.enemy.type.elite) perks.eliteDmgMul else 1f
                val dmg = (weapon.damage * falloff * elite * if (h.head) 2f else 1f).toInt()
                h.enemy.hp -= dmg; h.enemy.hitFlash = 0.12f
                anyHit = true; anyHead = anyHead || h.head
                if (h.enemy.hp <= 0 && h.enemy.alive) kill(h.enemy, h.head)
            }
        }
        if (anyHit) { hitMarker = 0.18f; headMarker = anyHead; events.add(if (anyHead) "head" else "hit") }
    }

    private fun kill(e: Enemy, head: Boolean) {
        e.deadFor = 0f; e.telegraph = -1f
        events.add("kill")
        kills++; if (head) headshots++; if (e.type.elite) eliteKills++
        addXp(e.type.xp + if (head) 5 else 0)
        streak++
        Streak.values().firstOrNull { it.kills == streak }?.let { earned.add(it); events.add("streak"); say("${it.label} ready!") }
    }

    /** Uses the best killstreak earned so far. */
    fun callStreak() {
        val s = earned.maxByOrNull { it.kills } ?: return
        earned.remove(s)
        when (s) {
            Streak.RADAR -> radarLeft = 15f
            Streak.SENTRY -> { sentryLeft = 20f; sentryX = lastCam[0]; sentryZ = lastCam[2] }
            Streak.DRONE -> droneLeft = 20f
            Streak.AIRSTRIKE -> {
                for (e in enemies) if (e.alive) { e.hp -= if (e.type.elite) 200 else 999; e.hitFlash = 0.3f; if (e.hp <= 0) kill(e, false) }
                events.add("airstrike")
            }
        }
        say("${s.label}!")
    }

    private val lastCam = FloatArray(3)

    private fun nearestEnemy(x: Float, z: Float, range: Float): Enemy? =
        enemies.filter { it.alive }.minByOrNull { (it.x - x) * (it.x - x) + (it.z - z) * (it.z - z) }
            ?.takeIf { (it.x - x) * (it.x - x) + (it.z - z) * (it.z - z) < range * range }

    private fun autoHit(e: Enemy, dmg: Int) {
        e.hp -= dmg; e.hitFlash = 0.12f
        if (e.hp <= 0 && e.alive) kill(e, false)
    }

    private fun updateStreaks(dt: Float, cam: FloatArray) {
        cam.copyInto(lastCam)
        radarLeft = max(0f, radarLeft - dt)
        if (sentryLeft > 0f) {
            sentryLeft -= dt; sentryCd -= dt
            if (sentryCd <= 0f) { sentryCd = 0.5f; nearestEnemy(sentryX, sentryZ, 12f)?.let { autoHit(it, 15); events.add("sentry") } }
        }
        if (droneLeft > 0f) {
            droneLeft -= dt; droneCd -= dt
            if (droneCd <= 0f) { droneCd = 1f; nearestEnemy(cam[0], cam[2], 30f)?.let { autoHit(it, 30); events.add("drone") } }
        }
    }

    private fun end(text: String) { finished = true; result = text; say(text); save() }

    fun addXp(amount: Int) {
        if (level >= Progression.MAX_LEVEL) return
        xp += amount
        while (level < Progression.MAX_LEVEL && xp >= Progression.xpToNext(level)) {
            xp -= Progression.xpToNext(level); level++
            events.add("levelup")
            val newGun = WeaponType.values().firstOrNull { it.unlockLevel == level }
            say(if (newGun != null) "Level $level! ${newGun.label} unlocked" else "Level $level!")
        }
        if (level >= Progression.MAX_LEVEL) xp = 0
    }

    fun save() = store.save(level, xp)

    private fun updateEnemies(dt: Float, cam: FloatArray) {
        val it = enemies.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.hitFlash = max(0f, e.hitFlash - dt)
            if (!e.alive) { e.deadFor += dt; if (e.deadFor > 1.2f) it.remove(); continue }
            val dx = cam[0] - e.x; val dz = cam[2] - e.z
            val dist = sqrt(dx * dx + dz * dz)
            e.yaw = atan2(-dx, -dz)   // face the player (local -z towards camera)
            if (e.rising > 0f) { e.rising -= dt; continue }
            if (e.telegraph < 0f) {
                // Move to keeping distance, a little sideways drift so they don't line up.
                if (dist > e.type.keepDist + 0.2f) {
                    val step = min(e.type.speed * dt, dist - e.type.keepDist)
                    e.x += dx / dist * step; e.z += dz / dist * step
                } else if (dist < e.type.keepDist - 0.6f) {
                    e.x -= dx / dist * e.type.speed * 0.5f * dt; e.z -= dz / dist * e.type.speed * 0.5f * dt
                }
                e.attackTimer -= dt
                if (e.attackTimer <= 0f && dist < e.type.keepDist + 2.5f) {
                    e.telegraph = 0f
                    e.dodgeRefX = cam[0]; e.dodgeRefY = cam[1]; e.dodgeRefZ = cam[2]
                    events.add("warn")
                }
            } else {
                e.telegraph += dt
                if (e.telegraph >= TELEGRAPH + perks.telegraphBonus) {
                    e.telegraph = -1f
                    e.attackTimer = e.type.attackEvery * (0.8f + rng.nextFloat() * 0.4f)
                    // Dodge: step sideways 0.6 m or crouch 0.35 m during the wind-up.
                    val mx = cam[0] - e.dodgeRefX; val mz = cam[2] - e.dodgeRefZ
                    val dodged = sqrt(mx * mx + mz * mz) > 0.6f || e.dodgeRefY - cam[1] > 0.35f
                    if (dodged) say("Dodged!") else {
                        hurt(e.type.damage.toFloat())
                        if (e.type == EnemyType.ZOMBIE) {
                            infection = min(100f, infection + 15f)
                            if (infection >= 100f) end("You turned! Survived ${wave - 1} waves")
                        }
                    }
                }
            }
        }
    }

    private fun hurt(d: Float) {
        hp -= d; sinceHurt = 0f; hurtFlash = 0.35f; events.add("hurt")
        if (hp <= 0f) { hp = 0f; downTimer = 4f; streak = 0; say("You're down"); save() }
    }

    private fun updateWaves(dt: Float, cam: FloatArray, fwd: FloatArray) {
        if (toSpawn.isEmpty() && enemies.isEmpty()) {
            if (waveBreak <= 0f) {
                if (wave > 0) { addXp(20 * wave); wavesCleared++; save() }
                if (mode == Mode.ZOMBIES && wave > 0) infection = max(0f, infection - 25f)
                if (mode == Mode.ZONE && wave >= zoneWaves) { addXp(if (eliteZone) 150 else 75); end("Zone cleared!"); return }
                wave++
                toSpawn = when (mode) {
                    Mode.ZOMBIES -> zombieRoster(wave)
                    Mode.ZONE -> waveRoster(wave + if (eliteZone) 2 else 0)
                    Mode.WAVES -> waveRoster(wave)
                }.toMutableList()
                spawnTimer = 0f; waveBreak = 4f
                say("Wave $wave")
            } else {
                if (wave > 0 && waveBreak == 4f) say("Wave $wave cleared")
                waveBreak -= dt
            }
        }
        if (toSpawn.isNotEmpty()) {
            spawnTimer -= dt
            if (spawnTimer <= 0f) { spawn(toSpawn.removeAt(0), cam, fwd); spawnTimer = if (mode == Mode.ZOMBIES) 0.8f else 1.5f }
        }
    }

    // Spawn in front of the camera (±50°) so nobody is hit by something they could not see.
    private fun spawn(t: EnemyType, cam: FloatArray, fwd: FloatArray) {
        val heading = atan2(fwd[0], fwd[2])
        val ang = heading + Math.toRadians(((rng.nextFloat() * 2 - 1) * 50f).toDouble()).toFloat()
        val d = 3.5f + rng.nextFloat() * 2.5f
        enemies.add(Enemy(t, cam[0] + sin(ang) * d, cam[2] + cos(ang) * d).also { it.rising = RISE_SEC })
    }

    companion object {
        const val TELEGRAPH = 0.9f
        const val RISE_SEC = 1.6f
        fun waveRoster(wave: Int): List<EnemyType> {
            val n = 2 + wave
            val elites = wave / 3
            val rushers = if (wave >= 2) n / 3 else 0
            return List(elites) { EnemyType.HEAVY } + List(rushers) { EnemyType.RUSHER } +
                List(max(0, n - elites - rushers)) { EnemyType.GRUNT }
        }
        fun zombieRoster(wave: Int) = List(3 + wave * 2) { EnemyType.ZOMBIE }
    }
}

fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
fun norm(v: FloatArray): FloatArray { val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); return floatArrayOf(v[0] / l, v[1] / l, v[2] / l) }
