package app.stroku.server.server

import app.stroku.server.BuildConfig
import app.stroku.server.stream.Route
import app.stroku.server.stream.mimeFor
import app.stroku.server.stream.parseRange
import app.stroku.server.stream.parseRoute
import app.stroku.server.torrent.TorrentEngine
import app.stroku.server.torrent.TorrentInputStream
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream

/**
 * HTTP side of the app on [PORT]: GET/HEAD /{infoHash}/{fileIdx} streams a file
 * with Range support, GET /{infoHash}/{fileIdx}/stats.json starts the torrent and
 * reports when it is ready to play, GET /status identifies the server to the Roku app.
 */
class StreamServer(private val engine: TorrentEngine, private val onRequest: (String) -> Unit) : NanoHTTPD(PORT) {

    override fun serve(session: IHTTPSession): Response {
        val route = parseRoute(session.uri, session.parameters)
        return try {
            when (route) {
                Route.Status -> json("""{"app":"stroku-server","version":"${BuildConfig.VERSION_NAME}"}""")
                Route.NotFound -> plain(Response.Status.NOT_FOUND, "Not found")
                is Route.Stream -> stream(session, route)
                is Route.Stats -> engine.prepare(route.infoHash, route.trackers, route.fileIdx).let { stats ->
                    if (stats.name.isNotEmpty()) onRequest(stats.name)
                    json(stats.toJson())
                }
            }
        } catch (e: Exception) {
            plain(Response.Status.INTERNAL_ERROR, e.message ?: "Stream failed")
        }
    }

    private fun stream(session: IHTTPSession, route: Route.Stream): Response {
        val torrent = engine.open(route.infoHash, route.trackers)
        val idx = torrent.select(route.fileIdx)
        val file = torrent.files[idx]
        onRequest(torrent.name)
        val rangeHeader = session.headers["range"]
        val range = parseRange(rangeHeader, file.size)
            ?: return plain(Response.Status.RANGE_NOT_SATISFIABLE, "Bad range").apply {
                addHeader("Content-Range", "bytes */${file.size}")
            }
        val status = if (rangeHeader == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT
        val body = if (session.method == Method.HEAD) ByteArrayInputStream(ByteArray(0))
        else TorrentInputStream(torrent, idx, range.start, range.end)
        return newFixedLengthResponse(status, mimeFor(file.path), body, range.length).apply {
            addHeader("Accept-Ranges", "bytes")
            if (rangeHeader != null) addHeader("Content-Range", "bytes ${range.start}-${range.end}/${file.size}")
            addHeader("Access-Control-Allow-Origin", "*")
        }
    }

    private fun json(body: String) = newFixedLengthResponse(Response.Status.OK, "application/json", body).apply {
        addHeader("Access-Control-Allow-Origin", "*")
    }

    private fun plain(status: Response.Status, text: String) = newFixedLengthResponse(status, "text/plain", text)

    companion object {
        /** Stremio's streaming server port, so the URLs look the same. */
        const val PORT = 11470
    }
}
