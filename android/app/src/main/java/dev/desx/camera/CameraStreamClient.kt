package dev.desx.camera

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class CameraStreamClient(
    private val onConnected: () -> Unit = {},
    private val onDisconnected: (String?) -> Unit = {},
    private val sslSocketFactoryProvider: (() -> SSLSocketFactory?)? = null
) {
    companion object {
        private const val TAG = "CameraStreamClient"
        private const val CONNECT_TIMEOUT_MS = 5000
    }

    private var socket: Socket? = null
    private var outputStream: OutputStream? = null
    private val isStreaming = AtomicBoolean(false)

    val isConnected: Boolean
        get() = isStreaming.get() && socket?.isConnected == true && socket?.isClosed == false

    suspend fun connect(host: String, port: Int, sessionToken: String): Boolean = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "Connecting to camera video ingestion port $host:$port...")
            val plain = Socket()
            plain.tcpNoDelay = true
            plain.sendBufferSize = 256 * 1024
            plain.soTimeout = CONNECT_TIMEOUT_MS
            plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)

            val sslFactory = sslSocketFactoryProvider?.invoke()
            val s: Socket = if (sslFactory != null) {
                Log.d(TAG, "Upgrading camera socket to TLS...")
                (sslFactory.createSocket(plain, host, port, true) as SSLSocket).apply {
                    startHandshake()
                }
            } else {
                plain
            }

            val writer = s.getOutputStream()
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))

            // Handshake line: {"token":"<sessionToken>"}\n
            val handshake = "{\"token\":\"$sessionToken\"}\n"
            writer.write(handshake.toByteArray(Charsets.UTF_8))
            writer.flush()

            val response = reader.readLine()
            if (response == null || !response.startsWith("OK")) {
                Log.e(TAG, "Authentication failed on video ingestion socket: $response")
                s.close()
                onDisconnected("Authentication rejected by daemon: $response")
                return@withContext false
            }

            Log.i(TAG, "Authenticated successfully with video ingestion stream!")
            runCatching { s.soTimeout = 0 }
            socket = s
            outputStream = writer
            isStreaming.set(true)
            onConnected()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to connect to camera ingestion stream: ${e.message}", e)
            disconnect(e.message)
            false
        }
    }

    fun sendH264Chunk(bytes: ByteArray, offset: Int, length: Int) {
        if (!isStreaming.get()) return
        try {
            val out = outputStream ?: return
            out.write(bytes, offset, length)
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "Error writing H.264 chunk to socket: ${e.message}")
            disconnect("Socket write error: ${e.message}")
        }
    }

    fun disconnect(reason: String? = null) {
        if (isStreaming.getAndSet(false)) {
            Log.i(TAG, "Disconnecting camera stream client: $reason")
            try {
                outputStream?.close()
                socket?.close()
            } catch (ignored: Exception) {}
            outputStream = null
            socket = null
            onDisconnected(reason)
        }
    }
}
