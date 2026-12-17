package com.arshooter.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MetaTest {
    private class MemStore : SaveStore { override fun load() = 1 to 0; override fun save(level: Int, xp: Int) {} }

    @Test fun zonesAreTheSameOnEveryPhoneAndNearby() {
        val a = WorldGen.zonesNear(51.5007, -0.1246)
        val b = WorldGen.zonesNear(51.5007, -0.1246)
        assertEquals(a, b)
        assertTrue(a.isNotEmpty())
        assertTrue(a.all { WorldGen.distanceM(51.5007, -0.1246, it.lat, it.lon) <= 600.0 })
    }

    @Test fun distanceAndBearing() {
        assertEquals(111_195.0, WorldGen.distanceM(0.0, 0.0, 1.0, 0.0), 200.0)
        assertEquals(90.0, WorldGen.bearingDeg(0.0, 0.0, 0.0, 1.0), 0.5)
    }

    @Test fun skillsCapAt15Percent() {
        val p = Skill.perks(mapOf(Skill.TOUGH to 9, Skill.QUICK_HANDS to 2))
        assertEquals(1.15f, p.maxHpMul, 1e-4f)
        assertEquals(0.9f, p.reloadMul, 1e-4f)
    }

    @Test fun dailyMissionsStableForADay() {
        assertEquals(Daily.missions(20_000), Daily.missions(20_000))
        assertEquals(3, Daily.missions(20_000).map { it.stat }.toSet().size)
    }

    @Test fun killstreakEarnedAndAirstrikeClearsWave() {
        val g = Game(MemStore(), Random(3)); g.floorY = 0f; g.waveBreak = 99f
        val cam = floatArrayOf(0f, 1.15f, 0f); val fwd = floatArrayOf(0f, 0f, -1f)
        var press = 0
        repeat(3) { g.enemies.add(Enemy(EnemyType.GRUNT, 0f, -3f).also { it.hp = 1 }); g.update(0.5f, cam, fwd, true, ++press) }
        assertTrue(Streak.RADAR in g.earned)
        repeat(2) { g.enemies.add(Enemy(EnemyType.GRUNT, 0f, -3f).also { it.hp = 1 }); g.update(0.5f, cam, fwd, true, ++press) }
        assertTrue(Streak.SENTRY in g.earned)
        g.enemies.add(Enemy(EnemyType.GRUNT, 5f, 5f)); g.enemies.add(Enemy(EnemyType.HEAVY, -5f, 5f))
        g.earned.add(Streak.AIRSTRIKE); g.callStreak()
        assertTrue(g.enemies.first { it.type == EnemyType.GRUNT && it.x == 5f }.hp <= 0)
        assertEquals(60, g.enemies.first { it.type == EnemyType.HEAVY }.hp)
    }

    @Test fun zoneModeFinishesAfterItsWaves() {
        val g = Game(MemStore(), Random(4), mode = Mode.ZONE, zoneWaves = 1)
        g.floorY = 0f; g.waveBreak = 0f
        val cam = floatArrayOf(0f, 1.5f, 0f); val fwd = floatArrayOf(0f, 0f, -1f)
        g.update(0.016f, cam, fwd, false, 0)          // wave 1 starts
        assertEquals(1, g.wave)
        g.enemies.clear(); repeat(20) { g.update(0.5f, cam, fwd, false, 0) }   // spawns, then we wipe them
        g.enemies.clear(); repeat(20) { g.update(0.5f, cam, fwd, false, 0) }
        assertTrue(g.finished)
    }
}
