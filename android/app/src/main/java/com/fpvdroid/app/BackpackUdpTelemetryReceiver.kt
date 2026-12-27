package com.fpvdroid.app

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lifecycle-owned UDP listener for ExpressLRS TX Backpack telemetry.
 *
 * It binds the configured Backpack telemetry destination port (default 14550),
 * accepts broadcast datagrams, validates MSPv2 + CRSF checksums, and reports
 * decoded samples on its worker thread. Callbacks must therefore be thread-safe.
 */
class BackpackUdpTelemetryReceiver(
    private val port: Int = DEFAULT_PORT,
    private val onSample: (CrsfTelemetrySample, Long) -> Unit,
    private val onError: (String) -> Unit = {},
) : AutoCloseable {
    private val running = AtomicBoolean(false)
    val isRunning: Boolean get() = running.get()
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var worker: Thread? = null

    init {
        require(port in 1..65535) { "UDP port must be in 1..65535" }
    }

    @Synchronized
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        worker = Thread(::receiveLoop, "fpvdroid-elrs-backpack").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun receiveLoop() {
        try {
            DatagramSocket(null).use { udp ->
                udp.reuseAddress = true
                udp.broadcast = true
                udp.soTimeout = SOCKET_POLL_TIMEOUT_MS
                udp.bind(InetSocketAddress(port))
                socket = udp
                val buffer = ByteArray(MAX_DATAGRAM_BYTES)
                while (running.get()) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        udp.receive(packet)
                        val decoded = BackpackTelemetryDatagramParser.parseDatagram(
                            packet.data, packet.length,
                        )
                        if (decoded.isNotEmpty()) {
                            val receivedAt = android.os.SystemClock.elapsedRealtime()
                            decoded.forEach { sample -> onSample(sample, receivedAt) }
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Periodically observe the stop flag without keeping the socket blocked indefinitely.
                    }
                }
            }
        } catch (e: SocketException) {
            if (running.get()) onError("Could not listen on UDP port $port: ${e.message ?: "socket error"}")
        } catch (e: Exception) {
            if (running.get()) onError("Backpack telemetry receiver failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            socket = null
            running.set(false)
        }
    }

    @Synchronized
    override fun close() {
        running.set(false)
        socket?.close()
        worker?.interrupt()
        worker = null
    }

    companion object {
        const val DEFAULT_PORT = 14550
        private const val MAX_DATAGRAM_BYTES = 2048
        private const val SOCKET_POLL_TIMEOUT_MS = 500
    }
}
