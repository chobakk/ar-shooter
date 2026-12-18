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
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// Small view helpers shared by the menu screens.
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.label(text: String, size: Float = 16f, bold: Boolean = false) = TextView(this).apply {
    this.text = text; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    if (bold) typeface = Typeface.DEFAULT_BOLD
}
fun Context.button(text: String, onClick: () -> Unit) = label(text, 16f, true).apply {
    gravity = Gravity.CENTER; minHeight = dp(52); setBackgroundResource(R.drawable.pill_btn)
    setPadding(dp(18), dp(10), dp(18), dp(10)); setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    pressable()
}
fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24)) }

fun Activity.startFight(mode: Mode, zone: Zone? = null) =
    startActivity(Intent(this, MainActivity::class.java).putExtra("mode", mode.name)
        .putExtra("zone", zone?.id).putExtra("elite", zone?.kind == ZoneKind.ELITE))

/** Home screen: modes, map, skills and today's missions. */
class MenuActivity : Activity() {
    private lateinit var profile: Profile
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        profile = Profile(this)
        root = column().apply { setPadding(dp(20), dp(36), dp(20), dp(32)) }
        setContentView(android.widget.FrameLayout(this).apply {
            addView(MenuBackdrop(this@MenuActivity))
            addView(ScrollView(this@MenuActivity).apply { isVerticalScrollBarEnabled = false; addView(root) })
        })
        Updater.check(this)
        CrashLog.showIfAny(this)
        if (!profile.awareOk) {
            AlertDialog.Builder(this)
                .setTitle("Stay aware of your surroundings")
                .setMessage("You will move around while looking at your phone. Watch out for people, traffic, stairs and obstacles, and play only where it is safe.")
                .setCancelable(false)
                .setPositiveButton("I understand") { _, _ -> profile.awareOk = true }
                .show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Updater.ACTION_STATUS) Updater.onStatus(this, intent)
    }

    override fun onResume() { super.onResume(); build() }

    private fun build() {
        root.removeAllViews()
        val (level, xp) = profile.load()
        root.addView(title("AR SHOOTER"))
        root.addView(label("FIGHT IN YOUR WORLD", 13f, true).apply { letterSpacing = 0.4f; setTextColor(Brand.ORANGE) })

        val rank = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = card(); setPadding(dp(16), dp(12), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) }
            addView(label("LEVEL $level", 18f, true))
            if (level < Progression.MAX_LEVEL) {
                addView(meter(xp, Progression.xpToNext(level)))
                addView(label("$xp / ${Progression.xpToNext(level)} XP to level ${level + 1}", 12f).apply { setTextColor(Brand.MUTED); setPadding(0, dp(4), 0, 0) })
            } else addView(label("Max level reached", 12f).apply { setTextColor(Brand.MUTED) })
        }
        root.addView(rank)
        root.addView(primaryButton("PLAY", "Wave survival: hold out as long as you can") { startFight(Mode.WAVES) })
        root.addView(button("Zombie infection") { startFight(Mode.ZOMBIES) })
        root.addView(button("World map: walk to enemy zones") { startActivity(Intent(this, MapActivity::class.java)) })
        root.addView(button("Multiplayer: play with phones nearby") { startActivity(Intent(this, LobbyActivity::class.java)) })
        val pts = profile.pointsLeft()
        root.addView(button("Loadout: weapons and attachments") { loadout() })
        root.addView(button("Skills" + if (pts > 0) "  ($pts point${if (pts > 1) "s" else ""} to spend)" else "") { skills() }.apply { if (pts > 0) setTextColor(Brand.ORANGE) })
        root.addView(button("About and updates") { about() })

        root.addView(label("TODAY'S MISSIONS", 16f, true).apply { letterSpacing = 0.2f; setTextColor(Brand.ORANGE); setPadding(0, dp(30), 0, dp(4)) })
        Daily.missions(profile.today()).forEachIndexed { i, m ->
            val have = min(profile.stat(m.stat), m.target)
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = card(); setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(m.text, 15f, true))
                addView(meter(have, m.target))
                addView(label("$have / ${m.target}  ·  +${m.xp} XP", 12f).apply { setTextColor(Brand.MUTED); setPadding(0, dp(4), 0, 0) })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            when {
                profile.claimed(i) -> row.addView(label("Done ✓", 15f, true))
                have >= m.target -> row.addView(button("Claim") { if (profile.claim(i, m)) build() }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
            }
            root.addView(row)
        }
        root.addView(label("New missions every day. They count in every mode.", 13f).apply { alpha = 0.7f; setPadding(0, dp(10), 0, 0) })
        for (i in 0 until root.childCount) root.getChildAt(i).enter(i)
    }

    private fun about() {
        val col = column()
        col.addView(label("AR Shooter", 22f, true).apply { setTextColor(Color.BLACK) })
        col.addView(label("Version 0.1.${Updater.currentVersion(this)}\n\n" +
            "An augmented reality shooter: enemies appear on your real floor and you fight them by moving around.\n\n" +
            "Built with Claude.\nPlay safely and stay aware of your surroundings.", 15f).apply { setTextColor(Color.DKGRAY); setPadding(0, dp(8), 0, dp(8)) })
        col.addView(label("Updates", 18f, true).apply { setTextColor(Color.BLACK); setPadding(0, dp(12), 0, 0) })
        col.addView(label("The app checks for a new version each time it opens. Tap below to check now. You'll see a progress bar while it downloads.", 14f).apply { setTextColor(Color.DKGRAY) })
        col.addView(button("Check for updates") { Toast.makeText(this, "Checking...", Toast.LENGTH_SHORT).show(); Updater.check(this, manual = true) })
        AlertDialog.Builder(this).setTitle("About").setView(ScrollView(this).apply { addView(col) }).setPositiveButton("Close", null).show()
    }

    private fun loadout() {
        val col = column()
        val dlg = AlertDialog.Builder(this).setTitle("Loadout").setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done", null).create()
        fun fill() {
            col.removeAllViews()
            col.addView(label("Kills with a weapon unlock its attachments. Tap a weapon to change its attachment.", 14f).apply { setTextColor(Color.DKGRAY) })
            for (w in WeaponType.values()) {
                if (w.unlockLevel > profile.level) {
                    col.addView(label("${w.label}: unlocks at level ${w.unlockLevel}", 15f).apply { setTextColor(Color.GRAY); setPadding(0, dp(10), 0, 0) })
                    continue
                }
                val have = profile.unlockedAttachments(w); val eq = profile.equipped(w)
                val next = Attachment.values().firstOrNull { it !in have }
                col.addView(label("${w.label}  ·  ${profile.weaponKills(w)} kills\n" +
                    "Attachment: ${eq?.let { "${it.label} (${it.desc})" } ?: "none"}" +
                    (next?.let { "\nNext: ${it.label} at ${it.kills} kills" } ?: ""), 15f).apply {
                    setTextColor(Color.BLACK); setPadding(0, dp(10), 0, dp(4))
                    setOnClickListener {
                        // Cycle: none -> each unlocked attachment -> none
                        val opts = listOf<Attachment?>(null) + have
                        profile.equip(w, opts[(opts.indexOf(eq) + 1) % opts.size]); fill()
                    }
                })
            }
        }
        fill()
        dlg.show()
    }

    private fun skills() {
        val col = column()
        val dlg = AlertDialog.Builder(this).setTitle("Skills").setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done", null).create()
        fun fill() {
            col.removeAllViews()
            col.addView(label("Points to spend: ${profile.pointsLeft()}  (1 per level)", 15f, true).apply { setTextColor(Color.BLACK) })
            Skill.values().groupBy { it.tree }.forEach { (tree, list) ->
                col.addView(label(tree, 18f, true).apply { setTextColor(Color.BLACK); setPadding(0, dp(14), 0, 0) })
                list.forEach { s ->
                    val r = profile.rank(s)
                    col.addView(label("${s.label}  ${"●".repeat(r)}${"○".repeat(Skill.MAX_RANK - r)}\n${s.desc}", 14f).apply {
                        setTextColor(Color.BLACK); setPadding(0, dp(8), 0, dp(8))
                        setOnClickListener { if (profile.upgrade(s)) fill() else Toast.makeText(context, "No points left or skill maxed", Toast.LENGTH_SHORT).show() }
                    })
                }
            }
            col.addView(label("Tap a skill to add a point.", 13f).apply { setTextColor(Color.DKGRAY) })
        }
        fill()
        dlg.setOnDismissListener { build() }
        dlg.show()
    }
}

