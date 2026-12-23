package com.anchor.app.testutil

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

internal class LocalTestHttpServer(
    private val handler: (path: String, body: String) -> Response
) : Closeable {
    data class Response(
        val status: Int,
        val body: String,
        val contentType: String = "application/json",
        val bytes: ByteArray? = null
    )

    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val worker = Thread {
        while (!server.isClosed) {
            try {
                server.accept().use { socket -> serve(socket) }
            } catch (_: Exception) {
                if (!server.isClosed) continue
            }
        }
    }.apply { name = "anchor-test-http-server"; isDaemon = true }

    val baseUrl: String get() = "http://localhost:${server.localPort}/"

    fun start(): LocalTestHttpServer {
        worker.start()
        return this
    }

    private fun serve(socket: Socket) {
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        val path = requestLine.split(' ').getOrNull(1) ?: "/"
        var contentLength = 0
        while (true) {
            val header = reader.readLine() ?: break
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = header.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        val body = CharArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = reader.read(body, offset, contentLength - offset)
            if (read <= 0) break
            offset += read
        }
        val response = runCatching { handler(path, String(String(body, 0, offset).toByteArray(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)) }
            .getOrElse { Response(500, """{"error":"test server handler failed"}""") }
        val bytes = (response.bytes ?: response.body.toByteArray(StandardCharsets.UTF_8))
        val phrase = when (response.status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Test Response"
        }
        val headers = "HTTP/1.1 ${response.status} $phrase\r\n" +
            "Content-Type: ${response.contentType}\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(headers.toByteArray(StandardCharsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    override fun close() {
        runCatching { server.close() }
        runCatching { worker.join(1000) }
    }
}
