package com.arshooter.game

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ProgressBar
import android.widget.TextView
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableException

class MainActivity : Activity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: GameRenderer
    private lateinit var game: Game
    private lateinit var sfx: Sfx
    private var session: Session? = null
    private var installRequested = false
    private var torchOn = false
    private lateinit var profile: Profile
    private var zoneId: String? = null
    private var resultShown = false

    private lateinit var hpText: TextView; private lateinit var hpBar: ProgressBar
    private lateinit var levelText: TextView; private lateinit var xpBar: ProgressBar
    private lateinit var waveText: TextView; private lateinit var messageText: TextView
    private lateinit var hintText: TextView; private lateinit var weaponText: TextView
    private lateinit var leftArrow: TextView; private lateinit var rightArrow: TextView
    private lateinit var fxView: FxView; private lateinit var crosshair: CrosshairView
    private lateinit var calibPanel: View; private lateinit var calibText: TextView; private lateinit var calibBar: ProgressBar
    private lateinit var startBtn: View; private lateinit var calibBtn: View; private lateinit var controls: View
    private lateinit var streakBtn: TextView; private lateinit var infectionText: TextView; private lateinit var radar: MiniRadarView
    private lateinit var resultPanel: View; private lateinit var resultText: TextView
    private lateinit var shieldBar: ProgressBar; private lateinit var perkPanel: View; private lateinit var perkBtns: List<TextView>

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        hpText = findViewById(R.id.hpText); hpBar = findViewById(R.id.hpBar)
        levelText = findViewById(R.id.levelText); xpBar = findViewById(R.id.xpBar)
        waveText = findViewById(R.id.waveText); messageText = findViewById(R.id.messageText)
        hintText = findViewById(R.id.hintText); weaponText = findViewById(R.id.weaponText)
        leftArrow = findViewById(R.id.leftArrow); rightArrow = findViewById(R.id.rightArrow)
        fxView = findViewById(R.id.fxView); crosshair = findViewById(R.id.crosshair)
        fxView.shakeTarget = findViewById(R.id.glView)
        calibPanel = findViewById(R.id.calibPanel); calibText = findViewById(R.id.calibText); calibBar = findViewById(R.id.calibBar)
        startBtn = findViewById(R.id.startBtn); calibBtn = findViewById(R.id.calibBtn); controls = findViewById(R.id.controls)

        streakBtn = findViewById(R.id.streakBtn); infectionText = findViewById(R.id.infectionText); radar = findViewById(R.id.miniRadar)
        resultPanel = findViewById(R.id.resultPanel); resultText = findViewById(R.id.resultText)
        shieldBar = findViewById(R.id.shieldBar); perkPanel = findViewById(R.id.perkPanel)
        perkBtns = listOf(R.id.perk0, R.id.perk1, R.id.perk2).map { findViewById(it) }
        perkBtns.forEachIndexed { i, b -> b.setOnClickListener { perkPanel.visibility = View.GONE; glView.queueEvent { game.pickPerk(i) } } }

        profile = Profile(this)
        val mode = Mode.valueOf(intent.getStringExtra("mode") ?: Mode.WAVES.name)
        zoneId = intent.getStringExtra("zone")
        game = Game(profile, mode = mode, eliteZone = intent.getBooleanExtra("elite", false), perks = profile.perks(), attachments = profile.loadout())
        hpBar.max = game.maxHp.toInt()

        sfx = Sfx(this)
        renderer = GameRenderer(this, game, sfx)
        if (Net.role != Net.Role.NONE) {
            game.isClient = Net.role == Net.Role.CLIENT; game.pvp = Net.pvp
            renderer.mp = MpLink(game, android.os.Build.MODEL.replace(' ', '_'))
        }

        glView = findViewById(R.id.glView)
        glView.preserveEGLContextOnPause = true
        glView.setEGLContextClientVersion(2)
        glView.setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

        findViewById<View>(R.id.fireBtn).setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { renderer.pressCount++; renderer.triggerDown = true; v.isPressed = true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { renderer.triggerDown = false; v.isPressed = false }
            }
            true
        }
        findViewById<View>(R.id.reloadBtn).setOnClickListener { glView.queueEvent { game.reload() } }
        // Tap: primary <-> sidearm. Hold: next primary gun.
        findViewById<View>(R.id.swapBtn).apply {
            setOnClickListener { glView.queueEvent { game.swapWeapon() } }
            setOnLongClickListener { glView.queueEvent { game.nextPrimary() }; buzz(20); true }
        }
        val lightBtn = findViewById<TextView>(R.id.lightBtn)
        lightBtn.setOnClickListener {
            torchOn = !torchOn
            lightBtn.text = if (torchOn) "LIGHT ON" else "LIGHT OFF"
            applyTorch()
        }
        startBtn.setOnClickListener { renderer.calibrating = false }
        findViewById<View>(R.id.skipBtn).setOnClickListener { renderer.skipRequested = true }
        calibBtn.setOnClickListener { renderer.triggerDown = false; renderer.calibrating = true }
        streakBtn.setOnClickListener { glView.queueEvent { game.callStreak() } }
        findViewById<View>(R.id.exitBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.resultBack).setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1); return
        }
        if (session == null) {
            try {
                if (ArCoreApk.getInstance().requestInstall(this, !installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true; return
                }
                session = Session(this).also { s ->
                    // A 60 fps camera stream makes tracking and the whole view twice as fluid where the phone supports it.
                    runCatching {
                        val filter = CameraConfigFilter(s).setTargetFps(java.util.EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_60))
                        s.getSupportedCameraConfigs(filter).firstOrNull()?.let { s.cameraConfig = it }
                    }
                    s.configure(Config(s).apply {
                        planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                        lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
                        focusMode = Config.FocusMode.AUTO
                    })
                }
            } catch (e: UnavailableException) {
                hintText.text = "AR is not available on this phone: ${e.javaClass.simpleName}"; return
            } catch (e: Exception) {
                hintText.text = "Could not start AR: ${e.message}"; return
            }
        }
        try { session?.resume() } catch (e: Exception) { hintText.text = "Camera is busy. Close other camera apps and reopen."; session = null; return }
        renderer.session = session
        applyTorch()
        glView.onResume()
    }

    /** ARCore owns the camera, so the torch is switched through ARCore's flash mode. */
    private fun applyTorch() {
        val s = session ?: return
        try {
            s.configure(s.config.apply { flashMode = if (torchOn) Config.FlashMode.TORCH else Config.FlashMode.OFF })
        } catch (e: Exception) {
            if (torchOn) android.widget.Toast.makeText(this, "This phone can't use the flashlight during AR", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPause() {
        super.onPause()
        glView.onPause()
        session?.pause()
        game.save()
        flushStats()
    }

    /** Moves this fight's counts into today's mission progress (render thread is paused here). */
    private fun flushStats() {
        profile.addStat(Stat.KILLS, game.kills); profile.addStat(Stat.HEADSHOTS, game.headshots)
        profile.addStat(Stat.ELITES, game.eliteKills); profile.addStat(Stat.WAVES, game.wavesCleared)
        game.kills = 0; game.headshots = 0; game.eliteKills = 0; game.wavesCleared = 0
        profile.addWeaponKills(game.weaponKills); game.weaponKills.clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        session?.close(); session = null
        sfx.release()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            hintText.text = "The game needs the camera to show enemies in your room. Allow it in Settings > Apps > AR Shooter."
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }

    @Suppress("DEPRECATION")
    fun displayRotation(): Int = windowManager.defaultDisplay.rotation

    @Suppress("DEPRECATION")
    fun buzz(ms: Long) {
        val v = getSystemService(Vibrator::class.java) ?: return
        v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun fx(ev: String) = runOnUiThread { fxView.trigger(ev) }

    fun showHud(h: Hud) = runOnUiThread {
        hpText.text = "HP ${h.hp}"; hpBar.progress = h.hp
        shieldBar.max = h.shieldMax; shieldBar.progress = h.shield
        shieldBar.alpha = 0.75f + 0.25f * h.shieldFlash
        if (h.perks.isNotEmpty() && perkPanel.visibility != View.VISIBLE) {
            perkBtns.forEachIndexed { i, b -> b.visibility = if (i < h.perks.size) View.VISIBLE else View.GONE; b.text = h.perks.getOrElse(i) { "" } }
            perkPanel.visibility = View.VISIBLE
        } else if (h.perks.isEmpty()) perkPanel.visibility = View.GONE
        levelText.text = "LVL ${h.level}"; xpBar.max = h.xpNext; xpBar.progress = h.xp
        waveText.text = if (h.wave > 0) "WAVE ${h.wave}" else ""
        messageText.text = h.message
        hintText.text = when { h.down -> "Down! Getting back up..."; else -> h.hint }
        weaponText.text = android.text.SpannableStringBuilder().apply {
            val low = !h.reloading && h.ammo * 4 <= h.mag
            val big = if (h.reloading) "RELOADING" else "${h.ammo}"
            append(big, android.text.style.RelativeSizeSpan(if (h.reloading) 1.1f else 1.8f), 0)
            if (low) setSpan(android.text.style.ForegroundColorSpan(Color.rgb(255, 70, 50)), 0, big.length, 0)
            if (!h.reloading) append(" / ${h.mag}", android.text.style.ForegroundColorSpan(Color.argb(170, 255, 255, 255)), 0)
            append("\n" + (if (h.primary) "PRIMARY · " else "SECONDARY · ") + h.weapon.uppercase(), android.text.style.RelativeSizeSpan(0.75f), 0)
        }
        hpBar.progressTintList = android.content.res.ColorStateList.valueOf(when { h.hp > 50 -> Color.rgb(76, 219, 106); h.hp > 25 -> Brand.ORANGE; else -> Color.rgb(255, 59, 48) })
        leftArrow.visibility = if (h.left) View.VISIBLE else View.INVISIBLE
        rightArrow.visibility = if (h.right) View.VISIBLE else View.INVISIBLE
        leftArrow.setTextColor(if (h.warnLeft) Color.RED else Color.WHITE)
        rightArrow.setTextColor(if (h.warnRight) Color.RED else Color.WHITE)
        if (fxView.hurt != h.hurt || fxView.down != h.down) { fxView.hurt = h.hurt; fxView.down = h.down; fxView.invalidate() }
        crosshair.setState(h.hitMarker, h.head)
        streakBtn.visibility = if (h.streak.isNotEmpty() && !h.calibrating) View.VISIBLE else View.GONE
        streakBtn.text = h.streak
        infectionText.visibility = if (h.infection >= 0) View.VISIBLE else View.GONE
        infectionText.text = "INFECTION ${h.infection}%"
        radar.update(h.radar, h.radarRange)
        if (h.finished && !resultShown) {
            resultShown = true
            if (game.mode == Mode.ZONE && h.result.startsWith("Zone cleared")) { zoneId?.let { profile.clearZone(it) }; profile.addStat(Stat.ZONES, 1) }
            resultText.text = h.result + "\n\nLevel ${h.level}"
            resultPanel.visibility = View.VISIBLE
        }
        calibPanel.visibility = if (h.calibrating) View.VISIBLE else View.GONE
        calibText.text = h.calibStep; calibBar.progress = h.calibProgress
        startBtn.visibility = if (h.floorReady) View.VISIBLE else View.GONE
        val playing = if (h.calibrating) View.INVISIBLE else View.VISIBLE
        calibBtn.visibility = playing; controls.visibility = playing; crosshair.visibility = playing; weaponText.visibility = playing
    }
}

/** Small top-down radar: enemies as red dots around you, forward is up. */
class MiniRadarView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var dots = FloatArray(0); private var range = 8f
    fun update(d: FloatArray, r: Float) { if (!d.contentEquals(dots) || r != range) { dots = d; range = r; invalidate() } }
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val rad = minOf(cx, cy) - 2f
        paint.style = Paint.Style.FILL; paint.color = Color.argb(110, 0, 0, 0); c.drawCircle(cx, cy, rad, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f; paint.color = Color.argb(160, 255, 255, 255); c.drawCircle(cx, cy, rad, paint)
        paint.style = Paint.Style.FILL; paint.color = Color.rgb(80, 200, 255); c.drawCircle(cx, cy, 5f, paint)
        paint.color = Color.rgb(255, 60, 50)
        var i = 0
        while (i + 1 < dots.size) {
            val x = dots[i] / range; val y = dots[i + 1] / range
            if (x * x + y * y <= 1f) c.drawCircle(cx + x * rad, cy - y * rad, 6f, paint)
            i += 2
        }
    }
}

/** Centre crosshair; turns into a hit marker (red, or yellow for headshots). */
class CrosshairView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 5f; color = Color.WHITE }
    private var hit = false
    fun setState(hit: Boolean, head: Boolean) {
        val c = if (!hit) Color.WHITE else if (head) Color.YELLOW else Color.RED
        if (c != paint.color || hit != this.hit) { paint.color = c; this.hit = hit; invalidate() }
    }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val gap = if (hit) 14f else 8f; val len = if (hit) 26f else 22f
        canvas.drawLine(cx - gap - len, cy, cx - gap, cy, paint); canvas.drawLine(cx + gap, cy, cx + gap + len, cy, paint)
        canvas.drawLine(cx, cy - gap - len, cx, cy - gap, paint); canvas.drawLine(cx, cy + gap, cx, cy + gap + len, paint)
        canvas.drawCircle(cx, cy, 3f, paint)
    }
}