/** GPS world map: radar-style, works with no internet. */
class MapActivity : Activity(), LocationListener {
    private lateinit var profile: Profile
    private lateinit var radar: RadarMapView
    private lateinit var info: TextView
    private lateinit var action: TextView
    private lateinit var shareBtn: TextView
    private lateinit var playersBox: LinearLayout
    private var here: Location? = null
    private var players: List<Online.Player> = emptyList()
    private var bucket: String? = null
    private var waiting: AlertDialog? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val onlineTick = object : Runnable {
        override fun run() { onlineStep(); ui.postDelayed(this, 15_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profile = Profile(this)
        val col = column().apply { setBackgroundColor(Color.rgb(20, 23, 15)) }
        radar = RadarMapView(this)
        info = label("Waiting for GPS... it works best outdoors.", 15f)
        action = button("") {}.apply { visibility = View.GONE }
        col.addView(label("World map", 26f, true))
        col.addView(radar, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(info); col.addView(action)
        shareBtn = button("") { toggleSharing() }
        playersBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(shareBtn); col.addView(playersBox)
        col.addView(button("Back") { finish() })
        showShare()
        setContentView(col)
    }

    @SuppressLint("MissingPermission")
    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 2); return
        }
        val lm = getSystemService(LocationManager::class.java)
        for (prov in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (lm.isProviderEnabled(prov)) lm.requestLocationUpdates(prov, 2000L, 1f, this)
            lm.getLastKnownLocation(prov)?.let { if (here == null) onLocationChanged(it) }
        }
        refresh()
        if (Net.role != Net.Role.NONE && waiting == null) Net.close()   // back from an online fight
        ui.removeCallbacks(onlineTick); ui.postDelayed(onlineTick, 1500)
    }

