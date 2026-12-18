package com.arshooter.game

import android.content.Context
import android.opengl.Matrix
import java.util.IdentityHashMap
import kotlin.math.sqrt

/**
 * The 3D look of the fight: animated skeleton enemies (KayKit, CC0), first-person guns (Quaternius, CC0),
 * and the sounds that come from a place in the room (spawns, footsteps, attack wind-ups), panned left/right.
 * Everything here is visual or audio only; the game rules and hit boxes stay in Game.kt.
 * Runs on the GL thread.
 */
class Looks(private val ctx: Context, private val sfx: Sfx) {
    private val models = ModelRenderer()
    private lateinit var anims: AnimSet
    private val meshes = HashMap<String, GpuMesh>()
    private val states = IdentityHashMap<Enemy, AnimState>()
    private val pose = FloatArray(AnimState.MAX_JOINTS * 12)
    private val palette = FloatArray(AnimState.MAX_JOINTS * 12)
    private val m = FloatArray(16)
    private val tint = FloatArray(4); private val flash = FloatArray(4); private val rim = FloatArray(4)
    var ready = false; private set
    private var lastWave = 0; private var wasDown = false; private var lastMessage = ""

    private class Look(
        val mesh: String, val attack: String, val move: String,
        val tint: FloatArray = ModelRenderer.ONE, val rim: FloatArray = PURPLE,   // rim glow marks elites
    )

    /** Call from onSurfaceCreated; GL objects die with the context, so this reloads every time. */
    fun create() {
        ready = false; meshes.clear(); states.clear()
        try {
            models.create()
            anims = AnimSet(ctx.assets.open("models/skeleton.anim").use { it.readBytes() })
            for (f in ctx.assets.list("models").orEmpty().filter { it.endsWith(".mesh") })
                meshes[f.removeSuffix(".mesh")] = models.upload(MeshData(ctx.assets.open("models/$f").use { it.readBytes() }))
            ready = true
        } catch (e: Throwable) {   // incl. OutOfMemoryError: never let art loading end the fight
            android.util.Log.e("Looks", "3D models failed to load, falling back to boxes", e)
        }
    }

    private fun lookFor(e: Enemy): Look? = when (e.type) {
        // Two kinds of grunt so a wave isn't all the same face.
        EnemyType.GRUNT -> if (System.identityHashCode(e) % 2 == 0) MINION else MAGE
        EnemyType.RUSHER -> ROGUE
        EnemyType.HEAVY -> WARRIOR
        EnemyType.ZOMBIE -> ZOMBIE
        EnemyType.SNIPER -> SNIPER
        EnemyType.SHIELD -> GUARD
        EnemyType.BOSS -> BOSS
        EnemyType.DRONE -> null   // no flying model yet: drawn as boxes
    }

    /** Wave and player-down announcements. */
    fun announce(game: Game) {
        if (game.wave > lastWave && game.wave > 0) sfx.play("wave")
        lastWave = game.wave
        val down = game.downTimer >= 0f
        if (down && !wasDown) sfx.play("down")
        wasDown = down
        if (game.message != lastMessage && game.message.endsWith("cleared")) sfx.play("cleared")
        lastMessage = game.message
    }

    /** Draws one enemy as an animated model. Returns false when models are unavailable (caller draws boxes). */
    fun drawEnemy(e: Enemy, floorY: Float, dt: Float, viewProj: FloatArray, cam: FloatArray, fwd: FloatArray, light: Float): Boolean =
        ready && try { enemy(e, floorY, dt, viewProj, cam, fwd, light) } catch (x: Throwable) { off(x); false }

    fun drawGun(w: WeaponType, base: FloatArray, proj: FloatArray, light: Float): Float? =
        if (!ready) null else try { gun(w, base, proj, light) } catch (x: Throwable) { off(x); null }

    /** A bug in the 3D path must not end the fight: log it and fall back to boxes. */
    private fun off(x: Throwable) { ready = false; android.util.Log.e("Looks", "3D drawing failed, using boxes", x) }

