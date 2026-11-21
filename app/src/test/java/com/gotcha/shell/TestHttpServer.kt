package com.gotcha.shell

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A one-request-at-a-time HTTP/1.1 server on loopback, so the download tests
 * need neither a library nor a phone. `com.sun.net.httpserver` is not on the
 * Android unit-test classpath, which is why this exists.
 *
 * It answers every request with `Connection: close`, so a client that keeps
 * its connection open still gets a complete body.
 */
class TestHttpServer(private val handler: (Request) -> Response) : AutoCloseable {

    data class Request(val path: String, val headers: Map<String, String>)

    data class Response(
        val status: Int = 200,
        val body: ByteArray = ByteArray(0),
        val contentType: String = "application/octet-stream",
    )

    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))

    val port: Int get() = server.localPort
    val url: String get() = "http://127.0.0.1:$port"

    private val worker = thread(name = "test-http", isDaemon = true) {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            socket.use(::serve)
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = input.readLine() ?: return
        val path = requestLine.split(' ').getOrElse(1) { "/" }
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = input.readLine()
            if (line.isNullOrEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val response = handler(Request(path, headers))
        val output = socket.getOutputStream()
        val head = "HTTP/1.1 ${response.status} ${reason(response.status)}\r\n" +
            "Content-Length: ${response.body.size}\r\n" +
            "Content-Type: ${response.contentType}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        output.write(response.body)
        output.flush()
    }

    private fun reason(status: Int) = when (status) {
        200 -> "OK"
        404 -> "Not Found"
        else -> "Error"
    }

    override fun close() {
        server.close()
        worker.join(5_000)
    }
}