    override fun onPause() {
        super.onPause(); getSystemService(LocationManager::class.java).removeUpdates(this)
        ui.removeCallbacks(onlineTick)
        // Only visible while the map is open.
        val b = bucket; if (b != null && waiting == null) { bucket = null; val id = profile.playerId; kotlin.concurrent.thread { Online.unpublish(id, b) } }
    }

    // ---- real players nearby (online)

    private fun showShare() {
        shareBtn.text = when {
            !Online.ready -> "Online players: coming soon"
            profile.sharing -> "Sharing with nearby players: ON (${profile.nickname})"
            else -> "Find real players nearby: OFF"
        }
        shareBtn.setTextColor(if (profile.sharing && Online.ready) Brand.ORANGE else Color.WHITE)
    }

    private fun toggleSharing() {
        if (!Online.ready) { Toast.makeText(this, "Online play is being set up. It will arrive in an update.", Toast.LENGTH_LONG).show(); return }
        if (profile.sharing) {
            profile.sharing = false; players = emptyList(); playersBox.removeAllViews(); radar.players = emptyList(); radar.invalidate()
            val b = bucket; bucket = null; val id = profile.playerId
            if (b != null) kotlin.concurrent.thread { Online.unpublish(id, b) }
            showShare(); return
        }
        val name = android.widget.EditText(this).apply { setText(profile.nickname); hint = "Nickname"; setSingleLine() }
        AlertDialog.Builder(this).setTitle("Find real players nearby")
            .setMessage("Other players will see your nickname, your level and a rough spot rounded to about 150 m, never your exact location. " +
                "You're only visible while this map is open, and you disappear within 2 minutes of leaving it. You can turn this off any time.")
            .setView(name)
            .setPositiveButton("Turn on") { _, _ ->
                val n = Presence.cleanName(name.text.toString())
                if (n.isEmpty()) { Toast.makeText(this, "Pick a nickname first", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                profile.nickname = n; profile.sharing = true; showShare(); onlineStep()
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Every 15 s while the map is open: show myself, fetch nearby players, check invites. */
    private fun onlineStep() {
        val loc = here ?: return
        if (!Online.ready || !profile.sharing || waiting != null) return
        val id = profile.playerId; val name = profile.nickname; val level = profile.level; val old = bucket
        kotlin.concurrent.thread(isDaemon = true) {
            val b = runCatching { Online.publish(id, name, level, loc.latitude, loc.longitude, old) }.getOrNull()
            val list = runCatching { Online.nearby(id, loc.latitude, loc.longitude) }.getOrDefault(emptyList())
            val inv = runCatching { Online.takeInvites(id) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (b != null) bucket = b
                players = list; radar.players = list; radar.invalidate(); showPlayers(b == null)
                inv.firstOrNull()?.let { askJoin(it) }
            }
        }
    }

    private fun showPlayers(offline: Boolean) {
        val loc = here ?: return
        playersBox.removeAllViews()
        if (offline) { playersBox.addView(label("Can't reach the online service. Check your internet.", 14f).apply { setTextColor(Brand.MUTED) }); return }
        if (players.isEmpty()) { playersBox.addView(label("No one else nearby right now. Players within about 1 km show up here.", 14f).apply { setTextColor(Brand.MUTED) }); return }
        for (pl in players.take(6)) {
            val d = WorldGen.distanceM(loc.latitude, loc.longitude, pl.lat, pl.lon).toInt()
            playersBox.addView(button("Invite ${pl.name}  ·  level ${pl.level}  ·  about $d m") { invite(pl) })
        }
    }

    private fun invite(pl: Online.Player) {
        val loc = here ?: return
        val modes = arrayOf(Mode.WAVES, Mode.ZOMBIES)
        AlertDialog.Builder(this).setTitle("Invite ${pl.name}")
            .setItems(arrayOf("Wave survival", "Zombie infection", "Zone clash (you can shoot each other)")) { _, which ->
                val mode = modes[if (which == 1) 1 else 0]
                val room = Online.newId()
                Net.pvp = which == 2
                Net.hostOnline(room)
                val id = profile.playerId; val name = profile.nickname; val level = profile.level
                kotlin.concurrent.thread { runCatching { Online.invite(pl.id, id, name, level, room, mode, loc.latitude, loc.longitude) } }
                val count = label("", 16f).apply { setTextColor(Color.BLACK) }
                waiting = AlertDialog.Builder(this).setTitle("Waiting for ${pl.name}")
                    .setMessage("Walk to each other. When you're together, stand at the same spot facing the same way, and both calibrate and tap START there so your games line up.")
                    .setView(count).setCancelable(false)
                    .setPositiveButton("Start the game") { _, _ -> waiting = null; startActivity(Intent(this, MainActivity::class.java).putExtra("mode", mode.name)) }
                    .setNegativeButton("Cancel") { _, _ -> waiting = null; Net.close() }
                    .show()
                val tick = object : Runnable {
                    override fun run() {
                        if (waiting == null) return
                        count.text = if (Net.peerCount > 0) "  ${pl.name} joined! Players: ${Net.peerCount + 1}" else "  Invite sent. Waiting for an answer..."
                        ui.postDelayed(this, 1000)
                    }
                }
                tick.run()
            }.show()
    }

    private fun askJoin(inv: Online.Invite) {
        val loc = here
        val d = if (loc != null) " about ${WorldGen.distanceM(loc.latitude, loc.longitude, inv.lat, inv.lon).toInt()} m away" else ""
        runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 80).startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 300) }
        AlertDialog.Builder(this).setTitle("${inv.name} wants to play")
            .setMessage("${inv.name} (level ${inv.level},$d) invites you to ${inv.mode.label}. Walk to each other, then stand at the same spot facing the same way and both tap START there.")
            .setPositiveButton("Join") { _, _ ->
                Net.joinOnline(inv.room, profile.playerId)
                startActivity(Intent(this, MainActivity::class.java).putExtra("mode", inv.mode.name))
            }
            .setNegativeButton("No thanks", null).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) onResume()
        else info.text = "The map needs your location. Allow it in Settings > Apps > AR Shooter > Permissions."
    }

