package com.arshooter.game

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// Everything outside a single fight: the GPS world, skills and daily missions. Pure Kotlin, unit tested.

enum class ZoneKind(val label: String) { ENEMY("Enemy zone"), ELITE("Elite zone"), LOOT("Loot crate") }

data class Zone(val id: String, val lat: Double, val lon: Double, val kind: ZoneKind) {
    val radiusM get() = if (kind == ZoneKind.LOOT) 20.0 else 30.0
}

/**
 * Zones are generated from GPS grid cells with a fixed seed, so every phone in the same area
 * sees the same zones with no server and no internet.
 */
object WorldGen {
    const val CELL_DEG = 0.0015              // about 165 m north-south
    private const val EARTH_M = 6_371_000.0

    fun zonesNear(lat: Double, lon: Double, radiusM: Double = 600.0): List<Zone> {
        val span = (radiusM / 111_000.0 / CELL_DEG).toInt() + 1
        val cx0 = floor(lat / CELL_DEG).toLong(); val cy0 = floor(lon / CELL_DEG).toLong()
        val out = ArrayList<Zone>()
        for (cx in cx0 - span..cx0 + span) for (cy in cy0 - span..cy0 + span) {
            val rng = Random(cx * 73_856_093L xor cy * 19_349_663L)
            repeat(rng.nextInt(3)) { i ->
                val zLat = (cx + 0.1 + rng.nextDouble() * 0.8) * CELL_DEG
                val zLon = (cy + 0.1 + rng.nextDouble() * 0.8) * CELL_DEG
                val r = rng.nextFloat()
                val kind = if (r < 0.6f) ZoneKind.ENEMY else if (r < 0.75f) ZoneKind.ELITE else ZoneKind.LOOT
                val z = Zone("$cx:$cy:$i", zLat, zLon, kind)
                if (distanceM(lat, lon, z.lat, z.lon) <= radiusM) out.add(z)
            }
        }
        return out.sortedBy { distanceM(lat, lon, it.lat, it.lon) }
    }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Degrees clockwise from north. */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2); val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2); val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }
}

/** Three trees, two skills each, three ranks per skill. One point per level. */
enum class Skill(val tree: String, val label: String, val desc: String) {
    QUICK_HANDS("Assault", "Quick hands", "Reload 5% faster per rank"),
    ELITE_HUNTER("Assault", "Elite hunter", "5% more damage to elites per rank"),
    TOUGH("Survival", "Tough", "5% more max health per rank"),
    MEDIC("Survival", "Medic", "Health starts coming back 1 s sooner per rank"),
    WIDE_RADAR("Recon", "Wide radar", "Mini radar sees 4 m further per rank"),
    EARLY_WARNING("Recon", "Early warning", "Enemy attacks wind up 0.1 s longer per rank (easier dodges)");

    companion object {
        const val MAX_RANK = 3
        fun pointsFor(level: Int) = level - 1
        fun perks(r: Map<Skill, Int>): Perks {
            fun k(s: Skill) = (r[s] ?: 0).coerceIn(0, MAX_RANK)
            return Perks(
                reloadMul = 1f - 0.05f * k(QUICK_HANDS), eliteDmgMul = 1f + 0.05f * k(ELITE_HUNTER),
                maxHpMul = 1f + 0.05f * k(TOUGH), regenDelay = 5f - k(MEDIC),
                telegraphBonus = 0.1f * k(EARLY_WARNING), radarRange = 8f + 4f * k(WIDE_RADAR),
            )
        }
    }
}

enum class Stat(val noun: String) { KILLS("enemies"), HEADSHOTS("headshots"), ELITES("elites"), WAVES("waves"), ZONES("zones"), CRATES("loot crates") }

data class Mission(val stat: Stat, val target: Int, val xp: Int) {
    val text get() = when (stat) {
        Stat.KILLS -> "Take down $target enemies"
        Stat.HEADSHOTS -> "Land $target headshot kills"
        Stat.ELITES -> "Take down $target elites"
        Stat.WAVES -> "Clear $target waves"
        Stat.ZONES -> "Clear $target enemy zones"
        Stat.CRATES -> "Open $target loot crates"
    }
}

object Daily {
    /** Three missions picked from the date, the same on every phone that day. dayNumber = days since 1970. */
    fun missions(dayNumber: Long): List<Mission> {
        val rng = Random(dayNumber * 2_654_435_761L)
        val pool = listOf(
            Mission(Stat.KILLS, 20 + rng.nextInt(3) * 10, 100), Mission(Stat.HEADSHOTS, 5 + rng.nextInt(6), 100),
            Mission(Stat.ELITES, 2 + rng.nextInt(3), 120), Mission(Stat.WAVES, 5 + rng.nextInt(6), 100),
            Mission(Stat.ZONES, 1 + rng.nextInt(2), 150), Mission(Stat.CRATES, 2 + rng.nextInt(3), 80),
        )
        return pool.shuffled(rng).take(3)
    }
}

/**
 * Privacy for online presence: other players only ever get a position snapped to a ~165 m grid,
 * and phones look each other up by ~1 km buckets (the 3x3 around you).
 */
object Presence {
    const val BUCKET_DEG = 0.01
    const val STALE_MS = 120_000L
    fun blur(v: Double) = (floor(v / WorldGen.CELL_DEG) + 0.5) * WorldGen.CELL_DEG
    fun bucket(lat: Double, lon: Double) = "${floor(lat / BUCKET_DEG).toLong()}_${floor(lon / BUCKET_DEG).toLong()}"
    fun bucketsAround(lat: Double, lon: Double): List<String> {
        val a = floor(lat / BUCKET_DEG).toLong(); val b = floor(lon / BUCKET_DEG).toLong()
        return (a - 1..a + 1).flatMap { x -> (b - 1..b + 1).map { y -> "${x}_$y" } }
    }
    /** Nicknames: letters, digits, space, _ and -, at most 16; anything else is dropped. */
    fun cleanName(s: String) = s.filter { it.isLetterOrDigit() || it == ' ' || it == '_' || it == '-' }.trim().take(16)
}
