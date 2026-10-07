package app.stroku.server.stream

// Pure request and torrent math, kept free of Android and libtorrent so it can
// be unit tested (StreamLogicTest).

sealed interface Route {
    /** GET/HEAD /{infoHash}/{fileIdx}: the same paths Stremio's streaming server uses. */
    data class Stream(val infoHash: String, val fileIdx: Int, val trackers: List<String>) : Route
    /** GET /status: lets the Roku app check the server is this app and reachable. */
    data object Status : Route
    /** GET /{infoHash}/{fileIdx}/stats.json: how ready the file is to play (Stremio uses the same path). */
    data class Stats(val infoHash: String, val fileIdx: Int, val trackers: List<String>) : Route
    data object NotFound : Route
}

private val hashRe = Regex("^[0-9a-fA-F]{40}$")

fun parseRoute(path: String, query: Map<String, List<String>>): Route {
    if (path == "/status") return Route.Status
    val parts = path.trim('/').split('/')
    if (parts.size !in 2..3 || !hashRe.matches(parts[0])) return Route.NotFound
    val idx = parts[1].toIntOrNull() ?: return Route.NotFound
    val trackers = query["tr"].orEmpty()
    return when {
        parts.size == 2 -> Route.Stream(parts[0].lowercase(), idx, trackers)
        parts[2] == "stats.json" -> Route.Stats(parts[0].lowercase(), idx, trackers)
        else -> Route.NotFound
    }
}

data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1
}

/** The bytes a Range header asks for, clamped to [size]; null when unsatisfiable. */
fun parseRange(header: String?, size: Long): ByteRange? {
    if (header == null) return ByteRange(0, size - 1)
    val m = Regex("""^bytes=(\d*)-(\d*)$""").find(header.trim()) ?: return null
    val (a, b) = m.destructured
    return when {
        a.isEmpty() && b.isEmpty() -> null
        a.isEmpty() -> ByteRange(maxOf(0, size - b.toLong()), size - 1)
        else -> {
            val start = a.toLong()
            val end = if (b.isEmpty()) size - 1 else minOf(b.toLong(), size - 1)
            if (start >= size || end < start) null else ByteRange(start, end)
        }
    }
}

data class TorrentFile(val path: String, val size: Long)

private val videoExt = setOf("mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "wmv")

/** The requested file if it exists, else the largest video file, else the largest file. */
fun pickFile(files: List<TorrentFile>, requested: Int): Int {
    if (requested in files.indices) return requested
    val videos = files.indices.filter { files[it].path.substringAfterLast('.').lowercase() in videoExt }
    val pool = videos.ifEmpty { files.indices.toList() }
    return pool.maxBy { files[it].size }
}

fun pieceAt(fileOffset: Long, position: Long, pieceLength: Int): Int = ((fileOffset + position) / pieceLength).toInt()

fun pieceSpan(fileOffset: Long, start: Long, end: Long, pieceLength: Int): IntRange =
    pieceAt(fileOffset, start, pieceLength)..pieceAt(fileOffset, end, pieceLength)

fun mimeFor(path: String): String = when (path.substringAfterLast('.').lowercase()) {
    "mkv" -> "video/x-matroska"
    "mp4", "m4v" -> "video/mp4"
    "mov" -> "video/quicktime"
    "webm" -> "video/webm"
    "avi" -> "video/x-msvideo"
    "ts", "m2ts" -> "video/mp2t"
    else -> "application/octet-stream"
}

/**
 * The address a Roku on the same Wi-Fi can reach: a private LAN IPv4 (10/8,
 * 172.16/12, 192.168/16) first, since a VPN (Tailscale's 100.64/10, for one)
 * also hands the phone an IPv4 the Roku cannot route to.
 */
fun pickLanAddress(addresses: List<java.net.InetAddress>): String? {
    val v4 = addresses.filterIsInstance<java.net.Inet4Address>().filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
    return (v4.firstOrNull { it.isSiteLocalAddress } ?: v4.firstOrNull())?.hostAddress
}

/**
 * Pieces a player needs before it starts: the first [headBytes] of the file
 * and the last [tailBytes], where MP4 and MKV often keep their index. Fetched
 * first so the Roku does not time out while a new torrent finds peers.
 */
fun warmPieces(fileOffset: Long, fileSize: Long, pieceLength: Int, headBytes: Long, tailBytes: Long): List<Int> {
    val last = fileSize - 1
    val head = pieceSpan(fileOffset, 0, minOf(headBytes, fileSize) - 1, pieceLength)
    val tail = pieceSpan(fileOffset, maxOf(0, fileSize - tailBytes), last, pieceLength)
    return (head + tail).distinct().sorted()
}