    override fun onLocationChanged(loc: Location) {
        // Prefer GPS; ignore a coarser fix that arrives right after a good one.
        val h = here
        if (h != null && loc.provider != LocationManager.GPS_PROVIDER && h.provider == LocationManager.GPS_PROVIDER &&
            loc.time - h.time < 10_000) return
        here = loc; refresh()
    }

    @Deprecated("Deprecated in Java") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}

    private fun refresh() {
        val loc = here ?: return
        val zones = WorldGen.zonesNear(loc.latitude, loc.longitude).filter { profile.zoneOpen(it) }
        radar.update(loc.latitude, loc.longitude, zones)
        val inside = zones.firstOrNull { WorldGen.distanceM(loc.latitude, loc.longitude, it.lat, it.lon) <= it.radiusM }
        val nearest = zones.firstOrNull()
        val acc = "GPS accuracy about ${loc.accuracy.toInt()} m."
        when {
            inside != null && inside.kind == ZoneKind.LOOT -> {
                info.text = "You're at a loot crate! $acc"
                action.text = "Open crate (+60 XP)"; action.visibility = View.VISIBLE
                action.setOnClickListener {
                    profile.addXp(60); profile.addStat(Stat.CRATES, 1); profile.clearZone(inside.id)
                    Toast.makeText(this, "+60 XP", Toast.LENGTH_SHORT).show(); refresh()
                }
            }
            inside != null -> {
                info.text = "You're in an ${inside.kind.label.lowercase()}. Find a safe open spot and fight! $acc"
                action.text = "Fight here"; action.visibility = View.VISIBLE
                action.setOnClickListener { startFight(Mode.ZONE, inside) }
            }
            nearest != null -> {
                val d = WorldGen.distanceM(loc.latitude, loc.longitude, nearest.lat, nearest.lon).toInt()
                val dir = compass(WorldGen.bearingDeg(loc.latitude, loc.longitude, nearest.lat, nearest.lon))
                info.text = "Nearest: ${nearest.kind.label}, $d m to the $dir. Walk there to play it. $acc"
                action.visibility = View.GONE
            }
            else -> { info.text = "Nothing open nearby right now. Cleared zones come back after 30 minutes. $acc"; action.visibility = View.GONE }
        }
    }

    private fun compass(b: Double) = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[(((b + 22.5) % 360) / 45).toInt()]
}

