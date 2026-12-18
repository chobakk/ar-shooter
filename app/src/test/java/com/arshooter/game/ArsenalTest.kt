package com.arshooter.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ArsenalTest {
    private class Store(val l: Int) : SaveStore { override fun load() = l to 0; override fun save(level: Int, xp: Int) {} }
    private val cam = floatArrayOf(0f, 1.15f, 0f); private val fwd = floatArrayOf(0f, 0f, -1f)

    @Test fun launcherSplashesNearbyEnemies() {
        val g = Game(Store(30), Random(1)); g.floorY = 0f; g.waveBreak = 99f
        g.weapon = WeaponType.LAUNCHER
        val a = Enemy(EnemyType.GRUNT, 0f, -4f); val b = Enemy(EnemyType.GRUNT, 1.2f, -4f); val far = Enemy(EnemyType.GRUNT, 6f, -4f)
        g.enemies += listOf(a, b, far)
        g.update(0.016f, cam, fwd, true, 1)
        assertTrue(!a.alive && !b.alive); assertTrue(far.alive)
        assertEquals(2, g.weaponKills[WeaponType.LAUNCHER])
    }

    @Test fun shieldBlocksFrontalBodyShots() {
        val g = Game(Store(1), Random(2)); g.floorY = 0f; g.waveBreak = 99f
        val s = Enemy(EnemyType.SHIELD, 0f, -4f)
        g.enemies.add(s)
        g.update(0.016f, cam, fwd, false, 0)        // it turns to face the player
        g.weapon = WeaponType.SIDEARM
        g.update(0.016f, floatArrayOf(0f, 0.75f, 0f), fwd, false, 1)   // chest height (the skeleton's skull starts ~1 m up)
        assertTrue(s.hp > EnemyType.SHIELD.hp - 10)
    }

    @Test fun bossCallsReinforcementsTwice() {
        val g = Game(Store(1), Random(3)); g.floorY = 0f; g.waveBreak = 99f
        val boss = Enemy(EnemyType.BOSS, 0f, -5f); g.enemies.add(boss)
        boss.hp = 900; g.update(0.016f, cam, fwd, false, 0)
        boss.hp = 400; g.update(0.016f, cam, fwd, false, 0)
        boss.hp = 300; g.update(0.016f, cam, fwd, false, 0)
        assertEquals(2, boss.phase)
    }

    @Test fun extendedMagAndElitesRotate() {
        val g = Game(Store(1), attachments = mapOf(WeaponType.RIFLE to Attachment.EXT_MAG))
        assertEquals(45, g.magOf(WeaponType.RIFLE)); assertEquals(45, g.ammo[WeaponType.RIFLE])
        assertTrue(EnemyType.SNIPER in Game.waveRoster(6) || EnemyType.SHIELD in Game.waveRoster(6))
        assertEquals(30, Progression.MAX_LEVEL)
    }
}
