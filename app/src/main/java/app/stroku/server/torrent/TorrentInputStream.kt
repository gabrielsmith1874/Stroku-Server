package app.stroku.server.torrent

import app.stroku.server.stream.pieceAt
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Bytes [start]..[end] of one file in a torrent, read as pieces arrive. Each
 * read waits for the piece under the cursor and gives the next [aheadBytes]
 * deadlines, so the player gets data in order while the rest downloads.
 */
class TorrentInputStream(
    private val torrent: ActiveTorrent,
    private val fileIdx: Int,
    start: Long,
    private val end: Long,
    private val aheadBytes: Long = 16L * 1024 * 1024,
    private val waitMs: Long = 120_000,
) : InputStream() {
    private var position = start
    private var file: RandomAccessFile? = null
    @Volatile private var closed = false
    private val fileOffset = torrent.info.files().fileOffset(fileIdx)
    private val pieceLength = torrent.info.pieceLength()
    private val lastPiece = torrent.info.numPieces() - 1

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xff
    }

    // NanoHTTPD drops errors raised while it sends a body; log them so a stalled
    // stream can be diagnosed with adb logcat -s StrokuServer.
    override fun read(b: ByteArray, off: Int, len: Int): Int = try {
        readPiece(b, off, len)
    } catch (e: Exception) {
        if (!closed) android.util.Log.w("StrokuServer", "read at $position failed", e)
        throw e
    }

    private fun readPiece(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("closed")
        if (position > end) return -1
        val piece = pieceAt(fileOffset, position, pieceLength)
        awaitPiece(piece)
        // Read no further than this piece; the next call waits for the next one.
        val pieceEnd = (piece + 1L) * pieceLength - fileOffset - 1
        val count = minOf(len.toLong(), end - position + 1, pieceEnd - position + 1).toInt()
        val f = file ?: RandomAccessFile(torrent.fileOnDisk(fileIdx), "r").also { file = it }
        f.seek(position)
        val n = f.read(b, off, count)
        if (n > 0) position += n
        return n
    }

    private fun awaitPiece(piece: Int) {
        val handle = torrent.handle
        if (handle.havePiece(piece)) return
        val ahead = (aheadBytes / pieceLength).toInt().coerceAtLeast(2)
        for (i in 0..ahead) {
            val p = piece + i
            if (p > lastPiece) break
            if (!handle.havePiece(p)) handle.setPieceDeadline(p, 1000 + i * 250)
        }
        val deadline = System.currentTimeMillis() + waitMs
        while (!handle.havePiece(piece)) {
            if (closed) throw IOException("closed")
            if (System.currentTimeMillis() > deadline) throw IOException("Piece $piece did not arrive in ${waitMs / 1000} s")
            Thread.sleep(100)
        }
    }

    override fun close() {
        closed = true
        file?.close()
    }
}
