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
)

class GameRenderer(private val activity: MainActivity, private val game: Game, private val sfx: Sfx) : GLSurfaceView.Renderer {
    @Volatile var session: Session? = null
    @Volatile var triggerDown = false
    @Volatile var pressCount = 0

    private val bg = BackgroundRenderer()
    private val boxes = BoxRenderer()
    private var width = 1; private var height = 1
    private var geometryDirty = true
    private var lastRotation = -1
    private var textureSession: Session? = null
    private var lastTs = 0L
    private var lastHud = 0L

    private val proj = FloatArray(16); private val view = FloatArray(16); private val viewProj = FloatArray(16)
    private val base = FloatArray(16); private val m = FloatArray(16)
    private val world = FloatArray(4); private val eye = FloatArray(4)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        bg.create(); boxes.create()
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
        if (camera.trackingState != TrackingState.TRACKING) {
            hint = when (camera.trackingFailureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark here. Find more light."
                TrackingFailureReason.EXCESSIVE_MOTION -> "Moving too fast. Slow down."
                TrackingFailureReason.INSUFFICIENT_FEATURES -> "Point at a surface with more detail."
                else -> "Move your phone slowly to start tracking."
            }
        } else {
            val pose = camera.displayOrientedPose
            val cam = floatArrayOf(pose.tx(), pose.ty(), pose.tz())
            val z = pose.zAxis
            val fwd = floatArrayOf(-z[0], -z[1], -z[2])

            // Floor = the biggest upward-facing plane well below the phone.
            var best: Plane? = null; var bestArea = 0f
            for (p in s.getAllTrackables(Plane::class.java)) {
                if (p.trackingState != TrackingState.TRACKING || p.type != Plane.Type.HORIZONTAL_UPWARD_FACING || p.subsumedBy != null) continue
                if (p.centerPose.ty() > cam[1] - 0.6f) continue
                val area = p.extentX * p.extentZ
                if (area > bestArea) { bestArea = area; best = p }
            }
            best?.let { game.floorY = it.centerPose.ty() }
            if (game.floorY.isNaN()) hint = "Point at the floor and move the phone slowly to find it."

            game.update(dt, cam, fwd, triggerDown, pressCount)

            camera.getProjectionMatrix(proj, 0, 0.05f, 100f)
            camera.getViewMatrix(view, 0)
            Matrix.multiplyMM(viewProj, 0, proj, 0, view, 0)
            val light = (frame.lightEstimate.pixelIntensity * 2f).coerceIn(0.55f, 1.3f)
            boxes.begin()
            val halfTan = 1f / proj[0]
            for (e in game.enemies) {
                drawEnemy(e, light)
                if (!e.alive) continue
                world[0] = e.x; world[1] = game.floorY + 1f; world[2] = e.z; world[3] = 1f
                Matrix.multiplyMV(eye, 0, view, 0, world, 0)
                val onScreen = eye[2] < 0 && abs(eye[0] / -eye[2]) < halfTan * 0.9f
                if (!onScreen) {
                    if (eye[0] < 0) { left = true; if (e.telegraph >= 0) warnL = true } else { right = true; if (e.telegraph >= 0) warnR = true }
                }
            }
        }

        while (game.events.isNotEmpty()) {
            val ev = game.events.removeFirst()
            sfx.play(ev)
            when (ev) { "shot", "shotgun" -> activity.buzz(15); "hurt" -> activity.buzz(120); "levelup" -> activity.buzz(60) }
        }

        val now = System.nanoTime()
        if (now - lastHud > 33_000_000L) {
            lastHud = now
            val w = game.weapon
            activity.showHud(Hud(
                hp = game.hp.toInt(), ammo = game.ammo.getValue(w), mag = w.mag, weapon = w.label, reloading = game.reloadLeft > 0f,
                level = game.level, xp = game.xp, xpNext = Progression.xpToNext(game.level), wave = game.wave,
                message = if (game.messageTime > 0f) game.message else "",
                hitMarker = game.hitMarker > 0f, head = game.headMarker, hurt = game.hurtFlash,
                left = left, right = right, warnLeft = warnL, warnRight = warnR, hint = hint, down = game.downTimer >= 0f,
            ))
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
        val top = e.type.height + 0.2f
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
        if (e.hp < e.type.hp) {
            val frac = e.hp.toFloat() / e.type.hp
            System.arraycopy(base, 0, m, 0, 16)
            Matrix.translateM(m, 0, -0.3f + 0.3f * frac, top, 0f)
            Matrix.scaleM(m, 0, 0.6f * frac, 0.06f, 0.02f)
            boxes.draw(m, viewProj, 1f - frac, frac, 0.1f, 1f, 1.2f)
        }
    }
}
