package com.arshooter.game

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.min

/** What the on-screen HUD shows; built on the GL thread, read on the UI thread. */
data class Hud(
    val hp: Int, val ammo: Int, val mag: Int, val weapon: String, val reloading: Boolean,
    val level: Int, val xp: Int, val xpNext: Int, val wave: Int, val message: String,
    val hitMarker: Boolean, val head: Boolean, val hurt: Float,
    val left: Boolean, val right: Boolean, val warnLeft: Boolean, val warnRight: Boolean,
    val hint: String, val down: Boolean,
    val calibrating: Boolean, val calibStep: String, val calibProgress: Int, val floorReady: Boolean,
    val streak: String, val infection: Int, val radar: FloatArray, val radarRange: Float,
    val finished: Boolean, val result: String,
    val tags: List<Tag> = emptyList(),
)

/** A name tag over another player: screen position as 0..1 fractions. */
class Tag(val x: Float, val y: Float, val name: String, val hp: Int)

class GameRenderer(private val activity: MainActivity, private val game: Game, private val sfx: Sfx) : GLSurfaceView.Renderer {
    @Volatile var session: Session? = null
    @Volatile var triggerDown = false
    @Volatile var pressCount = 0

    private val bg = BackgroundRenderer()
    private val boxes = BoxRenderer()
    private val looks = Looks(activity, sfx)
    private val particles = Particles()
    private var width = 1; private var height = 1
    private var geometryDirty = true
    private var lastRotation = -1
    private var textureSession: Session? = null
    private var lastTs = 0L
    private var lastHud = 0L
    /** True while the guided floor calibration is showing; the game is paused meanwhile. */
    @Volatile var calibrating = true
    @Volatile var skipRequested = false
    /** Set when this fight is part of a multiplayer game. */
    var mp: MpLink? = null
    private var floorArea = 0f
    private var lostSince = 0L
    private var hasView = false
    private var light = 1f
    private val lastCam = FloatArray(3); private val lastFwd = floatArrayOf(0f, 0f, -1f)

    private val proj = FloatArray(16); private val view = FloatArray(16); private val viewProj = FloatArray(16)
    private val base = FloatArray(16); private val m = FloatArray(16)
    private val world = FloatArray(4); private val eye = FloatArray(4)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        bg.create(); boxes.create(); looks.create()
        textureSession = null
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h; geometryDirty = true
        GLES20.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (textureSession !== s) { s.setCameraTextureName(bg.textureId); textureSession = s }
        val rot = activity.displayRotation()
        if (geometryDirty || rot != lastRotation) { s.setDisplayGeometry(rot, width, height); geometryDirty = false; lastRotation = rot }

        val frame = try { s.update() } catch (e: CameraNotAvailableException) { return }
        bg.draw(frame)
        val dt = if (lastTs == 0L) 0f else ((frame.timestamp - lastTs) / 1e9f).coerceIn(0f, 0.1f)
        lastTs = frame.timestamp

