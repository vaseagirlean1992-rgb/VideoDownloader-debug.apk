package com.example.cast

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight single-asset HTTP/1.1 Range server for streaming a local MP4/MP3
 * file directly to a Smart TV (Samsung Tizen, LG, Sony, etc.) via DLNA/UPnP.
 * Uses a random unguessable path token so only the selected TV can access it.
 */
class LocalMediaHttpServer(
    private val context: Context,
    private val localFile: File?,
    private val contentUri: Uri?,
    private val isAudio: Boolean
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val token: String = buildRandomToken()
    private val ext: String = if (isAudio) "mp3" else "mp4"
    val mimeType: String = if (isAudio) "audio/mpeg" else "video/mp4"
    val routePath: String = "/media/$token.$ext"

    @Volatile
    var port: Int = 0
        private set

    private val totalLength: Long by lazy { resolveTotalLength() }

    fun start(): Int {
        if (running.get() && port > 0) return port
        val socket = ServerSocket(0).apply { reuseAddress = true }
        serverSocket = socket
        port = socket.localPort
        running.set(true)
        val pool = Executors.newCachedThreadPool()
        executor = pool
        pool.execute {
            while (running.get()) {
                try {
                    val client = socket.accept()
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
        return port
    }

    fun buildUrl(lanIp: String): String = "http://$lanIp:$port$routePath"

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor?.shutdownNow() }
        executor = null
        port = 0
    }

    private fun resolveTotalLength(): Long {
        if (localFile != null && localFile.exists()) {
            return localFile.length()
        }
        val uri = contentUri ?: return -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !c.isNull(idx)) {
                        val size = c.getLong(idx)
                        if (size > 0L) return size
                    }
                }
            }
        }
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0L) return afd.length
            }
        }
        return -1L
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 30_000
                s.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.ROOT)
                val reqPath = parts[1].substringBefore('?')

                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }

                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                if (reqPath != routePath || (method != "GET" && method != "HEAD")) {
                    writeSimpleResponse(out, "404 Not Found", "text/plain", "Not found")
                    return
                }

                val fileLen = totalLength
                if (fileLen <= 0L) {
                    writeSimpleResponse(out, "404 Not Found", "text/plain", "Media unavailable")
                    return
                }

                val parsedRange = parseByteRange(rangeHeader, fileLen)
                if (rangeHeader != null && parsedRange == null) {
                    val hdr = buildString {
                        append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                        append("Content-Range: bytes */$fileLen\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    return
                }

                val start = parsedRange?.first ?: 0L
                val end = parsedRange?.second ?: (fileLen - 1L)
                val contentLen = (end - start + 1L).coerceAtLeast(0L)
                val isPartial = parsedRange != null
                val status = if (isPartial) "206 Partial Content" else "200 OK"
                val dlnaFeatures = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

                val headers = buildString {
                    append("HTTP/1.1 $status\r\n")
                    append("Content-Type: $mimeType\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Length: $contentLen\r\n")
                    if (isPartial) {
                        append("Content-Range: bytes $start-$end/$fileLen\r\n")
                    }
                    append("transferMode.dlna.org: Streaming\r\n")
                    append("contentFeatures.dlna.org: $dlnaFeatures\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(headers.toByteArray(Charsets.US_ASCII))
                out.flush()

                if (method == "HEAD") return
                streamByteRange(out, start, contentLen)
                out.flush()
            }
        }
    }

    private fun streamByteRange(out: BufferedOutputStream, start: Long, length: Long) {
        val buf = ByteArray(64 * 1024)
        var remaining = length

        if (localFile != null && localFile.exists()) {
            RandomAccessFile(localFile, "r").use { raf ->
                raf.seek(start)
                while (remaining > 0L && running.get()) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = raf.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
            }
            return
        }

        val uri = contentUri ?: return
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return
        pfd.use {
            FileInputStream(it.fileDescriptor).use { fis ->
                fis.channel.position(start)
                while (remaining > 0L && running.get()) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = fis.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
            }
        }
    }

    private fun writeSimpleResponse(out: BufferedOutputStream, status: String, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val hdr = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $type; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun parseByteRange(header: String?, totalLength: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank()) return null
        if (!header.startsWith("bytes=", ignoreCase = true)) return null
        val rangeSpec = header.substring(6).substringBefore(',').trim()
        val dashIdx = rangeSpec.indexOf('-')
        if (dashIdx < 0) return null
        val startStr = rangeSpec.substring(0, dashIdx).trim()
        val endStr = rangeSpec.substring(dashIdx + 1).trim()
        return when {
            startStr.isEmpty() && endStr.isNotEmpty() -> {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                val start = (totalLength - suffix).coerceAtLeast(0L)
                start to (totalLength - 1L)
            }
            startStr.isNotEmpty() -> {
                val start = startStr.toLongOrNull() ?: return null
                val end = if (endStr.isEmpty()) totalLength - 1L else (endStr.toLongOrNull() ?: return null)
                if (start < 0L || start >= totalLength || end < start) return null
                start to end.coerceAtMost(totalLength - 1L)
            }
            else -> null
        }
    }

    private fun buildRandomToken(): String {
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
