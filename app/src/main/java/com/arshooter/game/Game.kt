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
    SMG("SMG", 14, 1, 1.8f, 14f, true, 32, 1.6f, 5),
    MARKSMAN("Marksman rifle", 45, 1, 0.3f, 3f, false, 10, 2.2f, 12),
    SNIPER("Sniper rifle", 110, 1, 0.1f, 0.8f, false, 5, 3.0f, 18),
    LMG("LMG", 22, 1, 2.2f, 11f, true, 80, 4.0f, 25),
    LAUNCHER("Launcher", 150, 1, 0f, 0.6f, false, 3, 3.5f, 30),   // splash damage around the impact
}

/** One attachment per weapon, unlocked by kills with that weapon. Each one trades a stat. */
enum class Attachment(
    val label: String, val desc: String, val kills: Int,
    val mag: Float = 1f, val reload: Float = 1f, val spread: Float = 1f, val damage: Float = 1f, val rate: Float = 1f,
) {
    EXT_MAG("Extended mag", "+50% magazine, 15% slower reload", 25, mag = 1.5f, reload = 1.15f),
    GRIP("Grip", "40% tighter spread, 10% slower fire rate", 50, spread = 0.6f, rate = 0.9f),
    LONG_BARREL("Long barrel", "+10% damage, 10% slower fire rate", 100, damage = 1.1f, rate = 0.9f),
    SCOPE("Scope", "Half the spread, 15% slower reload", 150, spread = 0.5f, reload = 1.15f),
}

enum class EnemyType(
    val label: String, val hp: Int, val speed: Float, val keepDist: Float,
    val attackEvery: Float, val damage: Int, val xp: Int, val height: Float, val elite: Boolean,
) {
    GRUNT("Grunt", 60, 0.45f, 3.0f, 3.0f, 8, 10, 1.7f, false),
    RUSHER("Rusher", 40, 1.1f, 1.2f, 1.6f, 6, 12, 1.6f, false),
    HEAVY("Armoured heavy", 260, 0.3f, 3.5f, 3.5f, 15, 50, 1.95f, true),
    ZOMBIE("Zombie", 45, 0.8f, 0.8f, 1.4f, 10, 8, 1.7f, false),
    SNIPER("Sniper", 110, 0.35f, 6.5f, 4.5f, 22, 45, 1.75f, true),          // long, visible wind-up
    SHIELD("Shield bearer", 200, 0.4f, 2.5f, 3.0f, 12, 50, 1.8f, true),    // front shield blocks body shots
    DRONE("Drone", 110, 0.9f, 3.0f, 2.2f, 8, 40, 0.5f, true),              // flies about 2 m up
    BOSS("Zone commander", 1500, 0.35f, 4.0f, 2.6f, 20, 400, 2.4f, true);  // every 10th wave; calls reinforcements

    /** Seconds of wind-up before an attack lands. */
    val windup get() = if (this == SNIPER) 1.6f else 0.9f
}

enum class Mode(val label: String) { WAVES("Wave survival"), ZONE("Enemy zone"), ZOMBIES("Zombie infection") }

/** Skill-tree bonuses; each stat is capped at +15% (3 ranks x 5%). */
data class Perks(
    val reloadMul: Float = 1f, val eliteDmgMul: Float = 1f, val maxHpMul: Float = 1f,
    val regenDelay: Float = 5f, val telegraphBonus: Float = 0f, val radarRange: Float = 8f,
)

/** One-run bonuses picked after a boss falls (single player only; they reset when the run ends). */
enum class RunPerk(val label: String) {
    DAMAGE("+20% damage"), SHIELD("+50% shield, faster recharge"), RELOAD("30% faster reload"),
    MAG("+30% magazine size"), LEECH("Kills restore 10 HP"),
}

enum class Streak(val label: String, val kills: Int) {
    RADAR("Radar sweep", 3), SENTRY("Sentry turret", 5), DRONE("Attack drone", 7), AIRSTRIKE("Air strike", 10)
}