        val camera = frame.camera
        var hint = ""
        var left = false; var right = false; var warnL = false; var warnR = false
        // ARCore drops tracking for a few frames now and then (fast turns, dim spots). Keep showing the
        // last view for up to a second instead of blinking the enemies, gun and hint on and off.
        val tracking = camera.trackingState == TrackingState.TRACKING
        if (tracking) lostSince = 0L else if (lostSince == 0L) lostSince = System.nanoTime()
        val briefLoss = !tracking && hasView && System.nanoTime() - lostSince < TRACKING_GRACE_NS
        var best: Plane? = null
        if (!tracking && !briefLoss) {
            hint = when (camera.trackingFailureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark here. Find more light."
                TrackingFailureReason.EXCESSIVE_MOTION -> "Moving too fast. Slow down."
                TrackingFailureReason.INSUFFICIENT_FEATURES -> "Point at a surface with more detail."
                else -> "Move your phone slowly to start tracking."
            }
        } else {
          if (tracking) {
            val pose = camera.displayOrientedPose
            val cam = floatArrayOf(pose.tx(), pose.ty(), pose.tz())
            val z = pose.zAxis
            val fwd = floatArrayOf(-z[0], -z[1], -z[2])

            // Floor = the biggest upward-facing plane well below the phone.
            var bestArea = 0f
            for (p in s.getAllTrackables(Plane::class.java)) {
                if (p.trackingState != TrackingState.TRACKING || p.type != Plane.Type.HORIZONTAL_UPWARD_FACING || p.subsumedBy != null) continue
                if (p.centerPose.ty() > cam[1] - 0.3f) continue
                val area = p.extentX * p.extentZ
                if (area > bestArea) { bestArea = area; best = p }
            }
            floorArea = bestArea
            if (best != null) game.floorY = best.centerPose.ty()
            // Skip = guess the floor from typical phone height; a real plane still replaces it later.
            if (skipRequested) { skipRequested = false; if (game.floorY.isNaN()) game.floorY = cam[1] - 1.35f; calibrating = false }

            if (!calibrating) {
                // Multiplayer: the pose where START was tapped lines this phone up with the others.
                mp?.let { if (it.align == null) it.align = Align.from(cam, fwd) }
                game.update(dt, cam, fwd, triggerDown, pressCount)
                mp?.step(dt, cam)
            }
            cam.copyInto(lastCam); fwd.copyInto(lastFwd)

            camera.getProjectionMatrix(proj, 0, 0.05f, 100f)
            camera.getViewMatrix(view, 0)
            Matrix.multiplyMM(viewProj, 0, proj, 0, view, 0)
            hasView = true
            light = (frame.lightEstimate.pixelIntensity * 2f).coerceIn(0.55f, 1.3f)
          }
            boxes.begin()
            if (calibrating) drawPlanes(s, best)
            val halfTan = 1f / proj[0]
            val animDt = if (tracking && !calibrating) dt * (if (game.slowMo > 0f) Game.SLOW else 1f) else 0f   // enemies freeze while the game is paused
            for (e in game.enemies) {
                if (looks.drawEnemy(e, game.floorY, animDt, viewProj, lastCam, lastFwd, light)) drawBars(e, looks.topOf(e) + 0.12f)
                else drawEnemy(e, light)
                if (!e.alive) continue
                world[0] = e.x; world[1] = game.floorY + 1f; world[2] = e.z; world[3] = 1f
                Matrix.multiplyMV(eye, 0, view, 0, world, 0)
                val onScreen = eye[2] < 0 && abs(eye[0] / -eye[2]) < halfTan * 0.9f
                if (!onScreen) {
                    if (eye[0] < 0) { left = true; if (e.telegraph >= 0) warnL = true } else { right = true; if (e.telegraph >= 0) warnR = true }
                }
            }
            looks.prune(game.enemies)
            while (game.bursts.isNotEmpty()) game.bursts.removeFirst().let { particles.burst(it[0], it[1], it[2], it[3].toInt()) }
            particles.draw(animDt, boxes, viewProj, game.floorY)
            drawStreakProps(light)
            drawPlayers(light)
            if (game.downTimer < 0f && !calibrating) drawGun(light)
        }

        while (game.events.isNotEmpty()) {
            val ev = game.events.removeFirst()
            when {
                ev == "warn" && looks.ready -> {}   // played from the attacker's position by Looks
                ev == "shot" -> sfx.play(when (game.weapon) {
                    WeaponType.SIDEARM, WeaponType.SMG -> "pistol"
                    WeaponType.MARKSMAN, WeaponType.SNIPER -> "sniper"
                    WeaponType.LMG -> "lmg"
                    WeaponType.LAUNCHER -> "launcher"
                    else -> "rifle"
                })
                else -> sfx.play(ev)
            }
            activity.fx(ev)
            when (ev) { "shot", "shotgun" -> activity.buzz(15); "hurt" -> activity.buzz(120); "levelup" -> activity.buzz(60) }
        }

