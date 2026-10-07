package app.stroku.server.roku

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

data class RokuDevice(val ip: String, val name: String)

/** Rokus on the Wi-Fi, found with SSDP (needs a multicast lock held by the caller). */
fun discoverRokus(timeoutMs: Int = 3000): List<RokuDevice> {
    val search = "M-SEARCH * HTTP/1.1\r\nHost: 239.255.255.250:1900\r\nMan: \"ssdp:discover\"\r\nST: roku:ecp\r\nMX: 2\r\n\r\n".toByteArray()
    val ips = linkedSetOf<String>()
    DatagramSocket().use { socket ->
        socket.soTimeout = 500
        val group = InetAddress.getByName("239.255.255.250")
        repeat(2) { socket.send(DatagramPacket(search, search.size, group, 1900)) }
        val buf = ByteArray(2048)
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val text = String(packet.data, 0, packet.length)
                Regex("""(?i)location:\s*http://([\d.]+):8060""").find(text)?.let { ips += it.groupValues[1] }
            } catch (_: SocketTimeoutException) {
            }
        }
    }
    return ips.map { RokuDevice(it, deviceName(it) ?: it) }
}

private fun deviceName(ip: String): String? = runCatching {
    val xml = (URL("http://$ip:8060/query/device-info").openConnection() as HttpURLConnection).run {
        connectTimeout = 2000
        readTimeout = 2000
        inputStream.bufferedReader().readText()
    }
    Regex("<user-device-name>([^<]+)</user-device-name>").find(xml)?.groupValues?.get(1)
        ?: Regex("<friendly-model-name>([^<]+)</friendly-model-name>").find(xml)?.groupValues?.get(1)
}.getOrNull()

/**
 * Sends this phone's server address to Stroku on the Roku through its phone
 * setup server (port 8324, POST /server). Returns null on success, else why not.
 */
fun pairWithRoku(ip: String, serverUrl: String): String? = runCatching {
    val conn = URL("http://$ip:8324/server").openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.doOutput = true
    conn.connectTimeout = 3000
    conn.readTimeout = 5000
    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
    conn.outputStream.use { it.write("server=${URLEncoder.encode(serverUrl, "UTF-8")}".toByteArray()) }
    if (conn.responseCode in 200..299) null
    else "Stroku answered ${conn.responseCode}. Open Stroku on the Roku and try again."
}.getOrElse { e ->
    if (e is java.net.ConnectException || e is java.net.SocketTimeoutException) "Stroku is not open on that Roku (port 8324 did not answer). Open Stroku and try again."
    else "Could not reach the Roku: ${e.message}"
}
