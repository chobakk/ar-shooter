package com.arshooter.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GameTest {
    private class MemStore(var level: Int = 1, var xp: Int = 0) : SaveStore {
        override fun load() = level to xp
        override fun save(level: Int, xp: Int) { this.level = level; this.xp = xp }
    }

    @Test fun rayHitsBodyAndHeadAndMisses() {
        val e = Enemy(EnemyType.GRUNT, 0f, -3f)
        e.yaw = 0f
        assertTrue(!rayHit(e, 0f, 0f, 0.7f, 0f, 0f, 0f, -1f)!!.head)               // torso
        assertTrue(rayHit(e, 0f, 0f, 1.58f, 0f, 0f, 0f, -1f)!!.head)               // head
        assertNull(rayHit(e, 0f, 1f, 0.7f, 0f, 0f, 0f, -1f))                       // 1 m to the side
        assertNull(rayHit(e, 0f, 0f, 0.7f, 0f, 0f, 0f, 1f))                        // shooting away
    }

    @Test fun rayHitsRotatedEnemy() {
        val e = Enemy(EnemyType.GRUNT, 3f, 0f)
        e.yaw = 1.2f
        assertNotNull(rayHit(e, 0f, 0f, 1.15f, 0f, 1f, 0f, 0f))
    }

    @Test fun killingGivesXpAndLevelsUnlockShotgun() {
        val store = MemStore(level = 7, xp = Progression.xpToNext(7) - 5)
        val g = Game(store, Random(1))
        g.floorY = 0f
        g.enemies.add(Enemy(EnemyType.GRUNT, 0f, -3f).also { it.hp = 1 })
        g.update(0.016f, floatArrayOf(0f, 1.15f, 0f), floatArrayOf(0f, 0f, -1f), true, 1)
        assertEquals(8, g.level)
        assertTrue(WeaponType.SHOTGUN in g.unlocked())
        assertTrue(g.slowMo > 0f && "final" in g.events)                        // last enemy down: slow motion
        assertTrue(g.bursts.any { it[3].toInt() == Game.FX_DEATH })               // and a death burst to draw
        g.save(); assertEquals(8, store.level)
    }

    @Test fun telegraphedAttackHurtsUnlessDodged() {
        val g = Game(MemStore(), Random(2)); g.floorY = 0f
        val e = Enemy(EnemyType.GRUNT, 0f, -3f).also { it.attackTimer = 0f }
        g.enemies.add(e); g.waveBreak = 99f
        val cam = floatArrayOf(0f, 1.5f, 0f); val fwd = floatArrayOf(1f, 0f, 0f)
        repeat(70) { g.update(0.016f, cam, fwd, false, 0) }
        assertTrue(g.hp + g.shield < g.maxHp + g.maxShield)
        val hp = g.hp + g.shield
        e.attackTimer = 0f
        g.update(0.016f, cam, fwd, false, 0)                       // wind-up starts
        val moved = floatArrayOf(1f, 1.5f, 0f)                      // step 1 m sideways
        repeat(70) { g.update(0.016f, moved, fwd, false, 0) }
        assertEquals(hp, g.hp + g.shield, 0.01f)
    }

    @Test fun shieldTakesHitsFirstAndRecharges() {
        val g = Game(MemStore(), Random(3)); g.floorY = 0f; g.waveBreak = 99f
        g.takeHit(30)
        assertEquals(g.maxHp, g.hp, 0.01f); assertEquals(g.maxShield - 30f, g.shield, 0.01f)
        g.takeHit(40)                                              // 20 left on the shield, 20 goes through
        assertEquals(g.maxHp - 20f, g.hp, 0.01f); assertTrue("shield_break" in g.events)
        repeat(300) { g.update(0.016f, floatArrayOf(0f, 1.5f, 0f), floatArrayOf(0f, 0f, -1f), false, 0) }
        assertEquals(g.maxShield, g.shield, 0.01f)
    }

    @Test fun swapTogglesSidearmAndBossOffersPerks() {
        val g = Game(MemStore(level = 10), Random(4)); g.floorY = 0f
        g.swapWeapon(); assertEquals(WeaponType.SIDEARM, g.weapon)
        g.swapWeapon(); assertEquals(WeaponType.RIFLE, g.weapon)
        g.nextPrimary(); assertTrue(g.weapon != WeaponType.RIFLE && g.weapon != WeaponType.SIDEARM)
        g.wave = 10; g.waveBreak = 4f
        g.update(0.016f, floatArrayOf(0f, 1.5f, 0f), floatArrayOf(0f, 0f, -1f), false, 0)
        assertEquals(3, g.perkChoices?.size)
        val mag = g.magOf(WeaponType.RIFLE)
        g.perkChoices = listOf(RunPerk.MAG); g.pickPerk(0)
        assertTrue(g.magOf(WeaponType.RIFLE) > mag); assertNull(g.perkChoices)
    }

    @Test fun wavesGrowAndBringElites() {
        assertEquals(3, Game.waveRoster(1).size)
        assertTrue(EnemyType.HEAVY in Game.waveRoster(3))
    }
}
