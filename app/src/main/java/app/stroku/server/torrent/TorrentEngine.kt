package app.stroku.server.torrent

import app.stroku.server.stream.TorrentFile
import app.stroku.server.stream.pickFile
import app.stroku.server.stream.warmPieces
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.io.IOException

/** One torrent being streamed: its metadata, handle, and where its files land. */
class ActiveTorrent(val infoHash: String, val info: TorrentInfo, val handle: TorrentHandle, val dir: File) {
    val name: String get() = info.name()
    val files: List<TorrentFile> =
        (0 until info.numFiles()).map { TorrentFile(info.files().filePath(it), info.files().fileSize(it)) }

    @Volatile var fileIdx: Int = -1
        private set

    /** Pieces the player needs first for the selected file (see warmPieces). */
    @Volatile var warm: List<Int> = emptyList()
        private set

    fun select(requested: Int): Int {
        val idx = pickFile(files, requested)
        if (idx != fileIdx) {
            handle.prioritizeFiles(Array(files.size) { if (it == idx) Priority.DEFAULT else Priority.IGNORE })
            fileIdx = idx
            warm = warmPieces(info.files().fileOffset(idx), files[idx].size, info.pieceLength(), HEAD_BYTES, TAIL_BYTES)
            warm.forEachIndexed { i, p -> handle.setPieceDeadline(p, 500 + i * 100) }
        }
        return idx
    }

    fun stats(): StreamStats {
        val status = handle.status()
        val done = warm.count { handle.havePiece(it) }
        return StreamStats(
            state = if (warm.isNotEmpty() && done == warm.size) "ready" else "buffering",
            name = name,
            peers = status.numPeers(),
            downloadBps = status.downloadRate().toLong(),
            warmPercent = if (warm.isEmpty()) 0 else done * 100 / warm.size,
        )
    }

    companion object {
        const val HEAD_BYTES = 8L * 1024 * 1024
        const val TAIL_BYTES = 4L * 1024 * 1024
    }

    fun fileOnDisk(idx: Int) = File(dir, info.files().filePath(idx))
}

/** What /stats.json reports. state: metadata (finding the torrent), buffering, ready, error. */
data class StreamStats(
    val state: String,
    val name: String = "",
    val peers: Int = 0,
    val downloadBps: Long = 0,
    val warmPercent: Int = 0,
    val error: String = "",
) {
    fun toJson(): String = org.json.JSONObject()
        .put("state", state).put("name", name).put("peers", peers).put("downloadBps", downloadBps)
        .put("warmPercent", warmPercent).put("error", error).toString()
}

/**
 * Wraps a libtorrent session for streaming: one torrent at a time (a Roku
 * plays one stream), sequential download, files cached under [cacheDir] and
 * deleted when the torrent is replaced or the service stops.
 */
class TorrentEngine(private val cacheDir: File) {
    private var session: SessionManager? = null
    @Volatile var current: ActiveTorrent? = null
        private set

    @Synchronized
    private fun session(): SessionManager = session ?: SessionManager(false).also {
        val settings = SettingsPack().connectionsLimit(200).activeDownloads(2)
        settings.setEnableDht(true)
        it.start(SessionParams(settings))
        session = it
    }

    /** The torrent for [infoHash], fetching its metadata first (blocks up to [timeoutSec]). */
    @Synchronized
    fun open(infoHash: String, trackers: List<String>, timeoutSec: Int = 60): ActiveTorrent {
        current?.let { if (it.infoHash == infoHash) return it }
        closeCurrent()
        val s = session()
        val magnet = buildString {
            append("magnet:?xt=urn:btih:").append(infoHash)
            (trackers + DEFAULT_TRACKERS).distinct().forEach { append("&tr=").append(java.net.URLEncoder.encode(it, "UTF-8")) }
        }
        val dir = File(cacheDir, infoHash).apply { mkdirs() }
        val data = s.fetchMagnet(magnet, timeoutSec, dir)
            ?: throw IOException("No peers sent the torrent's metadata within $timeoutSec s")
        val info = TorrentInfo.bdecode(data)
        val none = Array(info.numFiles()) { Priority.IGNORE }
        s.download(info, dir, null, none, null, TorrentFlags.SEQUENTIAL_DOWNLOAD)
        val handle = s.find(info.infoHash()) ?: throw IOException("libtorrent did not add the torrent")
        return ActiveTorrent(infoHash, info, handle, dir).also { current = it }
    }

    @Volatile private var opening: String? = null
    @Volatile private var failed: Pair<String, String>? = null

    /**
     * Starts [infoHash] in the background if needed and reports how ready it is,
     * without blocking: the Roku polls this before opening its player.
     */
    fun prepare(infoHash: String, trackers: List<String>, fileIdx: Int): StreamStats {
        current?.takeIf { it.infoHash == infoHash }?.let { it.select(fileIdx); return it.stats() }
        failed?.takeIf { it.first == infoHash }?.let { failed = null; return StreamStats("error", error = it.second) }
        if (opening != infoHash) {
            opening = infoHash
            Thread {
                try {
                    open(infoHash, trackers).select(fileIdx)
                } catch (e: Exception) {
                    failed = infoHash to (e.message ?: "Could not start the torrent")
                } finally {
                    if (opening == infoHash) opening = null
                }
            }.start()
        }
        return StreamStats("metadata")
    }

    @Synchronized
    fun closeCurrent() {
        val t = current ?: return
        current = null
        runCatching { session?.remove(t.handle) }
        t.dir.deleteRecursively()
    }

    @Synchronized
    fun stop() {
        closeCurrent()
        session?.stop()
        session = null
        cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    companion object {
        // Public trackers added to every magnet so peers are found without DHT warm-up.
        val DEFAULT_TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
        )
    }
}
