package com.anon.sky.files

import android.content.Context
import com.anon.sky.core.AgentSafetyPolicy
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Tiny loopback HTTP server so HTML/CSS/JS in the SAF workspace can be opened
 * and tested in the device browser, which cannot read content:// trees directly.
 */
object LocalPreviewServer {
    private data class Session(val context: Context, val rootDir: String, val entryFile: String)

    private val sessions = object : LinkedHashMap<String, Session>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Session>?): Boolean = size > 20
    }
    private var serverSocket: ServerSocket? = null
    private var port: Int = 0

    fun createPreview(context: Context, htmlPath: String): Result<String> = runCatching {
        val store = WorkspaceStore(context)
        val clean = store.normalizePath(htmlPath)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Dosya yolu geçersiz: $htmlPath")
        if (!store.exists(clean)) throw IllegalStateException("Dosya depolamada bulunamadı: $clean")
        val activePort = ensureServer()
        val token = UUID.randomUUID().toString().replace("-", "").take(10)
        synchronized(sessions) {
            sessions[token] = Session(
                context = context.applicationContext,
                rootDir = clean.substringBeforeLast('/', ""),
                entryFile = clean.substringAfterLast('/')
            )
        }
        val encodedEntry = clean.substringAfterLast('/').let {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        "http://127.0.0.1:$activePort/$token/$encodedEntry"
    }

    @Synchronized
    private fun ensureServer(): Int {
        if (serverSocket != null && port > 0) return port
        // Bind explicitly to IPv4 loopback. InetAddress.getLoopbackAddress() resolves to ::1 on
        // Android while the preview URL is http://127.0.0.1:port, so browsers would get ECONNREFUSED.
        val loopbackV4 = InetAddress.getByAddress("127.0.0.1", byteArrayOf(127, 0, 0, 1))
        val socket = ServerSocket(0, 8, loopbackV4)
        serverSocket = socket
        port = socket.localPort
        thread(isDaemon = true, name = "anon-sky-preview") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true, name = "anon-sky-preview-conn") { handle(client) }
            }
        }
        return port
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 5000
            val reader = client.getInputStream().bufferedReader(Charsets.UTF_8)
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2 || !parts[0].equals("GET", ignoreCase = true)) {
                respond(client, 405, "text/plain; charset=utf-8", "Method Not Allowed".toByteArray())
                return
            }
            val path = parts[1].substringBefore('?')
            val cleanSegments = path.trimStart('/').split('/')
                .filter { it.isNotBlank() }
                .map { URLDecoder.decode(it, "UTF-8") }
            if (cleanSegments.isEmpty()) {
                respond(client, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
                return
            }
            val token = cleanSegments.first()
            val session = synchronized(sessions) { sessions[token] }
            if (session == null) {
                respond(client, 404, "text/plain; charset=utf-8", "Preview expired".toByteArray())
                return
            }
            val requested = if (cleanSegments.size == 1) {
                session.entryFile
            } else {
                cleanSegments.drop(1).joinToString("/")
            }
            val relPath = AgentSafetyPolicy.sanitizeWorkspacePath(requested)
            if (relPath == null) {
                respond(client, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
                return
            }
            val fullPath = if (session.rootDir.isBlank()) relPath else session.rootDir + "/" + relPath
            val store = WorkspaceStore(session.context)
            val bytes = store.readBytes(fullPath, maxBytes = 3_000_000).getOrNull()
            if (bytes == null) {
                respond(client, 404, "text/plain; charset=utf-8", "Not found: $fullPath".toByteArray(Charsets.UTF_8))
            } else {
                respond(client, 200, mimeTypeFor(relPath), bytes)
            }
        } catch (_: Exception) {
            // Client disconnected or malformed request; nothing to do.
        } finally {
            runCatching { client.close() }
        }
    }

    private fun respond(client: Socket, status: Int, mime: String, body: ByteArray) {
        val reason = when (status) {
            200 -> "OK"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: $mime\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val out = BufferedOutputStream(client.getOutputStream())
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }
}
