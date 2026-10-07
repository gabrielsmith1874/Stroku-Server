package app.stroku.server.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamLogicTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun routesStreamsStatusAndRejectsTheRest() {
        assertEquals(Route.Stream(hash, 2, emptyList()), parseRoute("/$hash/2", emptyMap()))
        assertEquals(Route.Stream(hash, -1, emptyList()), parseRoute("/${hash.uppercase()}/-1", emptyMap()))
        assertEquals(
            Route.Stream(hash, 0, listOf("udp://a:1", "udp://b:2")),
            parseRoute("/$hash/0", mapOf("tr" to listOf("udp://a:1", "udp://b:2"))),
        )
        assertEquals(Route.Status, parseRoute("/status", emptyMap()))
        assertEquals(Route.NotFound, parseRoute("/nothex/0", emptyMap()))
        assertEquals(Route.NotFound, parseRoute("/$hash/x", emptyMap()))
        assertEquals(Route.NotFound, parseRoute("/$hash", emptyMap()))
    }

    @Test
    fun rangesFollowRfc7233() {
        assertEquals(ByteRange(0, 999), parseRange(null, 1000))
        assertEquals(ByteRange(0, 999), parseRange("bytes=0-", 1000))
        assertEquals(ByteRange(100, 199), parseRange("bytes=100-199", 1000))
        assertEquals(ByteRange(500, 999), parseRange("bytes=500-5000", 1000))
        assertEquals(ByteRange(900, 999), parseRange("bytes=-100", 1000))
        assertEquals(ByteRange(0, 999), parseRange("bytes=-5000", 1000))
        assertNull("starts past the end", parseRange("bytes=1000-", 1000))
        assertNull("garbage", parseRange("items=1-2", 1000))
        assertNull("reversed", parseRange("bytes=5-1", 1000))
        assertEquals(1000L, ByteRange(0, 999).length)
    }

    @Test
    fun picksTheRequestedFileElseTheLargestVideo() {
        val files = listOf(
            TorrentFile("Sample/sample.mkv", 50),
            TorrentFile("Movie.2026.1080p.mkv", 4000),
            TorrentFile("Movie.nfo", 1),
            TorrentFile("extras.zip", 9000),
        )
        assertEquals(0, pickFile(files, 0))
        assertEquals(1, pickFile(files, -1))
        assertEquals("out of range falls back", 1, pickFile(files, 9))
        assertEquals("no video: largest file", 1, pickFile(listOf(TorrentFile("a.txt", 1), TorrentFile("b.bin", 5)), -1))
    }

    @Test
    fun mapsFileBytesToPieces() {
        // A file starting 100 bytes into the torrent, 64-byte pieces.
        assertEquals(1..1, pieceSpan(fileOffset = 100, start = 0, end = 20, pieceLength = 64))
        assertEquals(1..3, pieceSpan(fileOffset = 100, start = 0, end = 120, pieceLength = 64))
        assertEquals(1, pieceAt(fileOffset = 100, position = 27, pieceLength = 64))
        assertEquals(2, pieceAt(fileOffset = 100, position = 28, pieceLength = 64))
    }

    @Test
    fun mimeFollowsTheExtension() {
        assertEquals("video/x-matroska", mimeFor("a/b/Movie.MKV"))
        assertEquals("video/mp4", mimeFor("movie.mp4"))
        assertEquals("application/octet-stream", mimeFor("movie.xyz"))
    }
}
