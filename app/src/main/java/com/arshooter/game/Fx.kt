package com.arshooter.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.opengl.Matrix
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.random.Random

/**
 * World-space particles: sparks where bullets land, bone dust when an enemy dies, fire for explosions.
 * Drawn as tiny glowing boxes with the existing BoxRenderer. GL thread only.
 */
class Particles {
    private class P(var x: Float, var y: Float, var z: Float, var vx: Float, var vy: Float, var vz: Float,
                    var life: Float, val max: Float, val r: Float, val g: Float, val b: Float, val size: Float, val grav: Float)
    private val list = ArrayList<P>()
    private val m = FloatArray(16)

    /** kind: Game.FX_HIT, FX_HEAD, FX_DEATH, FX_BLAST. */
    fun burst(x: Float, y: Float, z: Float, kind: Int) {
        val (n, speed) = when (kind) { Game.FX_HIT -> 10 to 2.2f; Game.FX_HEAD -> 18 to 3f; Game.FX_DEATH -> 34 to 1.6f; else -> 60 to 5f }
        repeat(n) {
            val vx = (Random.nextFloat() * 2 - 1) * speed; val vy = Random.nextFloat() * speed; val vz = (Random.nextFloat() * 2 - 1) * speed
            val life = 0.25f + Random.nextFloat() * if (kind == Game.FX_DEATH || kind == Game.FX_BLAST) 0.9f else 0.3f
            val p = when (kind) {
                Game.FX_HIT -> P(x, y, z, vx, vy, vz, life, life, 1f, 0.8f, 0.35f, 0.025f, 9f)
                Game.FX_HEAD -> P(x, y, z, vx, vy, vz, life, life, 1f, 0.3f, 0.15f, 0.03f, 9f)
                Game.FX_DEATH -> P(x + vx * 0.1f, y + Random.nextFloat() * 1.2f - 0.6f, z + vz * 0.1f, vx * 0.5f, vy * 0.8f, vz * 0.5f,
                    life, life, 0.85f, 0.82f, 0.7f, 0.05f, 3f)
                else -> { val hot = Random.nextFloat(); P(x, y + 0.2f, z, vx, vy * 1.2f, vz, life, life, 1f, 0.35f + hot * 0.5f, 0.1f * hot, 0.08f, 4f) }
            }
            list.add(p)
        }
        if (list.size > 600) list.subList(0, list.size - 600).clear()
    }

    fun draw(dt: Float, boxes: BoxRenderer, viewProj: FloatArray, floorY: Float) {
        val it = list.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            p.vy -= p.grav * dt
            p.x += p.vx * dt; p.y += p.vy * dt; p.z += p.vz * dt
            if (p.y < floorY) { p.y = floorY; p.vy = -p.vy * 0.3f; p.vx *= 0.6f; p.vz *= 0.6f }
            val k = p.life / p.max; val s = p.size * (0.4f + 0.6f * k)
            Matrix.setIdentityM(m, 0); Matrix.translateM(m, 0, p.x, p.y, p.z); Matrix.scaleM(m, 0, s, s, s)
            boxes.draw(m, viewProj, p.r, p.g, p.b, k, 1.8f)
        }
    }
}

/**
 * 2D effects over the camera: a red vignette when hurt, kill and headshot callouts with combo names,
 * a big LEVEL UP banner, and screen shake (moves the whole fight view for a moment).
 */
