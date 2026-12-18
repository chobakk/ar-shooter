package com.arshooter.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Reads the shipped model files the same way the phone does. */
class ModelTest {
    private fun asset(name: String) = File("src/main/assets/models/$name").readBytes()

    @Test fun halfFloats() {
        assertEquals(1f, halfToFloat(0x3C00.toShort()), 0f)
        assertEquals(-2f, halfToFloat(0xC000.toShort()), 0f)
        assertEquals(0.5f, halfToFloat(0x3800.toShort()), 0f)
    }

    @Test fun enemiesLoadWithTheirAnimations() {
        val anim = AnimSet(asset("skeleton.anim"))
        assertTrue(anim.joints <= AnimState.MAX_JOINTS)
        for (c in listOf("idle", "walk", "run", "shoot", "cast", "slash", "chop", "punch", "death", "spawn")) assertTrue(c, c in anim.clips)
        for (m in listOf("minion", "mage", "rogue", "warrior", "guard", "zombie")) {
            val mesh = MeshData(asset("skel_$m.mesh"))
            assertEquals(anim.joints, mesh.jointCount)
            assertTrue(mesh.png != null)
            assertTrue(mesh.vertexCount < 65536)
        }
        // The game scales enemies assuming the plain skeleton is REF_HEIGHT tall.
        assertEquals(Looks.REF_HEIGHT, MeshData(asset("skel_minion.mesh")).maxY, 0.15f)
    }

    @Test fun clipsLoopAndClamp() {
        val walk = AnimSet(asset("skeleton.anim")).clips.getValue("walk")
        val a = FloatArray(walk.joints * 12); val b = FloatArray(walk.joints * 12)
        walk.sample(0f, a); walk.sample(walk.duration * 3, b)       // looping clip wraps back to the start
        for (k in a.indices) assertEquals(a[k], b[k], 1e-3f)
        val death = AnimSet(asset("skeleton.anim")).clips.getValue("death")
        val c = FloatArray(death.joints * 12); val d = FloatArray(death.joints * 12)
        death.sample(death.duration, c); death.sample(death.duration + 5f, d)   // one-shot clip holds its last frame
        for (k in c.indices) assertEquals(c[k], d[k], 1e-6f)
    }

    @Test fun gunsAreStatic() {
        for (g in WeaponType.values().map { if (it == WeaponType.SIDEARM) "pistol" else it.name.lowercase() }) {
            val m = MeshData(asset("gun_$g.mesh"))
            assertEquals(1, m.jointCount)
            assertTrue(m.minZ < 0f && m.maxZ > 0f)
        }
    }

    @Test fun mul34ComposesTransforms() {
        val t = floatArrayOf(1f, 0f, 0f, 2f, 0f, 1f, 0f, 3f, 0f, 0f, 1f, 4f)   // translate (2,3,4)
        val out = FloatArray(12)
        mul34(t, 0, t, 0, out, 0)
        assertEquals(4f, out[3], 0f); assertEquals(6f, out[7], 0f); assertEquals(8f, out[11], 0f)
    }

    /** Loading Looks runs its static tables; a field used before it is declared is null here and crashed every fight start in 0.1.23. */
    @Test fun looksTablesInitialize() { Class.forName("com.arshooter.game.Looks") }
}
