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
    private val prefs by lazy { getSharedPreferences("save", Context.MODE_PRIVATE) }

    private lateinit var hpText: TextView; private lateinit var hpBar: ProgressBar
    private lateinit var levelText: TextView; private lateinit var xpBar: ProgressBar
    private lateinit var waveText: TextView; private lateinit var messageText: TextView
    private lateinit var hintText: TextView; private lateinit var weaponText: TextView
    private lateinit var leftArrow: TextView; private lateinit var rightArrow: TextView
    private lateinit var hurtOverlay: View; private lateinit var crosshair: CrosshairView
    private lateinit var calibPanel: View; private lateinit var calibText: TextView; private lateinit var calibBar: ProgressBar
    private lateinit var startBtn: View; private lateinit var calibBtn: View; private lateinit var controls: View

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        hpText = findViewById(R.id.hpText); hpBar = findViewById(R.id.hpBar)
        levelText = findViewById(R.id.levelText); xpBar = findViewById(R.id.xpBar)
        waveText = findViewById(R.id.waveText); messageText = findViewById(R.id.messageText)
        hintText = findViewById(R.id.hintText); weaponText = findViewById(R.id.weaponText)
        leftArrow = findViewById(R.id.leftArrow); rightArrow = findViewById(R.id.rightArrow)
        hurtOverlay = findViewById(R.id.hurtOverlay); crosshair = findViewById(R.id.crosshair)
        calibPanel = findViewById(R.id.calibPanel); calibText = findViewById(R.id.calibText); calibBar = findViewById(R.id.calibBar)
        startBtn = findViewById(R.id.startBtn); calibBtn = findViewById(R.id.calibBtn); controls = findViewById(R.id.controls)

        game = Game(object : SaveStore {
            override fun load() = prefs.getInt("level", 1) to prefs.getInt("xp", 0)
            override fun save(level: Int, xp: Int) { prefs.edit().putInt("level", level).putInt("xp", xp).apply() }
        })
        sfx = Sfx(this)
        renderer = GameRenderer(this, game, sfx)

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
        findViewById<View>(R.id.swapBtn).setOnClickListener { glView.queueEvent { game.swapWeapon() } }
        val lightBtn = findViewById<TextView>(R.id.lightBtn)
        lightBtn.setOnClickListener {
            torchOn = !torchOn
            lightBtn.text = if (torchOn) "LIGHT ON" else "LIGHT OFF"
            applyTorch()
        }
        startBtn.setOnClickListener { renderer.calibrating = false }
        findViewById<View>(R.id.skipBtn).setOnClickListener { renderer.skipRequested = true }
        calibBtn.setOnClickListener { renderer.triggerDown = false; renderer.calibrating = true }

        Updater.check(this)
        if (!prefs.getBoolean("aware_ok", false)) {
            AlertDialog.Builder(this)
                .setTitle("Stay aware of your surroundings")
                .setMessage("You will move around while looking at your phone. Watch out for people, traffic, stairs and obstacles, and play only where it is safe.")
                .setCancelable(false)
                .setPositiveButton("I understand") { _, _ -> prefs.edit().putBoolean("aware_ok", true).apply() }
                .show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Updater.ACTION_STATUS) Updater.onStatus(this, intent)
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

    fun showHud(h: Hud) = runOnUiThread {
        hpText.text = "HP ${h.hp}"; hpBar.progress = h.hp
        levelText.text = "LVL ${h.level}"; xpBar.max = h.xpNext; xpBar.progress = h.xp
        waveText.text = if (h.wave > 0) "WAVE ${h.wave}" else ""
        messageText.text = h.message
        hintText.text = when { h.down -> "Down! Getting back up..."; else -> h.hint }
        weaponText.text = if (h.reloading) "${h.weapon}   reloading..." else "${h.weapon}   ${h.ammo} / ${h.mag}"
        leftArrow.visibility = if (h.left) View.VISIBLE else View.INVISIBLE
        rightArrow.visibility = if (h.right) View.VISIBLE else View.INVISIBLE
        leftArrow.setTextColor(if (h.warnLeft) Color.RED else Color.WHITE)
        rightArrow.setTextColor(if (h.warnRight) Color.RED else Color.WHITE)
        hurtOverlay.alpha = (h.hurt * 1.2f).coerceAtMost(0.45f) + if (h.down) 0.4f else 0f
        crosshair.setState(h.hitMarker, h.head)
        calibPanel.visibility = if (h.calibrating) View.VISIBLE else View.GONE
        calibText.text = h.calibStep; calibBar.progress = h.calibProgress
        startBtn.visibility = if (h.floorReady) View.VISIBLE else View.GONE
        val playing = if (h.calibrating) View.INVISIBLE else View.VISIBLE
        calibBtn.visibility = playing; controls.visibility = playing; crosshair.visibility = playing; weaponText.visibility = playing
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
