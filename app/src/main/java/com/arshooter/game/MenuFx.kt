package com.arshooter.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.ProgressBar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Menu look: brand colours, the animated backdrop and small motion helpers. */
object Brand {
    val ORANGE = Color.rgb(255, 122, 0)
    val ORANGE_DEEP = Color.rgb(255, 61, 0)
    val INK = Color.rgb(10, 12, 9)
    val PANEL = Color.argb(210, 22, 26, 20)
    val LINE = Color.argb(60, 255, 255, 255)
    val MUTED = Color.argb(170, 255, 255, 255)
}

/** Rounded panel background in the menu style. */
fun Context.card(accent: Boolean = false) = GradientDrawable().apply {
    cornerRadius = dp(16).toFloat(); setColor(Brand.PANEL)
    setStroke(dp(1), if (accent) Brand.ORANGE else Brand.LINE)
}

/** Shrinks a view a little while it is held down, so taps feel physical. */
fun View.pressable(): View = apply {
    setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(3f)).start()
        }
        false   // let the click through
    }
}

/** Slides and fades a view in, delayed by its position in a list. */
fun View.enter(index: Int) {
    alpha = 0f; translationY = 40f * resources.displayMetrics.density
    animate().alpha(1f).translationY(0f).setStartDelay(60L + index * 55L).setDuration(420)
        .setInterpolator(DecelerateInterpolator(2f)).start()
}

/** The big orange call-to-action button. */
fun Context.primaryButton(title: String, sub: String, onClick: () -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Brand.ORANGE, Brand.ORANGE_DEEP)).apply { cornerRadius = dp(18).toFloat() }
    elevation = dp(8).toFloat()
    setPadding(dp(22), dp(16), dp(22), dp(16))
    addView(label(title, 26f, true).apply { letterSpacing = 0.12f; setTextColor(Color.BLACK) })
    addView(label(sub, 14f).apply { setTextColor(Color.argb(200, 0, 0, 0)) })
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) }
    setOnClickListener { onClick() }; pressable()
}

/** Thin orange progress bar for XP and missions. */
fun Context.meter(value: Int, max: Int) = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
    this.max = max.coerceAtLeast(1); progress = value.coerceIn(0, this.max)
    progressTintList = android.content.res.ColorStateList.valueOf(Brand.ORANGE)
    progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255))
    layoutParams = LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) }
}

/**
 * Animated menu background: a dark sky with a glowing horizon, a perspective grid floor scrolling towards you,
 * a radar sweep and drifting embers. Pure Canvas, so it costs almost nothing.
 */
class MenuBackdrop(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val start = System.nanoTime()
    private val embers = List(40) { floatArrayOf(Random.nextFloat(), Random.nextFloat(), 0.3f + Random.nextFloat(), Random.nextFloat()) }
    private var sky: Shader? = null; private var glow: Shader? = null

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        sky = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(Color.rgb(8, 9, 12), Color.rgb(28, 14, 6), Brand.INK), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        glow = RadialGradient(w / 2f, h * 0.55f, w * 0.9f, Color.argb(110, 255, 90, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val t = (System.nanoTime() - start) / 1e9f
        val w = width.toFloat(); val h = height.toFloat(); val hor = h * 0.55f
        p.style = Paint.Style.FILL
        p.shader = sky; c.drawRect(0f, 0f, w, h, p)
        p.shader = glow; c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        // Grid floor: lines converge on the horizon; cross lines scroll towards the viewer.
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f
        for (i in -12..12) {
            p.color = Color.argb(70, 255, 120, 30)
            c.drawLine(w / 2f + i * w * 0.02f, hor, w / 2f + i * w * 0.35f, h, p)
        }
        for (k in 0 until 14) {
            val z = ((k + (t * 0.6f) % 1f) / 14f)
            val y = hor + (h - hor) * z * z
            p.color = Color.argb((30 + 120 * z).toInt().coerceAtMost(255), 255, 120, 30)
            c.drawLine(0f, y, w, y, p)
        }

        // Radar sweep behind the title.
        val cx = w * 0.82f; val cy = h * 0.16f; val r = w * 0.22f
        p.color = Color.argb(50, 255, 140, 40)
        for (k in 1..3) c.drawCircle(cx, cy, r * k / 3f, p)
        val a = t * 1.6f
        p.strokeWidth = 3f; p.color = Color.argb(160, 255, 140, 40)
        c.drawLine(cx, cy, cx + cos(a) * r, cy + sin(a) * r, p)
        p.style = Paint.Style.FILL
        val blip = ((a / (2 * PI).toFloat()) % 1f)
        p.color = Color.argb((255 * (1f - blip)).toInt(), 255, 60, 30)
        c.drawCircle(cx + r * 0.5f, cy - r * 0.3f, 6f, p)

        // Embers rising.
        for (e in embers) {
            val y = (1f - ((e[1] + t * 0.05f * e[2]) % 1f)) * h
            val x = e[0] * w + sin(t * e[2] + e[3] * 6f) * 20f
            p.color = Color.argb((140 * e[2] / 1.3f).toInt(), 255, 150, 50)
            c.drawCircle(x, y, 2f + 2.5f * e[3], p)
        }
        postInvalidateOnAnimation()
    }
}

/** Title text with an orange glow. */
fun Context.title(text: String) = label(text, 40f, true).apply {
    letterSpacing = 0.14f; typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
    setShadowLayer(dp(12).toFloat(), 0f, 0f, Brand.ORANGE)
}