        looks.announce(game)

        val now = System.nanoTime()
        if (now - lastHud > 33_000_000L) {
            lastHud = now
            val w = game.weapon
            activity.showHud(Hud(
                hp = game.hp.toInt(), ammo = game.ammo.getValue(w), mag = game.magOf(w), weapon = w.label, reloading = game.reloadLeft > 0f,
                level = game.level, xp = game.xp, xpNext = Progression.xpToNext(game.level), wave = game.wave,
                message = if (game.messageTime > 0f) game.message else "",
                hitMarker = game.hitMarker > 0f, head = game.headMarker, hurt = game.hurtFlash,
                left = left, right = right, warnLeft = warnL, warnRight = warnR, hint = if (calibrating) "" else hint, down = game.downTimer >= 0f,
                calibrating = calibrating,
                calibStep = when {
                    mp != null && floorArea >= FLOOR_TARGET_AREA -> "Step 3 of 3\nFloor found! Stand at the same spot as the other players, face the same way, then tap START."
                    !tracking && !briefLoss -> "Step 1 of 3\nHold the phone up and move it slowly so it can see the room.\n$hint"
                    floorArea == 0f -> "Step 1 of 3\nPoint the phone at the floor, about two steps in front of you."
                    floorArea < FLOOR_TARGET_AREA -> "Step 2 of 3\nSlowly sweep the phone left and right over the floor until the blue area is big."
                    else -> "Step 3 of 3\nFloor found! Tap START when you're ready."
                },
                calibProgress = (floorArea / FLOOR_TARGET_AREA * 100).toInt().coerceAtMost(100),
                streak = game.earned.maxByOrNull { it.kills }?.let { "CALL ${it.label.uppercase()}" } ?: "",
                infection = if (game.mode == Mode.ZOMBIES) game.infection.toInt() else -1,
                radar = radarDots(), radarRange = if (game.radarLeft > 0f) 30f else game.perks.radarRange,
                finished = game.finished, result = game.result, tags = tags(),
                floorReady = floorArea >= FLOOR_TARGET_AREA,
            ))
        }
    }

    /** Enemy positions relative to the phone's heading: x = right, y = ahead, in metres. */
    private fun radarDots(): FloatArray {
        val l = kotlin.math.sqrt(lastFwd[0] * lastFwd[0] + lastFwd[2] * lastFwd[2]).coerceAtLeast(1e-3f)
        val fx = lastFwd[0] / l; val fz = lastFwd[2] / l
        val alive = game.enemies.filter { it.alive }
        val out = FloatArray(alive.size * 2)
        alive.forEachIndexed { i, e ->
            val dx = e.x - lastCam[0]; val dz = e.z - lastCam[2]
            out[i * 2] = dx * -fz + dz * fx; out[i * 2 + 1] = dx * fx + dz * fz
        }
        return out
    }

    /** Other players in a multiplayer game, as simple blue figures. */
    private val tagV = FloatArray(4); private val tagS = FloatArray(4)
    private fun tags(): List<Tag> {
        if (game.floorY.isNaN() || !hasView) return emptyList()
        return game.remotes.values.mapNotNull { r ->
            tagV[0] = r.x; tagV[1] = maxOf(r.y, game.floorY + 0.8f) + 0.35f; tagV[2] = r.z; tagV[3] = 1f
            Matrix.multiplyMV(tagS, 0, viewProj, 0, tagV, 0)
            if (tagS[3] <= 0.1f) return@mapNotNull null
            val x = (tagS[0] / tagS[3] + 1f) / 2f; val y = (1f - tagS[1] / tagS[3]) / 2f
            if (x !in -0.1f..1.1f || y !in -0.1f..1.1f) null else Tag(x, y, r.name.ifEmpty { "Player ${r.id}" }, r.hp.toInt())
        }
    }

    private fun drawPlayers(light: Float) {
        if (game.floorY.isNaN()) return
        for (r in game.remotes.values) {
            val h = (r.y - game.floorY).coerceIn(0.8f, 2.2f)
            val (cr, cg, cb) = if (r.alive) Triple(0.2f, 0.55f, 1f) else Triple(0.4f, 0.4f, 0.4f)
            Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, r.x, game.floorY + (h - 0.2f) / 2, r.z); Matrix.scaleM(m, 0, 0.4f, h - 0.2f, 0.3f)
            boxes.draw(m, viewProj, cr, cg, cb, 1f, light)
            Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, r.x, game.floorY + h, r.z); Matrix.scaleM(m, 0, 0.22f, 0.22f, 0.22f)
            boxes.draw(m, viewProj, cr * 1.2f, cg * 1.2f, cb, 1f, light)
        }
    }

    /** Sentry turret where it was called in, and an attack drone circling overhead. */
    private fun drawStreakProps(light: Float) {
        if (game.floorY.isNaN()) return
        if (game.sentryLeft > 0f) {
            Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, game.sentryX, game.floorY + 0.35f, game.sentryZ); Matrix.scaleM(m, 0, 0.3f, 0.7f, 0.3f)
            boxes.draw(m, viewProj, 0.3f, 0.35f, 0.3f, 1f, light)
            Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, game.sentryX, game.floorY + 0.8f, game.sentryZ); Matrix.scaleM(m, 0, 0.12f, 0.12f, 0.5f)
            boxes.draw(m, viewProj, 0.1f, 0.1f, 0.1f, 1f, light)
        }
        if (game.droneLeft > 0f) {
            val t = System.nanoTime() / 1e9f
            Matrix.setIdentityM(m, 0)
            Matrix.translateM(m, 0, lastCam[0] + kotlin.math.cos(t) * 1.5f, game.floorY + 2.4f, lastCam[2] + kotlin.math.sin(t) * 1.5f)
            Matrix.scaleM(m, 0, 0.5f, 0.08f, 0.5f)
            boxes.draw(m, viewProj, 0.2f, 0.2f, 0.25f, 1f, light)
        }
    }

    /** Detected floor shown in blue during calibration (the chosen floor brighter). */
    private fun drawPlanes(s: Session, best: Plane?) {
        GLES20.glDepthMask(false)
        for (p in s.getAllTrackables(Plane::class.java)) {
            if (p.trackingState != TrackingState.TRACKING || p.type != Plane.Type.HORIZONTAL_UPWARD_FACING || p.subsumedBy != null) continue
            p.centerPose.toMatrix(m, 0)
            Matrix.scaleM(m, 0, p.extentX, 0.005f, p.extentZ)
            if (p == best) boxes.draw(m, viewProj, 0.2f, 0.7f, 1f, 0.45f, 1.2f) else boxes.draw(m, viewProj, 0.6f, 0.6f, 0.6f, 0.2f, 1f)
        }
        GLES20.glDepthMask(true)
    }

    /** First-person weapon, drawn in camera space on top of everything. */
    private fun drawGun(light: Float) {
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        Matrix.setIdentityM(base, 0)
        val w = game.weapon
        val reload = if (game.reloadLeft > 0f) kotlin.math.sin(Math.PI * game.reloadLeft / w.reloadSec).toFloat() else 0f
        // Hold point from the camera's field of view, so the gun sits in the lower right on any phone:
        // 40 cm ahead it is 40% right of centre and halfway down.
        val holdX = 0.16f / proj[0]; val holdY = -0.2f / proj[5]
        Matrix.translateM(base, 0, holdX, holdY - game.swapLeft * 0.4f - reload * 0.05f, -0.26f + game.recoil * 0.025f)
        Matrix.rotateM(base, 0, 6f, 0f, 1f, 0f)                         // angle the barrel toward the crosshair
        Matrix.rotateM(base, 0, game.recoil * 4f + reload * 35f, 1f, 0f, 0f)
        val modelTip = looks.drawGun(w, base, proj, light)
        if (modelTip == null) for (p in (GUNS[w] ?: GUNS.getValue(WeaponType.RIFLE))) {
            System.arraycopy(base, 0, m, 0, 16)
            Matrix.translateM(m, 0, p[0], p[1], p[2]); Matrix.scaleM(m, 0, p[3], p[4], p[5])
            boxes.draw(m, proj, p[6], p[6], p[6] * 1.05f, 1f, light)
        }
        if (game.recoil > 0.6f) {                                            // muzzle flash: a bright core and a spiky star
            val tip = modelTip ?: (GUNS[w] ?: GUNS.getValue(WeaponType.RIFLE)).minOf { it[2] - it[5] / 2 }
            val y = if (modelTip != null) -0.025f else 0.01f
            val size = if (w == WeaponType.SHOTGUN) 1.5f else 1f
            GLES20.glDepthMask(false)
            System.arraycopy(base, 0, m, 0, 16)
            Matrix.translateM(m, 0, 0f, y, tip - 0.03f); Matrix.scaleM(m, 0, 0.045f * size, 0.045f * size, 0.06f * size)
            boxes.draw(m, proj, 1f, 0.95f, 0.6f, 0.95f, 1.8f)
            val spin = (game.recoil * 977f) % 90f
            for (k in 0..1) {
                System.arraycopy(base, 0, m, 0, 16)
                Matrix.translateM(m, 0, 0f, y, tip - 0.05f); Matrix.rotateM(m, 0, spin + k * 45f, 0f, 0f, 1f)
                Matrix.scaleM(m, 0, 0.16f * size, 0.018f, 0.02f)
                boxes.draw(m, proj, 1f, 0.7f, 0.2f, 0.75f, 1.8f)
            }
            GLES20.glDepthMask(true)
        }
    }

    private fun drawEnemy(e: Enemy, light: Float) {
        Matrix.setIdentityM(base, 0)
        Matrix.translateM(base, 0, e.x, game.floorY, e.z)
        Matrix.rotateM(base, 0, Math.toDegrees(e.yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        var alpha = 1f
        if (!e.alive) {
            Matrix.rotateM(base, 0, min(e.deadFor * 200f, 90f), 1f, 0f, 0f)
            alpha = (1f - (e.deadFor - 0.7f) * 2f).coerceIn(0f, 1f)
        }
        val (r, g, b) = when (e.type) {
            EnemyType.GRUNT -> Triple(0.35f, 0.42f, 0.5f)
            EnemyType.RUSHER -> Triple(0.85f, 0.45f, 0.15f)
            EnemyType.HEAVY -> Triple(0.42f, 0.2f, 0.6f)
            EnemyType.ZOMBIE -> Triple(0.35f, 0.55f, 0.3f)
            EnemyType.SNIPER -> Triple(0.25f, 0.3f, 0.25f)
            EnemyType.SHIELD -> Triple(0.55f, 0.55f, 0.6f)
            EnemyType.DRONE -> Triple(0.2f, 0.2f, 0.25f)
            EnemyType.BOSS -> Triple(0.6f, 0.1f, 0.1f)
        }
        val blink = e.telegraph >= 0f && (e.telegraph * 10).toInt() % 2 == 0
        for (p in e.parts) {
            System.arraycopy(base, 0, m, 0, 16)
            Matrix.translateM(m, 0, p.cx, p.cy, p.cz)
            Matrix.scaleM(m, 0, p.sx, p.sy, p.sz)
            when {
                e.hitFlash > 0f -> boxes.draw(m, viewProj, 1f, 1f, 1f, alpha, 1.2f)
                blink -> boxes.draw(m, viewProj, 1f, 0.1f, 0.1f, alpha, 1.3f)
                p === e.parts.last() -> boxes.draw(m, viewProj, 0.1f, 0.1f, 0.1f, alpha, light)
                p.head -> boxes.draw(m, viewProj, r * 1.3f, g * 1.3f, b * 1.3f, alpha, light)
                else -> boxes.draw(m, viewProj, r, g, b, alpha, light)
            }
        }
        if (!e.alive) return
        if (e.type.elite) {
            // Glowing outline for elites.
            GLES20.glDepthMask(false)
            System.arraycopy(base, 0, m, 0, 16)
            Matrix.translateM(m, 0, 0f, e.type.height / 2, 0f)
            Matrix.scaleM(m, 0, 0.9f, e.type.height + 0.1f, 0.6f)
            val pulse = 0.18f + 0.1f * kotlin.math.sin(System.nanoTime() / 2e8).toFloat()
            boxes.draw(m, viewProj, 0.8f, 0.3f, 1f, pulse, 1.5f)
            GLES20.glDepthMask(true)
        }
        drawBars(e, e.type.height + 0.2f)
    }

    /** Health bar over a hurt enemy. */
    private fun drawBars(e: Enemy, top: Float) {
        if (!e.alive || e.hp >= e.type.hp) return
        Matrix.setIdentityM(base, 0)
        Matrix.translateM(base, 0, e.x, game.floorY, e.z)
        Matrix.rotateM(base, 0, Math.toDegrees(e.yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        val frac = e.hp.toFloat() / e.type.hp
        System.arraycopy(base, 0, m, 0, 16)
        Matrix.translateM(m, 0, -0.3f + 0.3f * frac, top, 0f)
        Matrix.scaleM(m, 0, 0.6f * frac, 0.06f, 0.02f)
        boxes.draw(m, viewProj, 1f - frac, frac, 0.1f, 1f, 1.2f)
    }

    companion object {
        const val TRACKING_GRACE_NS = 1_000_000_000L
        const val FLOOR_TARGET_AREA = 1.5f   // square metres of floor seen before START unlocks
        // Gun parts in camera space: centre x,y,z, size x,y,z, grey level. Original blocky shapes, not real-world models.
        private val GUNS = mapOf(
            WeaponType.RIFLE to listOf(
                floatArrayOf(0f, 0f, 0f, 0.04f, 0.05f, 0.22f, 0.22f),        // receiver
                floatArrayOf(0f, 0.01f, -0.17f, 0.016f, 0.016f, 0.14f, 0.12f), // barrel
                floatArrayOf(0f, -0.05f, -0.03f, 0.026f, 0.07f, 0.035f, 0.15f), // magazine
                floatArrayOf(0f, -0.01f, 0.14f, 0.035f, 0.05f, 0.08f, 0.3f),   // stock
                floatArrayOf(0f, 0.035f, 0f, 0.016f, 0.016f, 0.05f, 0.1f),     // sight
            ),
            WeaponType.SIDEARM to listOf(
                floatArrayOf(0f, 0f, 0f, 0.03f, 0.035f, 0.13f, 0.2f),         // slide
                floatArrayOf(0f, -0.05f, 0.04f, 0.028f, 0.07f, 0.035f, 0.12f), // grip
            ),
            WeaponType.SHOTGUN to listOf(
                floatArrayOf(0f, 0f, 0f, 0.045f, 0.05f, 0.18f, 0.25f),        // receiver
                floatArrayOf(0f, 0.012f, -0.18f, 0.022f, 0.022f, 0.2f, 0.1f),  // barrel
                floatArrayOf(0f, -0.018f, -0.15f, 0.035f, 0.03f, 0.1f, 0.4f),  // pump
                floatArrayOf(0f, -0.015f, 0.14f, 0.035f, 0.055f, 0.1f, 0.35f), // stock
            ),
        )
    }
}