    private fun enemy(e: Enemy, floorY: Float, dt: Float, viewProj: FloatArray, cam: FloatArray, fwd: FloatArray, light: Float): Boolean {
        val look = lookFor(e) ?: return false
        val mesh = meshes[look.mesh] ?: return false
        val st = states.getOrPut(e) { AnimState() }
        val first = st.lastX.isNaN()

        // How fast it is moving, from its position change (smoothed so walk/idle doesn't flicker).
        if (!first && dt > 0f) {
            val dx = e.x - st.lastX; val dz = e.z - st.lastZ
            st.moveSpeed += (sqrt(dx * dx + dz * dz) / dt - st.moveSpeed) * (dt * 8f).coerceAtMost(1f)
        }
        st.lastX = e.x; st.lastZ = e.z; st.age += dt

        // Where it is relative to the player, for panning its sounds.
        val rx = e.x - cam[0]; val rz = e.z - cam[2]
        val dist = sqrt(rx * rx + rz * rz).coerceAtLeast(0.3f)
        val fl = sqrt(fwd[0] * fwd[0] + fwd[2] * fwd[2]).coerceAtLeast(1e-3f)
        val pan = ((rx * -fwd[2] + rz * fwd[0]) / fl / dist).coerceIn(-1f, 1f)
        val near = (2.5f / dist).coerceIn(0.25f, 1f)

        val c = anims.clips
        when {
            !e.alive -> st.play(c.getValue("death"), 2f)
            e.rising > 0f -> {
                val spawn = c.getValue("spawn")
                if (first) { st.play(spawn, spawn.duration / Game.RISE_SEC); sfx.play("spawn", near, pan) }
            }
            e.telegraph >= 0f -> {
                val atk = c.getValue(look.attack)
                if (!st.attacking) { st.play(atk, atk.duration / (e.type.windup + 0.35f), restart = true); sfx.play("warn", near, pan) }
            }
            st.moveSpeed > 0.08f -> {
                val clip = c.getValue(look.move)
                st.play(clip, (st.moveSpeed / if (look.move == "run") 1.1f else 0.45f).coerceIn(0.6f, 1.8f))
                st.stepTimer -= dt
                if (st.stepTimer <= 0f) { st.stepTimer = if (look.move == "run") 0.3f else 0.5f; sfx.play("step", near * 0.8f, pan) }
            }
            else -> st.play(c.getValue("idle"))
        }
        st.attacking = e.alive && e.telegraph >= 0f
        st.advance(dt)
        st.pose(pose)
        val j = mesh.data.jointCount
        for (k in 0 until j) mul34(pose, k * 12, mesh.data.inverseBind, k * 12, palette, k * 12)

        val s = e.type.height / REF_HEIGHT
        Matrix.setIdentityM(m, 0)
        Matrix.translateM(m, 0, e.x, floorY, e.z)
        Matrix.rotateM(m, 0, Math.toDegrees(e.drawYaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(m, 0, e.stagger * e.stagger * 12f, 1f, 0f, 0f)   // flinch: lean back from the hit, easing out
        Matrix.scaleM(m, 0, s, s, s)

        look.tint.copyInto(tint)
        tint[3] = if (e.alive) 1f else (1f - (e.deadFor - 0.7f) * 2f).coerceIn(0f, 1f)
        flash.fill(0f); rim.fill(0f)
        when {
            e.hitFlash > 0f -> { flash[0] = 1f; flash[1] = 1f; flash[2] = 1f; flash[3] = 0.55f }
            e.telegraph >= 0f && (e.telegraph * 10).toInt() % 2 == 0 -> { flash[0] = 1f; flash[1] = 0.12f; flash[2] = 0.08f; flash[3] = 0.4f }
        }
        if (e.type.elite && e.alive) {
            look.rim.copyInto(rim)
            rim[3] = 0.9f + 0.5f * kotlin.math.sin(System.nanoTime() / 2e8).toFloat()
        }
        models.draw(mesh, m, viewProj, cam, palette, light, tint, flash, rim)
        return true
    }

    /** Height of the model's top in metres above the floor (for the health bar). */
    fun topOf(e: Enemy): Float {
        val mesh = lookFor(e)?.let { meshes[it.mesh] } ?: return e.type.height
        return mesh.data.maxY * e.type.height / REF_HEIGHT
    }

    /** Forget enemies that are gone, so their state doesn't pile up. */
    fun prune(alive: Collection<Enemy>) { states.keys.retainAll(alive.toSet()) }

    /**
     * First-person gun in camera space (base = the gun's hold transform). Returns the muzzle z in base space
     * for the flash, or null when the model is missing.
     */
    private fun gun(w: WeaponType, base: FloatArray, proj: FloatArray, light: Float): Float? {
        val mesh = meshes[GUN[w] ?: "gun_rifle"] ?: return null
        // Rear end of the gun sits a little in front of the base point; pistols are held further out.
        val back = if (w == WeaponType.SIDEARM) -0.06f else 0.17f
        val off = back - mesh.data.maxZ
        System.arraycopy(base, 0, m, 0, 16)
        Matrix.translateM(m, 0, 0f, 0f, off)
        rim[0] = 0.7f; rim[1] = 0.75f; rim[2] = 0.8f; rim[3] = 0.25f
        models.draw(mesh, m, proj, ZERO, null, light, ModelRenderer.ONE, ModelRenderer.NONE, rim)
        return off + mesh.data.minZ
    }

    companion object {
        /** Height of the skeleton models (top of the skull, standing) in model units; the game scales to EnemyType.height. */
        const val REF_HEIGHT = 2.1f
        // Must come before the Looks below: they use it as their default rim during static init.
        private val PURPLE = floatArrayOf(0.8f, 0.3f, 1f, 0f)
        private val MINION = Look("skel_minion", "shoot", "walk")
        private val MAGE = Look("skel_mage", "cast", "walk")
        private val ROGUE = Look("skel_rogue", "slash", "run")
        private val WARRIOR = Look("skel_warrior", "chop", "walk")
        private val ZOMBIE = Look("skel_zombie", "punch", "walk", floatArrayOf(0.6f, 1f, 0.55f, 1f))
        private val SNIPER = Look("skel_minion", "shoot", "walk", floatArrayOf(0.7f, 0.75f, 0.85f, 1f), floatArrayOf(1f, 0.45f, 0.1f, 0f))
        private val GUARD = Look("skel_guard", "slash", "walk", ModelRenderer.ONE, floatArrayOf(0.3f, 0.6f, 1f, 0f))
        private val BOSS = Look("skel_warrior", "chop", "walk", floatArrayOf(1f, 0.8f, 0.75f, 1f), floatArrayOf(1f, 0.1f, 0.05f, 0f))
        private val GUN = mapOf(
            WeaponType.RIFLE to "gun_rifle", WeaponType.SIDEARM to "gun_pistol", WeaponType.SHOTGUN to "gun_shotgun",
            WeaponType.SMG to "gun_smg", WeaponType.MARKSMAN to "gun_marksman", WeaponType.SNIPER to "gun_sniper",
            WeaponType.LMG to "gun_lmg", WeaponType.LAUNCHER to "gun_launcher",
        )
        private val ZERO = FloatArray(3)
    }
}
