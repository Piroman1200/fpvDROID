package com.fpvdroid.app

/** Betaflight API version returned by MSP_API_VERSION (command 1). */
data class BetaflightApiVersion(val protocolVersion: Int, val major: Int, val minor: Int) {
    companion object {
        const val MSP_API_VERSION = 1
        fun parse(payload: ByteArray): BetaflightApiVersion? {
            if (payload.size < 3) return null
            return BetaflightApiVersion(
                protocolVersion = payload[0].toInt() and 0xff,
                major = payload[1].toInt() and 0xff,
                minor = payload[2].toInt() and 0xff,
            )
        }
    }
}

/** One internally consistent snapshot of the FC's API, current VTX settings, and complete VTX table. */
data class BetaflightVtxSnapshot(
    val apiVersion: BetaflightApiVersion,
    val config: BetaflightVtxConfig,
    val bands: List<BetaflightVtxBand>,
)

/**
 * Reads and writes Betaflight's VTX table through the MSP client.
 *
 * Every operation reads a fresh table/configuration. It refuses to write if the API, VTX readiness,
 * table dimensions, band indices, or exact app-channel frequency cannot be verified.
 */
class BetaflightVtxTableClient(private val msp: BetaflightMspClient) {
    fun readSnapshot(): BetaflightVtxSnapshot? {
        val apiPayload = msp.request(BetaflightApiVersion.MSP_API_VERSION) ?: return null
        val api = BetaflightApiVersion.parse(apiPayload) ?: return null
        val configPayload = msp.request(BetaflightVtxConfig.MSP_VTX_CONFIG) ?: return null
        val config = BetaflightVtxConfig.parse(configPayload) ?: return null
        if (!config.deviceReady || config.vtxTableAvailable != true) return null
        val bandCount = config.bandCount?.takeIf { it in 1..MAX_BANDS } ?: return null
        val channelCount = config.channelCount?.takeIf { it in 1..MAX_CHANNELS } ?: return null

        val bands = ArrayList<BetaflightVtxBand>(bandCount)
        for (index in 1..bandCount) {
            val request = byteArrayOf(index.toByte())
            val payload = msp.request(BetaflightVtxBand.MSP_VTXTABLE_BAND, request) ?: return null
            val band = BetaflightVtxBand.parse(payload) ?: return null
            if (band.index != index || band.frequenciesMhz.size != channelCount) return null
            bands += band
        }
        if (bands.map { it.index }.toSet() != (1..bandCount).toSet()) return null
        return BetaflightVtxSnapshot(api, config, bands)
    }

    fun currentChannel(): Channel? {
        val snapshot = readSnapshot() ?: return null
        return BetaflightVtxChannelResolver.fromFlightController(snapshot.config, snapshot.bands)
    }

    /** True only when Betaflight acknowledges the command; a timeout or MSP error is a failure. */
    fun setChannel(channel: Channel): Boolean {
        val snapshot = readSnapshot() ?: return false
        val selection = BetaflightVtxChannelResolver.toFlightController(channel, snapshot.config, snapshot.bands)
            ?: return false
        val frame = BetaflightVtxCommand.setBandChannelFrame(
            current = snapshot.config,
            apiMajor = snapshot.apiVersion.major,
            apiMinor = snapshot.apiVersion.minor,
            bandIndex = selection.bandIndex,
            channelIndex = selection.channelIndex,
            frequencyMhz = selection.frequencyMhz,
        ) ?: return false

        // The frame builder is the single source of truth for command 89's payload layout/checksum.
        val payloadLength = frame[3].toInt() and 0xff
        val payload = frame.copyOfRange(MSP_HEADER_BYTES, MSP_HEADER_BYTES + payloadLength)
        return try {
            msp.request(BetaflightVtxCommand.MSP_SET_VTX_CONFIG, payload) != null
        } catch (_: BetaflightMspCommandException) {
            false
        }
    }

    companion object {
        private const val MAX_BANDS = 8
        private const val MAX_CHANNELS = 8
        private const val MSP_HEADER_BYTES = 5
    }
}

/** Adapter that connects the protocol client to the existing channel-switch state machine. */
class BetaflightChannelSwitchControl(
    private val vtx: BetaflightVtxTableClient,
    private val retuneReceiver: (Channel) -> Boolean,
) : ChannelSwitchControl {
    override fun currentVtxChannel(): Channel? = vtx.currentChannel()
    override fun setVtxChannel(channel: Channel): Boolean = vtx.setChannel(channel)
    override fun tuneReceiver(channel: Channel): Boolean = retuneReceiver(channel)
}
