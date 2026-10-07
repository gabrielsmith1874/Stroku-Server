package app.stroku.server

import android.Manifest
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import app.stroku.server.databinding.ActivityMainBinding
import app.stroku.server.databinding.ItemRokuBinding
import app.stroku.server.roku.RokuDevice
import app.stroku.server.roku.discoverRokus
import app.stroku.server.roku.pairWithRoku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        // targetSdk 35+ draws edge to edge; keep content clear of the system bars.
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)

        ui.toggle.setOnClickListener {
            val running = StreamService.stateFlow.value.running
            val intent = Intent(this, StreamService::class.java)
            if (running) startService(intent.setAction(StreamService.ACTION_STOP)) else startForegroundService(intent)
        }
        ui.findRokus.setOnClickListener { findRokus() }
        ui.sendIp.setOnClickListener {
            val ip = ui.rokuIp.text.toString().trim()
            if (ip.isNotEmpty()) send(ip, ip)
        }

        lifecycleScope.launch {
            StreamService.stateFlow.collect { render(it) }
        }
    }

    private fun render(s: ServerState) {
        ui.status.text = getString(if (s.running) R.string.status_running else R.string.status_stopped)
        ui.address.text = s.url
        ui.address.isVisible = s.running
        ui.toggle.text = getString(if (s.running) R.string.stop else R.string.start)
        ui.connectCard.isVisible = s.running
        ui.nowCard.isVisible = s.running && s.title.isNotEmpty()
        ui.nowTitle.text = s.title
        ui.nowStats.text = getString(R.string.now_stats, (s.progress * 100).toInt(), s.downloadBps / 1_000_000.0, s.peers)
    }

    private fun findRokus() {
        ui.findRokus.isEnabled = false
        ui.rokuHint.setText(R.string.searching)
        lifecycleScope.launch {
            val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            val lock = wifi.createMulticastLock("stroku:ssdp").apply { acquire() }
            val found = try {
                withContext(Dispatchers.IO) { discoverRokus() }
            } finally {
                lock.release()
            }
            ui.findRokus.isEnabled = true
            ui.rokuHint.setText(if (found.isEmpty()) R.string.no_rokus else R.string.pick_roku)
            ui.rokuList.removeAllViews()
            found.forEach { addRoku(it) }
        }
    }

    private fun addRoku(device: RokuDevice) {
        val row = ItemRokuBinding.inflate(LayoutInflater.from(this), ui.rokuList, true)
        row.name.text = device.name
        row.ip.text = device.ip
        row.send.setOnClickListener { send(device.ip, device.name) }
    }

    private fun send(ip: String, name: String) {
        val state = StreamService.stateFlow.value
        if (!state.running) {
            Toast.makeText(this, R.string.start_first, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) { pairWithRoku(ip, state.url) }
            val text = error ?: getString(R.string.paired, name)
            Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
        }
    }
}