/** North-up radar map: you in the middle, rings at 100, 250 and 500 m. */
class RadarMapView(ctx: Context) : View(ctx) {
    private var lat = 0.0; private var lon = 0.0
    private var zones: List<Zone> = emptyList()
    var players: List<Online.Player> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun update(lat: Double, lon: Double, zones: List<Zone>) { this.lat = lat; this.lon = lon; this.zones = zones; invalidate() }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = min(cx, cy) * 0.92f
        val scale = r / 500f
        paint.style = Paint.Style.FILL; paint.color = Color.rgb(29, 33, 23); c.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f; paint.color = Color.rgb(70, 80, 58)
        paint.textSize = 28f
        for (m in listOf(100, 250, 500)) { c.drawCircle(cx, cy, m * scale, paint) }
        paint.style = Paint.Style.FILL; paint.color = Color.rgb(140, 150, 120)
        for (m in listOf(100, 250, 500)) c.drawText("$m m", cx + 6, cy - m * scale + 30, paint)
        c.drawText("N", cx - 9, cy - r + 34, paint)
        for (z in zones) {
            val d = WorldGen.distanceM(lat, lon, z.lat, z.lon).toFloat()
            if (d > 500f) continue
            val b = Math.toRadians(WorldGen.bearingDeg(lat, lon, z.lat, z.lon))
            val x = cx + (sin(b) * d * scale).toFloat(); val y = cy - (cos(b) * d * scale).toFloat()
            paint.color = when (z.kind) { ZoneKind.ENEMY -> Color.rgb(255, 122, 26); ZoneKind.ELITE -> Color.rgb(200, 80, 255); ZoneKind.LOOT -> Color.rgb(255, 214, 64) }
            paint.alpha = 60; c.drawCircle(x, y, (z.radiusM * scale).toFloat().coerceAtLeast(10f), paint)
            paint.alpha = 255; c.drawCircle(x, y, 9f, paint)
        }
        paint.textSize = 26f
        for (p in players) {
            val d = WorldGen.distanceM(lat, lon, p.lat, p.lon).toFloat().coerceAtMost(500f)
            val b = Math.toRadians(WorldGen.bearingDeg(lat, lon, p.lat, p.lon))
            val x = cx + (sin(b) * d * scale).toFloat(); val y = cy - (cos(b) * d * scale).toFloat()
            paint.color = Color.rgb(90, 160, 255); paint.alpha = 70; c.drawCircle(x, y, 26f, paint)
            paint.alpha = 255; c.drawCircle(x, y, 10f, paint)
            paint.color = Color.WHITE; c.drawText("${p.name} ${p.level}", x + 14f, y - 12f, paint)
        }
        paint.color = Color.rgb(80, 200, 255); c.drawCircle(cx, cy, 12f, paint)
        paint.color = Color.WHITE; paint.textSize = 26f
        c.drawText("orange: enemy   purple: elite   yellow: loot   blue: players", 16f, height - 12f, paint)
    }
}
