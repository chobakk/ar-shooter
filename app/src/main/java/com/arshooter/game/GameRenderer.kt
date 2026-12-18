package com.arshooter.game

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.google.ar.core.Plane
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** What the on-screen HUD shows; built on the GL thread, read on the UI thread. */
data class Hud(
    val hp: Int, val ammo: Int, val mag: Int, val weapon: String, val reloading: Boolean,
    val level: Int, val xp: Int, val xpNext: Int, val wave: Int, val message: String,
    val hitMarker: Boolean, val head: Boolean, val hurt: Float,
    val left: Boolean, val right: Boolean, val warnLeft: Boolean, val warnRight: Boolean,
    val hint: String, val down: Boolean,
    val shield: Int, val shieldMax: Int, val shieldFlash: Float, val perks: List<String>, val primary: Boolean,
    val calibrating: Boolean, val calibStep: String, val calibProgress: Int, val floorReady: Boolean,
    val streak: String, val infection: Int, val radar: FloatArray, val radarRange: Float,
    val finished: Boolean, val result: String,
)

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

    // Floor calibration: the plane under the screen centre is the floor; after START it is locked and
    // only small refinements of its height are followed (smoothly), so enemies never hop.
    private var floorPlane: Plane? = null
    private var floorGuessed = false
    private var aimOk = false; private val aim = FloatArray(3)
    private var readyFor = 0f

    // First-person weapon motion (all springs, in camera space).
    private var swayYaw = 0f; private var swayPitch = 0f; private var prevYaw = Float.NaN; private var prevPitch = 0f
    private var moveSpeed = 0f; private var bobPhase = 0f; private var idleT = 0f
    private var kick = 0f; private var kickVel = 0f; private var frameDt = 0f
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
        frameDt = dt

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

            best = pickFloor(frame, cam)
            floorArea = best?.let { it.extentX * it.extentZ } ?: 0f
            best?.let { p ->
                val y = p.centerPose.ty()
                val f = game.floorY
                game.floorY = when {
                    f.isNaN() || floorGuessed -> { floorGuessed = false; y }
                    calibrating -> f + (y - f) * min(1f, dt * 6f)
                    abs(y - f) < 0.25f -> f + (y - f) * min(1f, dt * 1.5f)   // refinement of the same floor
                    else -> f                                              // a table or step: keep the locked floor
                }
            }
            // Skip = guess the floor from typical phone height; a real plane still replaces it later.
            if (skipRequested) {
                skipRequested = false
                if (game.floorY.isNaN()) { game.floorY = cam[1] - 1.35f; floorGuessed = true }
                calibrating = false
            }
            // Easy start: once a good floor is under the aim ring for a moment, start by itself (not in multiplayer,
            // where everyone must line up first).
            if (calibrating && mp == null && aimOk && floorArea >= FLOOR_TARGET_AREA) readyFor += dt else readyFor = 0f
            if (readyFor >= AUTO_START_SEC) { calibrating = false; readyFor = 0f }
            trackMotion(dt, cam, fwd)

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
            if (calibrating) { drawPlanes(s, best); drawAimRing() }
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
                ev == "shot" || ev == "shotgun" -> { kickVel += KICK[game.weapon] ?: 9f; if (ev == "shotgun") sfx.play(ev) else sfx.play(when (game.weapon) {
                    WeaponType.SIDEARM, WeaponType.SMG -> "pistol"
                    WeaponType.MARKSMAN, WeaponType.SNIPER -> "sniper"
                    WeaponType.LMG -> "lmg"
                    WeaponType.LAUNCHER -> "launcher"
                    else -> "rifle"
                }) }
                else -> sfx.play(ev)
            }
            activity.fx(ev)
            when (ev) { "shot", "shotgun" -> activity.buzz(15); "hurt" -> activity.buzz(120); "shield" -> activity.buzz(40); "shield_break" -> activity.buzz(90); "levelup" -> activity.buzz(60) }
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
                shield = game.shield.toInt(), shieldMax = game.maxShield.toInt(), shieldFlash = game.shieldFlash,
                perks = game.perkChoices?.map { it.label } ?: emptyList(), primary = game.weapon != WeaponType.SIDEARM,
                left = left, right = right, warnLeft = warnL, warnRight = warnR, hint = if (calibrating) "" else hint, down = game.downTimer >= 0f,
                calibrating = calibrating,
                calibStep = when {
                    mp != null && floorArea >= FLOOR_TARGET_AREA -> "Step 3 of 3\nFloor found! Stand at the same spot as the other players, face the same way, then tap START."
                    !tracking && !briefLoss -> "Step 1 of 3\nHold the phone up and move it slowly so it can see the room.\n$hint"
                    floorArea == 0f -> "Step 1 of 3\nPoint the phone at the floor, about two steps in front of you."
                    floorArea < FLOOR_TARGET_AREA -> "Step 2 of 3\nKeep the ring on the floor and slowly sweep left and right until the blue area is big."
                    !aimOk -> "Step 3 of 3\nFloor found! Point the ring at the floor, or tap START."
                    else -> "Step 3 of 3\nFloor locked! Starting in ${(AUTO_START_SEC - readyFor + 0.99f).toInt().coerceAtLeast(1)}…"
                },
                calibProgress = (floorArea / FLOOR_TARGET_AREA * 100).toInt().coerceAtMost(100),
                streak = game.earned.maxByOrNull { it.kills }?.let { "CALL ${it.label.uppercase()}" } ?: "",
                infection = if (game.mode == Mode.ZOMBIES) game.infection.toInt() else -1,
                radar = radarDots(), radarRange = if (game.radarLeft > 0f) 30f else game.perks.radarRange,
                finished = game.finished, result = game.result,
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

    private fun floorLike(p: Plane, cam: FloatArray) = p.trackingState == TrackingState.TRACKING &&
        p.type == Plane.Type.HORIZONTAL_UPWARD_FACING && p.subsumedBy == null && p.centerPose.ty() < cam[1] - 0.3f

    /**
     * The floor plane. While calibrating it is the plane under the screen centre (the aim ring), so the player
     * chooses it precisely; otherwise the locked one, followed through ARCore merging it into bigger planes.
     */
    private fun pickFloor(frame: Frame, cam: FloatArray): Plane? {
        var cur = floorPlane
        while (true) cur = cur?.subsumedBy ?: break   // ARCore merged it into a bigger plane
        aimOk = false
        if (calibrating) {
            for (hit in frame.hitTest(width / 2f, height / 2f)) {
                val p = hit.trackable as? Plane ?: continue
                if (!floorLike(p, cam) || !p.isPoseInPolygon(hit.hitPose)) continue
                aim[0] = hit.hitPose.tx(); aim[1] = hit.hitPose.ty(); aim[2] = hit.hitPose.tz()
                aimOk = true; cur = p; break
            }
        }
        if (cur == null || !floorLike(cur, cam)) {
            // Nothing aimed at yet, or the floor was lost: fall back to the biggest floor-like plane.
            cur = session?.getAllTrackables(Plane::class.java)?.filter { floorLike(it, cam) }?.maxByOrNull { it.extentX * it.extentZ }
        }
        floorPlane = cur
        return cur
    }

    /** Rotating ring where the screen centre meets the floor; turns green once the floor is good enough. */
    private fun drawAimRing() {
        if (!aimOk) return
        val ready = floorArea >= FLOOR_TARGET_AREA
        val t = System.nanoTime() / 1e9f
        val r = 0.17f + 0.015f * sin(t * 4f)
        val (cr, cg, cb) = if (ready) Triple(0.3f, 1f, 0.45f) else Triple(1f, 1f, 1f)
        GLES20.glDepthMask(false)
        for (k in 0 until 4) {
            Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, aim[0], aim[1] + 0.01f, aim[2])
            Matrix.rotateM(m, 0, t * 40f + k * 90f, 0f, 1f, 0f); Matrix.translateM(m, 0, 0f, 0f, r)
            Matrix.scaleM(m, 0, r * 1.1f, 0.008f, 0.02f)
            boxes.draw(m, viewProj, cr, cg, cb, 0.9f, 1.4f)
        }
        Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, aim[0], aim[1] + 0.01f, aim[2]); Matrix.scaleM(m, 0, 0.035f, 0.008f, 0.035f)
        boxes.draw(m, viewProj, cr, cg, cb, 0.9f, 1.4f)
        GLES20.glDepthMask(true)
    }

    /** Turn rate and walking speed, which drive the gun's sway and bob. */
    private fun trackMotion(dt: Float, cam: FloatArray, fwd: FloatArray) {
        if (dt <= 0f) return
        val yaw = atan2(fwd[0], -fwd[2]); val pitch = asin(fwd[1].coerceIn(-1f, 1f))
        if (!prevYaw.isNaN()) {
            var dy = yaw - prevYaw
            if (dy > Math.PI) dy -= (2 * Math.PI).toFloat() else if (dy < -Math.PI) dy += (2 * Math.PI).toFloat()
            val yawRate = Math.toDegrees((dy / dt).toDouble()).toFloat()
            val pitchRate = Math.toDegrees(((pitch - prevPitch) / dt).toDouble()).toFloat()
            val k = min(1f, dt * 10f)
            swayYaw += ((yawRate * 0.03f).coerceIn(-6f, 6f) - swayYaw) * k
            swayPitch += ((pitchRate * 0.03f).coerceIn(-5f, 5f) - swayPitch) * k
            val dx = cam[0] - lastCam[0]; val dz = cam[2] - lastCam[2]
            moveSpeed += ((sqrt(dx * dx + dz * dz) / dt).coerceAtMost(3f) - moveSpeed) * min(1f, dt * 5f)
        }
        prevYaw = yaw; prevPitch = pitch
        bobPhase += dt * moveSpeed * 7f
        idleT += dt
    }

    /** First-person weapon, drawn in camera space on top of everything. */
    private fun drawGun(light: Float) {
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        Matrix.setIdentityM(base, 0)
        val w = game.weapon
        // Recoil is a damped spring kicked by each shot: snaps back, settles without wobbling for long.
        val h = (frameDt / 2f).coerceAtMost(0.017f)
        repeat(2) { kickVel += (-260f * kick - 26f * kickVel) * h; kick += kickVel * h }
        val kk = kick.coerceIn(-0.3f, 1.2f)
        val rp = if (game.reloadLeft > 0f) (1f - game.reloadLeft / w.reloadSec).coerceIn(0f, 1f) else 0f
        val reload = sin(Math.PI * rp).toFloat().let { it * it * (3f - 2f * it) }   // smoothstep: eases in and out
        val sw = (game.swapLeft / Game.SWAP_SEC).let { it * it }                       // new gun rises, easing out
        val amp = (moveSpeed / 1.2f).coerceIn(0f, 1f)
        val bobX = sin(bobPhase) * 0.008f * amp
        val bobY = -abs(cos(bobPhase)) * 0.01f * amp + sin(idleT * 1.7f) * 0.0025f
        // Hold point from the camera's field of view, so the gun sits in the lower right on any phone:
        // 40 cm ahead it is 40% right of centre and halfway down.
        val holdX = 0.16f / proj[0]; val holdY = -0.2f / proj[5]
        Matrix.translateM(base, 0, holdX - swayYaw * 0.003f + bobX, holdY - swayPitch * 0.003f + bobY - sw * 0.22f - reload * 0.05f + kk * 0.01f, -0.26f + kk * 0.05f)
        Matrix.rotateM(base, 0, 6f + swayYaw, 0f, 1f, 0f)                    // angle the barrel toward the crosshair; lags turns
        Matrix.rotateM(base, 0, kk * 9f + reload * 35f - swayPitch - sw * 20f, 1f, 0f, 0f)
        Matrix.rotateM(base, 0, -reload * 15f - sw * 25f + bobX * 150f, 0f, 0f, 1f)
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
        Matrix.rotateM(base, 0, Math.toDegrees(e.drawYaw.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(base, 0, e.stagger * e.stagger * 12f, 1f, 0f, 0f)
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
        Matrix.rotateM(base, 0, Math.toDegrees(e.drawYaw.toDouble()).toFloat(), 0f, 1f, 0f)
        val frac = e.hp.toFloat() / e.type.hp
        System.arraycopy(base, 0, m, 0, 16)
        Matrix.translateM(m, 0, -0.3f + 0.3f * frac, top, 0f)
        Matrix.scaleM(m, 0, 0.6f * frac, 0.06f, 0.02f)
        boxes.draw(m, viewProj, 1f - frac, frac, 0.1f, 1f, 1.2f)
    }

    companion object {
        const val TRACKING_GRACE_NS = 1_000_000_000L
        const val FLOOR_TARGET_AREA = 1.2f   // square metres of floor seen before START unlocks
        const val AUTO_START_SEC = 2f        // floor held under the aim ring this long starts the fight
        /** Recoil spring impulse per shot: light for SMGs, heavy for shotguns and the launcher. */
        private val KICK = mapOf(
            WeaponType.SIDEARM to 10f, WeaponType.RIFLE to 7f, WeaponType.SMG to 5f, WeaponType.LMG to 6f,
            WeaponType.SHOTGUN to 20f, WeaponType.MARKSMAN to 14f, WeaponType.SNIPER to 18f, WeaponType.LAUNCHER to 22f,
        )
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
