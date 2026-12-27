package com.fpvdroid.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BetaflightVtxTableClientTest {
    private class FakeTransport(vararg incoming: ByteArray) : BetaflightMspByteTransport {
        val writes = mutableListOf<ByteArray>()
        private val reads = ArrayDeque(incoming.toList())
        override fun write(bytes: ByteArray) { writes += bytes }
        override fun read(timeoutMs: Long): ByteArray? = if (reads.isEmpty()) null else reads.removeFirst()
    }

    private fun response(command: Int, payload: ByteArray, error: Boolean = false): ByteArray {
        var checksum = payload.size xor command
        payload.forEach { checksum = checksum xor (it.toInt() and 0xff) }
        return byteArrayOf(
            '$'.code.toByte(), 'M'.code.toByte(), (if (error) '!' else '>').code.toByte(),
            payload.size.toByte(), command.toByte(),
        ) + payload + byteArrayOf(checksum.toByte())
    }

    private fun configPayload(
        band: Int = 1,
        channel: Int = 2,
        frequency: Int = 5695,
        ready: Boolean = true,
        table: Boolean = true,
    ) = byteArrayOf(
        1, band.toByte(), channel.toByte(), 2, 0,
        frequency.toByte(), (frequency ushr 8).toByte(),
        if (ready) 1 else 0, 0, 0, 0,
        if (table) 1 else 0, 1, 8, 1,
    )

    private fun bandPayload(
        frequencies: List<Int> = listOf(5658, 5695, 5732, 5769, 5806, 5843, 5880, 5917),
    ): ByteArray {
        val name = "Raceband".toByteArray(Charsets.US_ASCII)
        val out = ArrayList<Byte>()
        out.add(1)
        out.add(name.size.toByte())
        name.forEach { out.add(it) }
        out.add('R'.code.toByte())
        out.add(1)
        out.add(frequencies.size.toByte())
        frequencies.forEach { frequency ->
            out.add((frequency and 0xff).toByte())
            out.add((frequency ushr 8).toByte())
        }
        return out.toByteArray()
    }

    private fun snapshotResponses(
        apiMajor: Int = 1,
        apiMinor: Int = 42,
        config: ByteArray = configPayload(),
        band: ByteArray = bandPayload(),
    ) = listOf(
        response(1, byteArrayOf(0, apiMajor.toByte(), apiMinor.toByte())),
        response(88, config),
        response(137, band),
    )

    private fun snapshotTransport(
        apiMajor: Int = 1,
        apiMinor: Int = 42,
        config: ByteArray = configPayload(),
        band: ByteArray = bandPayload(),
    ) = FakeTransport(*snapshotResponses(apiMajor, apiMinor, config, band).toTypedArray())

    @Test
    fun readsApiConfigAndVtxBandAsOneSnapshot() {
        val transport = snapshotTransport()
        val snapshot = BetaflightVtxTableClient(BetaflightMspClient(transport)).readSnapshot()

        assertEquals(BetaflightApiVersion(0, 1, 42), snapshot?.apiVersion)
        assertEquals(5695, snapshot?.config?.frequencyMhz)
        assertEquals("Raceband", snapshot?.bands?.single()?.name)
        assertEquals(5732, snapshot?.bands?.single()?.frequencyFor(3))
        assertEquals(listOf(1, 88, 137), transport.writes.map { it[4].toInt() and 0xff })
        assertArrayEquals(
            byteArrayOf('$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(), 1, 137.toByte(), 1, 137.toByte()),
            transport.writes[2],
        )
    }

    @Test
    fun resolvesCurrentAircraftChannelFromFreshTable() {
        val client = BetaflightVtxTableClient(BetaflightMspClient(snapshotTransport()))
        assertEquals(Channel('R', 2, 5695), client.currentChannel())
    }

    @Test
    fun sendsTargetChannelOnlyAfterTableResolutionAndApiValidation() {
        val responses = snapshotResponses() + response(89, byteArrayOf())
        val transport = FakeTransport(*responses.toTypedArray())
        val client = BetaflightVtxTableClient(BetaflightMspClient(transport))

        assertTrue(client.setChannel(Channel('R', 3, 5732)))
        val write = transport.writes.last()
        assertEquals(89, write[4].toInt() and 0xff)
        assertEquals(11, write[3].toInt() and 0xff)
        assertEquals(1, write[5].toInt() and 0xff) // legacy encoded band/channel: (1-1)*8 + (3-1)
        assertEquals(1, write[12].toInt() and 0xff) // explicit band
        assertEquals(3, write[13].toInt() and 0xff) // explicit channel
        assertEquals(5732, (write[14].toInt() and 0xff) or ((write[15].toInt() and 0xff) shl 8))
    }

    @Test
    fun refusesUnsupportedApiWithoutSendingSetCommand() {
        val transport = snapshotTransport(apiMinor = 41)
        assertFalse(BetaflightVtxTableClient(BetaflightMspClient(transport)).setChannel(Channel('R', 3, 5732)))
        assertFalse(transport.writes.any { (it[4].toInt() and 0xff) == 89 })
    }

    @Test
    fun refusesCustomTableFrequencyMismatchWithoutSendingSetCommand() {
        val custom = bandPayload(frequencies = listOf(5658, 5695, 5700, 5769, 5806, 5843, 5880, 5917))
        val transport = snapshotTransport(band = custom)
        assertFalse(BetaflightVtxTableClient(BetaflightMspClient(transport)).setChannel(Channel('R', 3, 5732)))
        assertFalse(transport.writes.any { (it[4].toInt() and 0xff) == 89 })
    }

    @Test
    fun refusesVtxNotReadyOrTableUnavailable() {
        val notReady = snapshotTransport(config = configPayload(ready = false))
        assertNull(BetaflightVtxTableClient(BetaflightMspClient(notReady)).readSnapshot())
        val unavailable = snapshotTransport(config = configPayload(table = false))
        assertNull(BetaflightVtxTableClient(BetaflightMspClient(unavailable)).readSnapshot())
    }

    @Test
    fun reportsBetaflightCommandRejection() {
        val responses = snapshotResponses() + response(89, byteArrayOf(), error = true)
        val transport = FakeTransport(*responses.toTypedArray())
        assertFalse(BetaflightVtxTableClient(BetaflightMspClient(transport)).setChannel(Channel('R', 3, 5732)))
    }
}