class FxView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private class Pop(val text: String, val color: Int, val size: Float, var age: Float = 0f, val life: Float = 1.1f)
    private val pops = ArrayList<Pop>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-black", Typeface.BOLD) }
    private val vp = Paint()
    private var last = System.nanoTime()
    private var lastKill = 0L; private var combo = 0
    private var shake = 0f
    private var muzzle = 0f
    private var shieldFx = 0f
    private var shakeT = 0f
    var hurt = 0f        // 0..1, set from the HUD
    var down = false
    /** The view that shakes (the whole fight screen). */
    var shakeTarget: View? = null

    fun trigger(ev: String) {
        val now = System.nanoTime()
        when (ev) {
            "kill" -> {
                combo = if (now - lastKill < 1_800_000_000L) combo + 1 else 1; lastKill = now
                val name = when (combo) { 1 -> "KILL"; 2 -> "DOUBLE KILL"; 3 -> "TRIPLE KILL"; 4 -> "MULTI KILL"; else -> "RAMPAGE x$combo" }
                pops.add(Pop(name, if (combo > 1) Brand.ORANGE else Color.WHITE, if (combo > 1) 34f else 26f))
            }
            "head" -> pops.add(Pop("HEADSHOT", Color.rgb(255, 70, 50), 22f, life = 0.8f))
            "levelup" -> pops.add(Pop("LEVEL UP", Color.rgb(255, 210, 60), 54f, life = 2f))
            "streak" -> pops.add(Pop("STREAK READY", Color.rgb(255, 216, 74), 30f, life = 1.6f))
            "hurt" -> shake = max(shake, 0.6f)
            "shield" -> { shieldFx = 1f; shake = max(shake, 0.25f) }
            "shield_break" -> { shieldFx = 1f; shake = max(shake, 0.45f); pops.add(Pop("SHIELD DOWN", Color.rgb(90, 190, 255), 26f, life = 1.2f)) }
            "shield_full" -> pops.add(Pop("SHIELD UP", Color.rgb(90, 190, 255), 18f, life = 0.8f))
            "perk_offer" -> pops.add(Pop("BOSS DOWN", Brand.ORANGE, 44f, life = 1.8f))
            "explosion", "airstrike" -> shake = max(shake, 1f)
            "shotgun" -> { shake = max(shake, 0.25f); muzzle = 1f }
            "shot" -> muzzle = 0.7f
            "final" -> { shake = max(shake, 0.5f); pops.add(Pop("WAVE CLEAR", Brand.ORANGE, 44f, life = 1.8f)) }
        }
        if (pops.size > 6) pops.removeAt(0)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime(); val dt = ((now - last) / 1e9f).coerceAtMost(0.05f); last = now
        val w = width.toFloat(); val h = height.toFloat(); val d = resources.displayMetrics.density
        var busy = false

        // Hurt vignette: dark red edges, clear centre.
        val v = (hurt * 2f).coerceAtMost(0.85f) + if (down) 0.5f else 0f
        if (v > 0.01f) {
            vp.shader = RadialGradient(w / 2, h / 2, max(w, h) * 0.75f, intArrayOf(Color.TRANSPARENT, Color.argb((220 * v.coerceAtMost(1f)).toInt(), 150, 0, 0)),
                floatArrayOf(0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, vp); busy = true
        }

        // Shield hit: a quick electric-blue edge glow instead of the red one.
        if (shieldFx > 0.01f) {
            vp.shader = RadialGradient(w / 2, h / 2, max(w, h) * 0.75f, intArrayOf(Color.TRANSPARENT, Color.argb((170 * shieldFx).toInt(), 60, 170, 255)),
                floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, vp)
            shieldFx = max(0f, shieldFx - dt * 3f); busy = true
        }

        // Muzzle light: a warm flash from the gun side of the screen.
        if (muzzle > 0.01f) {
            vp.shader = RadialGradient(w * 0.62f, h * 0.85f, max(w, h) * 0.55f, intArrayOf(Color.argb((90 * muzzle).toInt(), 255, 190, 90), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, vp)
            muzzle = max(0f, muzzle - dt * 14f); busy = true
        }

        // Callouts rise and fade under the crosshair (newest lowest).
        for ((i, pop) in pops.withIndex()) {
            pop.age += dt
            val k = pop.age / pop.life
            val scale = if (pop.age < 0.12f) 1.4f - pop.age / 0.12f * 0.4f else 1f   // punch in
            p.textSize = pop.size * d * scale
            p.color = pop.color; p.alpha = (255 * (1f - k * k)).toInt().coerceIn(0, 255)
            p.setShadowLayer(6f * d, 0f, 0f, Color.BLACK)
            c.drawText(pop.text, w / 2, h * 0.62f + (i - pops.size + 1) * pop.size * d * 1.1f - k * 30f * d, p)
        }
        pops.removeAll { it.age >= it.life }
        busy = busy || pops.isNotEmpty()

        // Shake: two mismatched sine waves that decay quickly (smooth, unlike per-frame random jumps).
        shakeTarget?.let { t ->
            if (shake > 0.01f) {
                val a = shake * shake * 10f * d
                shakeT += dt
                t.translationX = kotlin.math.sin(shakeT * 47f) * a; t.translationY = kotlin.math.sin(shakeT * 61f + 1.3f) * a
                shake = max(0f, shake - dt * 3.5f); busy = true
            } else if (t.translationX != 0f || t.translationY != 0f) { t.translationX = 0f; t.translationY = 0f }
        }
        if (busy) postInvalidateOnAnimation()
    }
}
