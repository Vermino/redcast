package com.oak404.redcast.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSink
import okio.buffer
import okio.sink
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Serves clips to the Cast receiver from this phone over the local network.
 *
 * The media host answers 403 to any request with the receiver's gstatic.com Referer, and a
 * receiver can't turn that header off. The phone sends none, so it fetches each clip and passes
 * the bytes along. Requests need the random per-session token and can only name a media file
 * on [mediaBase], so this isn't an open proxy for other devices on the network.
 *
 * Anything on the network can still connect, so a connection gets a fixed time to say what it
 * wants, a stalled reader is dropped, and one address can only hold so many connections: a
 * device that opens them and sits there can't keep the receiver out.
 */
class CastRelay(
    private val http: OkHttpClient,
    private val mediaBase: String = MEDIA_BASE,
    private val headTimeoutMs: Int = HEAD_TIMEOUT_MS,
) {
    private val token = ByteArray(16).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private var server: ServerSocket? = null
    private var workers: ExecutorService? = null
    private var baseUrl: String? = null
    private val open = ConcurrentHashMap.newKeySet<Socket>()

    /** Starts listening on [address], the phone's address on the network the receiver is on. */
    @Synchronized
    fun start(address: InetAddress) {
        if (server != null) return
        val socket = ServerSocket(0, BACKLOG, address)
        // A receiver holds a few connections at once; the cap keeps anything else on the network
        // from tying up threads without end. One more thread accepts.
        val pool = ThreadPoolExecutor(1, MAX_CONNECTIONS + 1, 30L, TimeUnit.SECONDS, SynchronousQueue())
        val clients = open
        server = socket
        workers = pool
        baseUrl = "http://${address.hostAddress}:${socket.localPort}/$token"
        pool.execute {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                clients += client
                val crowded = clients.count { it.inetAddress == client.inetAddress } > MAX_PER_ADDRESS
                try {
                    if (crowded) throw RejectedExecutionException()
                    pool.execute { serve(client) }
                } catch (_: RejectedExecutionException) {
                    clients -= client
                    runCatching { client.close() }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        workers?.shutdownNow()
        // Interrupting a worker doesn't end a read or a write it is blocked in; closing does.
        open.forEach { runCatching { it.close() } }
        open.clear()
        server = null
        workers = null
        baseUrl = null
    }

    /** The address the receiver should use for [mediaUrl], or null if it can't be relayed. */
    @Synchronized
    fun relayUrl(mediaUrl: String): String? {
        val base = baseUrl ?: return null
        if (!mediaUrl.startsWith("$mediaBase/")) return null
        val name = mediaUrl.removePrefix("$mediaBase/")
        return if (MEDIA_NAME.matches(name)) "$base/$name" else null
    }

    private fun serve(client: Socket) {
        try {
            client.use {
                it.soTimeout = headTimeoutMs
                val request = readRequest(BufferedInputStream(it.getInputStream())) ?: return
                // Okio closes the socket under a write that waits this long on a reader.
                val out = it.sink().apply { timeout().timeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.buffer()
                respond(request, out)
                out.flush()
            }
        } catch (_: IOException) {
            // The receiver drops connections as it seeks and moves between clips.
        } catch (_: IllegalArgumentException) {
            // A header OkHttp won't send on (odd characters in Range): drop the request, not the app.
        } finally {
            open -= client
        }
    }

    private fun respond(request: RelayRequest, out: BufferedSink) {
        if (request.method == "OPTIONS") {
            out.writeHead("204 No Content", listOf("Access-Control-Allow-Headers" to "Range"))
            return
        }
        val name = mediaNameIn(request.path)
        if (name == null || request.method !in setOf("GET", "HEAD")) {
            out.writeHead("404 Not Found", listOf("Content-Length" to "0"))
            return
        }

        val upstream = Request.Builder()
            .url("$mediaBase/$name")
            .method(request.method, null)
            // Keeps byte ranges and Content-Length exact.
            .header("Accept-Encoding", "identity")
            .apply { request.range?.let { header("Range", it) } }
            .build()

        http.newCall(upstream).execute().use { response ->
            val headers = FORWARDED_HEADERS.mapNotNull { key -> response.header(key)?.let { key to it } }
            out.writeHead("${response.code} ${response.message.ifEmpty { "OK" }}", headers)
            if (request.method == "GET") response.body?.source()?.let(out::writeAll)
        }
    }

    private fun mediaNameIn(path: String): String? {
        val prefix = "/$token/"
        if (!path.startsWith(prefix)) return null
        return path.removePrefix(prefix).takeIf(MEDIA_NAME::matches)
    }

    private fun readRequest(input: InputStream): RelayRequest? {
        // The socket's own timeout is per read, which a sender of one byte at a time never hits.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headTimeoutMs.toLong())
        val lines = generateSequence { readLine(input, deadline) }.takeWhile { it.isNotEmpty() }
            .take(MAX_HEADER_LINES).toList()
        val parts = lines.firstOrNull()?.split(' ') ?: return null
        if (parts.size < 2) return null
        val range = lines.drop(1).firstOrNull { it.startsWith("range:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        return RelayRequest(parts[0], parts[1], range)
    }

    private fun readLine(input: InputStream, deadline: Long): String? {
        val line = StringBuilder()
        while (line.length < MAX_LINE_LENGTH) {
            if (System.nanoTime() > deadline) throw IOException("Request took too long")
            when (val byte = input.read()) {
                -1 -> return if (line.isEmpty()) null else line.toString()
                '\n'.code -> return line.toString().trimEnd('\r')
                else -> line.append(byte.toChar())
            }
        }
        return null
    }

    private fun BufferedSink.writeHead(status: String, headers: List<Pair<String, String>>) {
        val head = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { (key, value) -> append(key).append(": ").append(value).append("\r\n") }
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
            append("Connection: close\r\n\r\n")
        }
        writeString(head, Charsets.ISO_8859_1)
        flush()
    }

    private class RelayRequest(val method: String, val path: String, val range: String?)

    private companion object {
        const val MEDIA_BASE = "https://media.redgifs.com"
        const val BACKLOG = 16
        const val MAX_CONNECTIONS = 32
        const val MAX_PER_ADDRESS = 16
        const val HEAD_TIMEOUT_MS = 10_000
        const val WRITE_TIMEOUT_MS = 30_000L
        const val MAX_HEADER_LINES = 64
        const val MAX_LINE_LENGTH = 8192
        val MEDIA_NAME = Regex("[A-Za-z0-9-]+\\.(mp4|jpg)")
        val FORWARDED_HEADERS =
            listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")
    }
}
