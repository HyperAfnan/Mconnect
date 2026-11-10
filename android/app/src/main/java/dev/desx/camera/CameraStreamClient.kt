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

class CameraStreamClient(
    private val onConnected: () -> Unit = {},
    private val onDisconnected: (String?) -> Unit = {}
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
            val s = Socket()
            s.tcpNoDelay = true
            s.sendBufferSize = 256 * 1024
            s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)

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
