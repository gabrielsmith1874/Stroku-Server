package app.stroku.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import app.stroku.server.server.StreamServer
import app.stroku.server.stream.pickLanAddress
import app.stroku.server.torrent.TorrentEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.NetworkInterface

data class ServerState(
    val running: Boolean = false,
    val url: String = "",
    val title: String = "",
    val progress: Float = 0f,
    val downloadBps: Int = 0,
    val peers: Int = 0,
)

/**
 * Foreground service that keeps the streaming server alive while the phone
 * screen is off: it holds a Wi-Fi lock and a partial wake lock, and frees the
 * torrent cache when stopped.
 */
class StreamService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: TorrentEngine? = null
    private var server: StreamServer? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var ticker: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server == null) start()
        return START_STICKY
    }

    private fun start() {
        val url = "http://${wifiAddress(this) ?: "0.0.0.0"}:${StreamServer.PORT}"
        startForeground(NOTIFICATION_ID, notification(url), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val cache = File(cacheDir, "torrents").apply { mkdirs() }
        val e = TorrentEngine(cache).also { engine = it }
        server = StreamServer(e) { title -> state.value = state.value.copy(title = title) }.also {
            it.start(30_000, false)
        }
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "stroku:stream").apply { acquire() }
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stroku:stream").apply { acquire() }
        state.value = ServerState(running = true, url = url)
        ticker = scope.launch {
            while (isActive) {
                val t = e.current
                if (t != null) {
                    val s = t.handle.status()
                    state.value = state.value.copy(title = t.name, progress = s.progress(), downloadBps = s.downloadRate(), peers = s.numPeers())
                }
                delay(1000)
            }
        }
    }

    override fun onDestroy() {
        ticker?.cancel()
        server?.stop()
        server = null
        engine?.stop()
        engine = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        state.value = ServerState()
        super.onDestroy()
    }

    private fun notification(url: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_stream)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(url)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    companion object {
        const val ACTION_STOP = "app.stroku.server.STOP"
        private const val CHANNEL = "server"
        private const val NOTIFICATION_ID = 1
        val state = MutableStateFlow(ServerState())
        val stateFlow: StateFlow<ServerState> get() = state

        /** The phone's IPv4 address on the current network, or null without one. */
        // Not the active network: with a VPN on, that is the VPN, whose address
        // the Roku cannot reach. Take the Wi-Fi (or Ethernet) network's own.
        @Suppress("DEPRECATION")
        fun wifiAddress(context: Context): String? {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val lan = cm.allNetworks.filter { network ->
                val caps = cm.getNetworkCapabilities(network)
                caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
            return lan.firstNotNullOfOrNull { network -> cm.getLinkProperties(network)?.let { props -> pickLanAddress(props.linkAddresses.map { it.address }) } }
                ?: pickLanAddress(NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { it.inetAddresses.toList() })
        }
    }
}
