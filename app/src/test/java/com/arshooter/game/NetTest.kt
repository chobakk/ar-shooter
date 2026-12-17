package com.arshooter.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class NetTest {
    private class MemStore : SaveStore { override fun load() = 1 to 0; override fun save(level: Int, xp: Int) {} }

    @Test fun alignRoundTripAndForwardIsPlusZ() {
        val a = Align.from(floatArrayOf(2f, 1.4f, -3f), floatArrayOf(0.6f, 0f, 0.8f))
        val (sx, sz) = a.toShared(5f, 7f)
        val (lx, lz) = a.toLocal(sx, sz)
        assertEquals(5f, lx, 1e-4f); assertEquals(7f, lz, 1e-4f)
        val (fx, fz) = a.dirToShared(0.6f, 0.8f)
        assertEquals(0f, fx, 1e-4f); assertEquals(1f, fz, 1e-4f)
        assertEquals(0.3f, a.yawToShared(a.yawToLocal(0.3f)), 1e-5f)
    }

    @Test fun twoPhonesStandingTogetherAgreeOnPositions() {
        // Phone A and B stand at the same spot facing the same way, but their own AR worlds differ.
        val a = Align.from(floatArrayOf(0f, 1.5f, 0f), floatArrayOf(0f, 0f, 1f))
        val b = Align.from(floatArrayOf(10f, 1.5f, 4f), floatArrayOf(1f, 0f, 0f))
        // A point 2 m ahead of both players:
        val shared = a.toShared(0f, 2f)
        val (bx, bz) = b.toLocal(shared.first, shared.second)
        assertEquals(12f, bx, 1e-4f); assertEquals(4f, bz, 1e-4f)
    }

    @Test fun hostResolvesRemoteShotsAndCreditsKills() {
        val g = Game(MemStore(), Random(5)); g.floorY = 0f
        val e = Enemy(EnemyType.GRUNT, 0f, -3f).also { it.hp = 10; it.id = 7 }
        g.enemies.add(e)
        g.remoteShot(2, floatArrayOf(0f, 1.15f, 0f), floatArrayOf(0f, 0f, -1f), WeaponType.SIDEARM)
        assertTrue(!e.alive)
        assertTrue(g.outHits.any { it.first == 2 && it.third > 0 })
        assertEquals(1, g.level); assertEquals(0, g.xp)      // the host doesn't get the remote player's XP
    }

    @Test fun enemiesChaseAndHitTheNearestRemotePlayer() {
        val g = Game(MemStore(), Random(6)); g.floorY = 0f; g.waveBreak = 99f
        g.remotes[3] = RemotePlayer(3).apply { x = 0f; y = 1.5f; z = -5f }
        val e = Enemy(EnemyType.GRUNT, 0f, -8f).also { it.attackTimer = 0f }
        g.enemies.add(e)
        repeat(80) { g.update(0.016f, floatArrayOf(0f, 1.5f, 0f), floatArrayOf(0f, 0f, -1f), false, 0) }
        assertEquals(3, e.targetId)
        assertTrue(g.outDamage.any { it.first == 3 })
        assertEquals(g.maxHp, g.hp, 0.01f)
    }

    @Test fun pvpShotHitsAPlayerInTheWay() {
        val g = Game(MemStore(), Random(7)); g.floorY = 0f; g.pvp = true
        g.remotes[1] = RemotePlayer(1).apply { x = 0f; y = 1.5f; z = -2f }
        g.enemies.add(Enemy(EnemyType.GRUNT, 0f, -5f))
        g.remoteShot(2, floatArrayOf(0f, 1.2f, 0f), floatArrayOf(0f, 0f, -1f), WeaponType.RIFLE)
        assertTrue(g.outDamage.any { it.first == 1 })
    }

    @Test fun clientSendsShotsInsteadOfHitTesting() {
        val g = Game(MemStore(), Random(8)); g.floorY = 0f; g.isClient = true
        g.enemies.add(Enemy(EnemyType.GRUNT, 0f, -3f).also { it.hp = 1 })
        g.update(0.016f, floatArrayOf(0f, 1.15f, 0f), floatArrayOf(0f, 0f, -1f), true, 1)
        assertEquals(1, g.outShots.size)
        assertEquals(1, g.enemies[0].hp)
    }
}
