package app.stroku.server.stream

import org.junit.Assert.assertEquals
import org.junit.Test

class WarmupTest {
    private val hash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"

    @Test
    fun statsRouteSharesTheStreamPath() {
        assertEquals(Route.Stats(hash, 2, listOf("udp://t")), parseRoute("/$hash/2/stats.json", mapOf("tr" to listOf("udp://t"))))
        assertEquals(Route.Stats(hash, -1, emptyList()), parseRoute("/${hash.uppercase()}/-1/stats.json", emptyMap()))
        assertEquals(Route.NotFound, parseRoute("/$hash/2/other.json", emptyMap()))
    }

    @Test
    fun warmPiecesCoverTheStartAndEndOfTheFile() {
        // 1 MiB pieces; the file starts 512 KiB into piece 3 and is 20 MiB long.
        val mib = 1024L * 1024
        val pieces = warmPieces(fileOffset = 3 * mib + mib / 2, fileSize = 20 * mib, pieceLength = mib.toInt(), headBytes = 4 * mib, tailBytes = 2 * mib)
        assertEquals((3..7).toList() + (21..23).toList(), pieces)
    }

    @Test
    fun warmPiecesOfASmallFileAreItsPiecesOnce() {
        assertEquals(listOf(0, 1), warmPieces(fileOffset = 0, fileSize = 1500, pieceLength = 1024, headBytes = 4096, tailBytes = 4096))
    }
}
