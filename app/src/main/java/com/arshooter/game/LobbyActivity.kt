package com.arshooter.game

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

/** Host or join a game on the same Wi-Fi or hotspot. No internet needed. */
class LobbyActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var status: TextView
    private lateinit var found: LinearLayout
    private val nsd by lazy { getSystemService(NsdManager::class.java) }
    private var lock: WifiManager.MulticastLock? = null
    private var registered: NsdManager.RegistrationListener? = null
    private var discovering: NsdManager.DiscoveryListener? = null
    private val ui = Handler(Looper.getMainLooper())
    private var hosting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lock = getSystemService(WifiManager::class.java)?.createMulticastLock("arshooter")?.apply { setReferenceCounted(false); acquire() }
        col = column()
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(20, 23, 15)); addView(col) })
        showStart()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from a fight ends that game.
        if (Net.role != Net.Role.NONE && !hosting) { Net.close(); showStart() }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopNsd(); lock?.release()
        if (isFinishing) Net.close()
    }

    private fun showStart() {
        stopNsd(); Net.close(); hosting = false
        col.removeAllViews()
        col.addView(label("Multiplayer", 30f, true))
        col.addView(label("Play with 2–4 phones standing near each other. No internet needed: everyone joins the same Wi-Fi, or one phone turns on its hotspot and the others connect to it.", 15f))
        val pvp = CheckBox(this).apply { text = "Zone clash: players can shoot each other too"; setTextColor(Color.WHITE) }
        col.addView(label("Host a game", 22f, true).apply { setPadding(0, dp(24), 0, 0) })
        col.addView(pvp)
        col.addView(button("Host: wave survival") { host(Mode.WAVES, pvp.isChecked) })
        col.addView(button("Host: zombie infection") { host(Mode.ZOMBIES, pvp.isChecked) })
        col.addView(label("Join a game", 22f, true).apply { setPadding(0, dp(24), 0, 0) })
        status = label("Looking for games nearby...", 15f)
        found = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(status); col.addView(found)
        val ip = EditText(this).apply {
            hint = "Or type the host's address, e.g. 192.168.43.1"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        col.addView(ip)
        col.addView(button("Join by address") { join(ip.text.toString().trim()) })
        col.addView(button("Back") { finish() })
        discover()
    }

    private fun host(mode: Mode, pvp: Boolean) {
        try { Net.pvp = pvp; Net.host() } catch (e: Exception) { status.text = "Couldn't host: ${e.message}"; return }
        hosting = true
        stopNsd()
        val info = NsdServiceInfo().apply { serviceName = "AR Shooter ${android.os.Build.MODEL}"; serviceType = SERVICE; port = Net.PORT }
        registered = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }.also { runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) } }

        col.removeAllViews()
        col.addView(label("Hosting ${mode.label}" + if (pvp) " (zone clash)" else "", 26f, true))
        col.addView(label("Friends: join the same Wi-Fi or your hotspot, open Multiplayer and pick your game. If it doesn't show up, they can type this address:", 15f))
        col.addView(label(localIps().joinToString("\n").ifEmpty { "(no network: turn on Wi-Fi or hotspot)" }, 22f, true))
        val players = label("", 18f)
        col.addView(players)
        col.addView(label("When everyone is in: all stand at the same spot facing the same way. Each player calibrates and taps START right there, so your games line up.", 15f).apply { setPadding(0, dp(16), 0, 0) })
        col.addView(button("Start the game") {
            hosting = false
            startActivity(Intent(this, MainActivity::class.java).putExtra("mode", mode.name))
        })
        col.addView(button("Cancel") { showStart() })
        val tick = object : Runnable {
            override fun run() { if (!hosting) return; players.text = "Players: ${Net.peerCount + 1} of 4"; ui.postDelayed(this, 1000) }
        }
        tick.run()
    }

    private fun join(address: String) {
        if (address.isEmpty()) return
        status.text = "Connecting to $address..."
        thread {
            val err = runCatching { Net.join(address) }.exceptionOrNull()
            runOnUiThread {
                if (err != null) status.text = "Couldn't connect to $address. Check you're on the same Wi-Fi or hotspot."
                else { stopNsd(); startActivity(Intent(this, MainActivity::class.java).putExtra("mode", Mode.WAVES.name)) }
            }
        }
    }

    private fun discover() {
        val shown = HashSet<String>()
        discovering = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { runOnUiThread { status.text = "Can't search for games here. Join by address below." } }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val addr = r.host?.hostAddress ?: return
                        runOnUiThread {
                            if (!shown.add(addr)) return@runOnUiThread
                            status.text = "Games nearby:"
                            found.addView(button("Join ${r.serviceName}") { join(addr) })
                        }
                    }
                })
            }
        }.also { runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, it) } }
    }

    private fun stopNsd() {
        discovering?.let { runCatching { nsd.stopServiceDiscovery(it) } }; discovering = null
        registered?.let { runCatching { nsd.unregisterService(it) } }; registered = null
    }

    private fun localIps() = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>().map { it.hostAddress ?: "" }.filter { it.isNotEmpty() }

    companion object { const val SERVICE = "_arshooter._tcp." }
}