/** A box part of an enemy body, in the enemy's local frame (feet at origin, facing -z). */
class Part(val cx: Float, val cy: Float, val cz: Float, val sx: Float, val sy: Float, val sz: Float, val head: Boolean = false)

fun partsFor(t: EnemyType): List<Part> {
    if (t == EnemyType.DRONE) return listOf(
        Part(0f, 2.0f, 0f, 0.6f, 0.15f, 0.6f),                     // body
        Part(0f, 2.15f, 0f, 0.2f, 0.15f, 0.2f, head = true),        // sensor
        Part(0f, 1.9f, -0.25f, 0.06f, 0.06f, 0.3f),                 // gun
    )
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
    var id = 0
    var targetId = -1            // -1 = this phone's player, else a remote player's id
    var netX = x; var netZ = z   // client side: latest position from the host, eased towards
    var hp = type.hp
    var yaw = 0f                 // radians, rotation about y; enemy faces -z rotated by yaw
    var attackTimer = type.attackEvery * (0.6f + Random.nextFloat() * 0.6f)
    var telegraph = -1f          // >=0 while winding up an attack
    var dodgeRefX = 0f; var dodgeRefY = 0f; var dodgeRefZ = 0f
    var deadFor = -1f            // >=0 once dead (death animation time)
    var hitFlash = 0f
    var rising = 0f              // >0 while climbing out of the ground after spawning; it can be shot but does not act
    var phase = 0                // boss: reinforcements called at 66% and 33% health
    var shownYaw = Float.NaN     // what is drawn: turns smoothly towards yaw instead of snapping
    var stagger = 0f             // 1 right after a hit, eases to 0 (drives the flinch/lean back)

    val drawYaw get() = if (shownYaw.isNaN()) yaw else shownYaw

    /** Visual easing only; game logic keeps using yaw. */
    fun ease(dt: Float) {
        stagger = max(0f, stagger - dt * 5f)
        if (shownYaw.isNaN() || rising > 0f) { shownYaw = yaw; return }
        var d = yaw - shownYaw
        while (d > Math.PI) d -= (2 * Math.PI).toFloat()
        while (d < -Math.PI) d += (2 * Math.PI).toFloat()
        shownYaw += d * min(1f, dt * 8f)
    }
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

/** Another player in a multiplayer game, in this phone's local coordinates. */
class RemotePlayer(val id: Int) {
    var x = 0f; var y = 0f; var z = 0f; var hp = 100f; var name = ""
    val alive get() = hp > 0f
}

/** Ray vs a standing player (feet on the floor, eyes at y). Returns (distance, head) or null. */
fun rayHitPlayer(px: Float, py: Float, pz: Float, floorY: Float, ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): Pair<Float, Boolean>? {
    val top = py + 0.15f
    val t = slab(ox - px, oy, oz - pz, dx, dy, dz, Part(0f, (floorY + top) / 2, 0f, 0.5f, top - floorY, 0.5f)) ?: return null
    return t to (oy + dy * t > py - 0.25f)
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
    const val MAX_LEVEL = 30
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
    val attachments: Map<WeaponType, Attachment> = emptyMap(),
) {
    val maxHp = 100f * perks.maxHpMul
    var hp = maxHp
    /** Recharging shield on top of health: takes damage first, refills after a few quiet seconds. */
    var maxShield = 50f
    var shield = maxShield
    var shieldFlash = 0f                 // 1 when the shield takes a hit (blue screen flash)
    private var shieldDelay = 3f
    var sinceHurt = 99f
    var downTimer = -1f
    var level: Int; var xp: Int
    init { val (l, x) = store.load(); level = l.coerceIn(1, Progression.MAX_LEVEL); xp = x.coerceAtLeast(0) }

    // ---- weapons
    var weapon = WeaponType.RIFLE
    /** SWAP toggles between this and the sidearm; holding SWAP picks the next primary. */
    var primary = WeaponType.RIFLE
    private fun att(w: WeaponType) = attachments[w]
    fun magOf(w: WeaponType) = (w.mag * (att(w)?.mag ?: 1f) * runMag).toInt()

    // ---- run perks (after each boss)
    var perkChoices: List<RunPerk>? = null
    val runPerks = mutableListOf<RunPerk>()
    private var runDmg = 1f; private var runReload = 1f; private var runMag = 1f
    val ammo = WeaponType.values().associateWith { magOf(it) }.toMutableMap()
    val weaponKills = HashMap<WeaponType, Int>()   // flushed to the profile for weapon mastery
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
    var slowMo = 0f
    var message = ""; var messageTime = 0f
    val bursts = ArrayDeque<FloatArray>()   // x, y, z, FX_* kind: where to show sparks/dust/fire
    val events = ArrayDeque<String>()   // "shot","shotgun","hit","head","kill","warn","hurt","reload","levelup","empty"

    fun unlocked() = WeaponType.values().filter { it.unlockLevel <= level }

    fun swapWeapon() {
        weapon = if (weapon == WeaponType.SIDEARM) primary else WeaponType.SIDEARM
        swapLeft = SWAP_SEC; reloadLeft = 0f; events.add("swap")
    }

    fun nextPrimary() {
        val list = unlocked().filter { it != WeaponType.SIDEARM }
        if (list.isEmpty()) return
        primary = list[(list.indexOf(primary) + 1) % list.size]
        weapon = primary; swapLeft = SWAP_SEC; reloadLeft = 0f; events.add("swap"); say(primary.label)
    }

    fun pickPerk(i: Int) {
        val p = perkChoices?.getOrNull(i) ?: return
        perkChoices = null; runPerks.add(p); events.add("perk"); say(p.label)
        when (p) {
            RunPerk.DAMAGE -> runDmg *= 1.2f
            RunPerk.SHIELD -> { maxShield *= 1.5f; shield = maxShield; shieldDelay *= 0.7f }
            RunPerk.RELOAD -> runReload *= 0.7f
            RunPerk.MAG -> { runMag *= 1.3f; for (w in WeaponType.values()) ammo[w] = magOf(w) }
            RunPerk.LEECH -> {}
        }
    }

    fun reload() {
        if (reloadLeft > 0f || ammo[weapon] == magOf(weapon)) return
        reloadLeft = weapon.reloadSec * perks.reloadMul * (att(weapon)?.reload ?: 1f) * runReload; events.add("reload")
    }

    private fun say(m: String) { message = m; messageTime = 2.5f }

    /**
     * One tick. cam = camera position, fwd = unit forward vector of the camera.
     * triggerDown/pressCount come from the fire button.
     */
    fun update(realDt: Float, cam: FloatArray, fwd: FloatArray, triggerDown: Boolean, pressCount: Int) {
        // Slow motion for a moment after the last enemy of a wave falls.
        val dt = if (slowMo > 0f) { slowMo -= realDt; realDt * SLOW } else realDt
        hitMarker = max(0f, hitMarker - dt); recoil = max(0f, recoil - dt * 8f); hurtFlash = max(0f, hurtFlash - dt); shieldFlash = max(0f, shieldFlash - dt * 3f)
        messageTime = max(0f, messageTime - dt)
        if (floorY.isNaN() || finished) return

        if (downTimer >= 0f) {
            downTimer -= dt
            if (downTimer < 0f) {
                if (multiplayer) { hp = maxHp; say("Back in!"); return }   // others keep playing; just get back up
                if (mode == Mode.ZOMBIES) { end("Overrun on wave $wave"); return }
                hp = maxHp; enemies.clear(); toSpawn.clear(); wave = max(0, wave - 1); waveBreak = 2f; say("Back in. Wave ${wave + 1} restarts")
            }
            return
        }

        // weapon state
        cooldown = max(0f, cooldown - dt)
        if (swapLeft > 0f) swapLeft = max(0f, swapLeft - dt)
        if (reloadLeft > 0f) { reloadLeft -= dt; if (reloadLeft <= 0f) { reloadLeft = 0f; ammo[weapon] = magOf(weapon) } }
        val newPress = pressCount != lastPress
        lastPress = pressCount
        val wantFire = if (weapon.auto) triggerDown else newPress
        if (wantFire && cooldown <= 0f && swapLeft <= 0f && reloadLeft <= 0f) {
            if ((ammo[weapon] ?: 0) > 0) fire(cam, fwd) else { events.add("empty"); reload() }
        }

        // regen
        sinceHurt += dt
        if (sinceHurt > perks.regenDelay) hp = min(maxHp, hp + 10f * dt)
        if (sinceHurt > shieldDelay && shield < maxShield) { shield = min(maxShield, shield + 30f * dt); if (shield >= maxShield) events.add("shield_full") }

        if (isClient) {
            cam.copyInto(lastCam)
            for (e in enemies) { val k = min(1f, dt * 10f); e.x += (e.netX - e.x) * k; e.z += (e.netZ - e.z) * k; e.ease(dt) }
            return
        }
        updateStreaks(dt, cam)
        updateEnemies(dt, cam)
        updateWaves(dt, cam, fwd)
    }

    private fun fire(cam: FloatArray, fwd: FloatArray) {
        ammo[weapon] = ammo.getValue(weapon) - 1
        cooldown = 1f / (weapon.shotsPerSec * (att(weapon)?.rate ?: 1f))
        recoil = 1f
        events.add(if (weapon == WeaponType.SHOTGUN) "shotgun" else "shot")
        if (isClient) { outShots.add(floatArrayOf(cam[0], cam[1], cam[2], fwd[0], fwd[1], fwd[2], weapon.ordinal.toFloat())); return }
        val (anyHit, anyHead) = shoot(cam, fwd, weapon, -1)
        if (anyHit) { hitMarker = 0.18f; headMarker = anyHead; events.add(if (anyHead) "head" else "hit") }
    }

    /** Hit test one trigger pull from shooter (-1 = this phone). Returns (hit anything, any headshot). */
    private fun shoot(cam: FloatArray, fwd: FloatArray, weapon: WeaponType, shooter: Int): Pair<Boolean, Boolean> {
        val at = if (shooter == -1) att(weapon) else null
        val spread = weapon.spreadDeg * (at?.spread ?: 1f); val baseDmg = weapon.damage * (at?.damage ?: 1f) * (if (shooter == -1) runDmg else 1f)
        // Basis around the forward vector for spread.
        val up = if (abs(fwd[1]) > 0.95f) floatArrayOf(1f, 0f, 0f) else floatArrayOf(0f, 1f, 0f)
        val r = norm(cross(fwd, up)); val u = cross(r, fwd)
        var anyHit = false; var anyHead = false
        repeat(weapon.pellets) {
            val a = Math.toRadians((rng.nextFloat() * 2 - 1) * spread.toDouble()).toFloat()
            val b = Math.toRadians((rng.nextFloat() * 2 - 1) * spread.toDouble()).toFloat()
            val d = norm(floatArrayOf(fwd[0] + r[0] * a + u[0] * b, fwd[1] + r[1] * a + u[1] * b, fwd[2] + r[2] * a + u[2] * b))
            var best: HitResult? = null
            for (e in enemies) if (e.alive) {
                val h = rayHit(e, floorY, cam[0], cam[1], cam[2], d[0], d[1], d[2]) ?: continue
                if (best == null || h.dist < best.dist) best = h
            }
            // Zone clash: players can be hit too, if closer than the nearest enemy.
            var pHit: Pair<Int, Pair<Float, Boolean>>? = null
            if (pvp) {
                if (shooter != -1 && downTimer < 0f) rayHitPlayer(lastCam[0], lastCam[1], lastCam[2], floorY, cam[0], cam[1], cam[2], d[0], d[1], d[2])
                    ?.let { pHit = -1 to it }
                for (r in remotes.values) if (r.id != shooter && r.alive) {
                    val h = rayHitPlayer(r.x, r.y, r.z, floorY, cam[0], cam[1], cam[2], d[0], d[1], d[2]) ?: continue
                    if (pHit == null || h.first < pHit!!.second.first) pHit = r.id to h
                }
            }
            val ph = pHit
            if (ph != null && (best == null || ph.second.first < best.dist)) {
                val dmg = (baseDmg * (if (ph.second.second) 2 else 1) / 2).toInt()   // PvP does half damage so fights last
                if (ph.first == -1) hurt(dmg.toFloat()) else outDamage.add(ph.first to dmg)
                anyHit = true; anyHead = anyHead || ph.second.second
                return@repeat
            }
            if (weapon == WeaponType.LAUNCHER) {
                // Explodes where it hits an enemy or the floor; everything within 2.5 m takes damage.
                val t = best?.dist ?: if (d[1] < -0.01f) (floorY - cam[1]) / d[1] else 30f
                val ix = cam[0] + d[0] * t; val iz = cam[2] + d[2] * t
                for (e in enemies.toList()) if (e.alive) {
                    val r = sqrt((e.x - ix) * (e.x - ix) + (e.z - iz) * (e.z - iz))
                    if (r > 2.5f) continue
                    e.hp -= (baseDmg * (1f - r / 3.5f)).toInt(); e.hitFlash = 0.2f; e.stagger = 1f; anyHit = true
                    if (e.hp <= 0) kill(e, false, shooter, weapon)
                }
                events.add("explosion"); fx(ix, floorY + 0.1f, iz, FX_BLAST)
                return@repeat
            }
            best?.let { h ->
                val falloff = if (weapon == WeaponType.SHOTGUN) (1.4f - h.dist * 0.12f).coerceIn(0.3f, 1.4f) else 1f
                val elite = if (h.enemy.type.elite && shooter == -1) perks.eliteDmgMul else 1f
                // Shield bearers block body shots that hit them from the front.
                val f = h.enemy
                val shielded = f.type == EnemyType.SHIELD && !h.head && (-sin(f.yaw) * d[0] - cos(f.yaw) * d[2]) < -0.5f
                val dmg = (baseDmg * falloff * elite * (if (h.head) 2f else 1f) * (if (shielded) 0.15f else 1f)).toInt()
                h.enemy.hp -= dmg; h.enemy.hitFlash = 0.12f; h.enemy.stagger = if (h.enemy.type == EnemyType.BOSS) 0.4f else 1f
                fx(cam[0] + d[0] * h.dist, cam[1] + d[1] * h.dist, cam[2] + d[2] * h.dist, if (h.head) FX_HEAD else FX_HIT)
                anyHit = true; anyHead = anyHead || h.head
                if (h.enemy.hp <= 0 && h.enemy.alive) kill(h.enemy, h.head, shooter, weapon)
            }
        }
        return anyHit to anyHead
    }

    private fun fx(x: Float, y: Float, z: Float, kind: Int) { if (bursts.size < 64) bursts.add(floatArrayOf(x, y, z, kind.toFloat())) }

    private fun kill(e: Enemy, head: Boolean, by: Int = -1, w: WeaponType? = null) {
        e.deadFor = 0f; e.telegraph = -1f
        fx(e.x, floorY + e.type.height * 0.5f, e.z, FX_DEATH)
        if (!multiplayer && toSpawn.isEmpty() && enemies.none { it.alive }) { slowMo = 1.2f; events.add("final") }
        if (by != -1) { outHits.add(Triple(by, head, e.type.xp + if (head) 5 else 0)); return }
        events.add("kill")
        if (w != null) weaponKills[w] = (weaponKills[w] ?: 0) + 1
        kills++; if (head) headshots++; if (e.type.elite) eliteKills++
        addXp(e.type.xp + if (head) 5 else 0)
        if (RunPerk.LEECH in runPerks) hp = min(maxHp, hp + 10f * runPerks.count { it == RunPerk.LEECH })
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

    // ---- multiplayer (host runs enemies; clients send shots and show the host's enemies)
    var isClient = false
    var pvp = false
    val remotes = LinkedHashMap<Int, RemotePlayer>()
    val outShots = ArrayDeque<FloatArray>()            // client: ox,oy,oz,dx,dy,dz,weapon
    val outDamage = ArrayList<Pair<Int, Int>>()        // host: player id, damage
    val outHits = ArrayList<Triple<Int, Boolean, Int>>()  // host: player id, headshot, xp earned (0 = no kill)
    private var nextEnemyId = 1
    private val multiplayer get() = isClient || remotes.isNotEmpty()

    /** Host: a shot from a remote player, already in local coordinates. */
    fun remoteShot(id: Int, o: FloatArray, d: FloatArray, w: WeaponType) {
        if (floorY.isNaN()) return
        val (hit, head) = shoot(o, d, w, id)
        if (hit) outHits.add(Triple(id, head, 0))
    }

    /** Client: damage the host says we took. */
    fun takeHit(d: Int) { if (downTimer < 0f) hurt(d.toFloat()) }

    /** Client: the host confirmed our shot (and maybe a kill worth xp). */
    fun confirmHit(head: Boolean, xpGain: Int) {
        hitMarker = 0.18f; headMarker = head; events.add(if (head) "head" else "hit")
        if (xpGain > 0) { kills++; if (head) headshots++; events.add("kill"); addXp(xpGain) }
    }

    private fun nearestEnemy(x: Float, z: Float, range: Float): Enemy? =
        enemies.filter { it.alive }.minByOrNull { (it.x - x) * (it.x - x) + (it.z - z) * (it.z - z) }
            ?.takeIf { (it.x - x) * (it.x - x) + (it.z - z) * (it.z - z) < range * range }

    private fun autoHit(e: Enemy, dmg: Int) {
        e.hp -= dmg; e.hitFlash = 0.12f; e.stagger = 0.6f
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
            e.ease(dt)
            if (!e.alive) { e.deadFor += dt; if (e.deadFor > 1.2f) it.remove(); continue }
            if (e.type == EnemyType.BOSS && e.phase < 2 && e.hp < e.type.hp * (if (e.phase == 0) 0.66f else 0.33f)) {
                e.phase++; repeat(3) { toSpawn.add(EnemyType.GRUNT) }; spawnTimer = 0f
                say("The commander calls reinforcements!"); events.add("warn")
            }
            // Chase the nearest player (this phone or a remote one); keep the target during a wind-up.
            if (e.telegraph < 0f) {
                var bestD = if (downTimer < 0f) (cam[0] - e.x) * (cam[0] - e.x) + (cam[2] - e.z) * (cam[2] - e.z) else Float.MAX_VALUE
                e.targetId = -1
                for (r in remotes.values) if (r.alive) {
                    val d2 = (r.x - e.x) * (r.x - e.x) + (r.z - e.z) * (r.z - e.z)
                    if (d2 < bestD) { bestD = d2; e.targetId = r.id }
                }
            }
            val tr = remotes[e.targetId]
            val tx = tr?.x ?: cam[0]; val ty = tr?.y ?: cam[1]; val tz = tr?.z ?: cam[2]
            val dx = tx - e.x; val dz = tz - e.z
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
                    e.dodgeRefX = tx; e.dodgeRefY = ty; e.dodgeRefZ = tz
                    if (tr == null) events.add("warn")
                }
            } else {
                e.telegraph += dt
                if (e.telegraph >= e.type.windup + perks.telegraphBonus) {
                    e.telegraph = -1f
                    e.attackTimer = e.type.attackEvery * (0.8f + rng.nextFloat() * 0.4f)
                    // Dodge: step sideways 0.6 m or crouch 0.35 m during the wind-up.
                    val mx = tx - e.dodgeRefX; val mz = tz - e.dodgeRefZ
                    val dodged = sqrt(mx * mx + mz * mz) > 0.6f || e.dodgeRefY - ty > 0.35f
                    if (tr != null) { if (!dodged) outDamage.add(tr.id to e.type.damage) }
                    else if (dodged) say("Dodged!") else {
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

    private fun hurt(dmg: Float) {
        sinceHurt = 0f
        val absorbed = min(shield, dmg)
        var d = dmg
        if (absorbed > 0f) {
            shield -= absorbed; d -= absorbed; shieldFlash = 1f
            events.add(if (shield <= 0f) "shield_break" else "shield")
            if (d <= 0f) return
        }
        hp -= d; hurtFlash = 0.35f; events.add("hurt")
        if (hp <= 0f) { hp = 0f; downTimer = 4f; streak = 0; say("You're down"); save() }
    }

    private fun updateWaves(dt: Float, cam: FloatArray, fwd: FloatArray) {
        if (perkChoices != null) return   // the next wave waits while a perk is being picked
        if (toSpawn.isEmpty() && enemies.none { it.alive }) {
            if (waveBreak <= 0f) {
                if (wave > 0) { addXp(20 * wave); wavesCleared++; save() }
                if (mode == Mode.ZOMBIES && wave > 0) infection = max(0f, infection - 25f)
                if (mode == Mode.ZONE && wave >= zoneWaves) { addXp(if (eliteZone) 150 else 75); end("Zone cleared!"); return }
                wave++
                toSpawn = when (mode) {
                    Mode.ZOMBIES -> zombieRoster(wave)
                    Mode.ZONE -> waveRoster(wave + if (eliteZone) 2 else 0)
                    Mode.WAVES -> if (wave % 10 == 0) listOf(EnemyType.BOSS) + waveRoster(wave / 2) else waveRoster(wave)
                }.toMutableList()
                spawnTimer = 0f; waveBreak = 4f
                say("Wave $wave")
            } else {
                if (wave > 0 && waveBreak == 4f) {
                    say("Wave $wave cleared")
                    if (mode == Mode.WAVES && wave % 10 == 0 && !multiplayer) {
                        perkChoices = RunPerk.values().toList().shuffled(rng).take(3); events.add("perk_offer")
                    }
                }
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
        enemies.add(Enemy(t, cam[0] + sin(ang) * d, cam[2] + cos(ang) * d).also { it.id = nextEnemyId++; it.rising = RISE_SEC })
    }

    companion object {
        const val TELEGRAPH = 0.9f
        const val RISE_SEC = 1.6f
        const val SLOW = 0.3f
        const val SWAP_SEC = 0.4f
        const val FX_HIT = 0; const val FX_HEAD = 1; const val FX_DEATH = 2; const val FX_BLAST = 3
        private val ELITES = listOf(EnemyType.HEAVY, EnemyType.SNIPER, EnemyType.SHIELD, EnemyType.DRONE)
        fun waveRoster(wave: Int): List<EnemyType> {
            val n = 2 + wave
            val elites = wave / 3
            val rushers = if (wave >= 2) n / 3 else 0
            // Elite mix rotates with the wave: heavies first, then snipers, shields and drones.
            return List(elites) { ELITES[(wave / 3 + it - 1).coerceAtLeast(0) % ELITES.size] } + List(rushers) { EnemyType.RUSHER } +
                List(max(0, n - elites - rushers)) { EnemyType.GRUNT }
        }
        fun zombieRoster(wave: Int) = List(3 + wave * 2) { EnemyType.ZOMBIE }
    }
}

fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
fun norm(v: FloatArray): FloatArray { val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); return floatArrayOf(v[0] / l, v[1] / l, v[2] / l) }
