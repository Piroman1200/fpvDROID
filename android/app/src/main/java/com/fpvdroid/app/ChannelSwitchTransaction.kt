package com.fpvdroid.app

/**
 * Operations required by a channel-switch transaction. Implementations must return false when a command could not
 * be accepted; a successful return means accepted by the transport, not confirmed by video lock.
 */
interface ChannelSwitchControl {
    /** Read the currently configured aircraft VTX channel before starting; null means the original is unknown. */
    fun currentVtxChannel(): Channel?
    /** Send the requested band/channel to the aircraft through Betaflight. */
    fun setVtxChannel(channel: Channel): Boolean
    /** Retune the local video receiver to the supplied channel. */
    fun tuneReceiver(channel: Channel): Boolean
}

sealed interface ChannelSwitchState {
    data object Idle : ChannelSwitchState
    data class WaitingForSignalDrop(
        val original: Channel,
        val target: Channel,
        val deadlineMs: Long,
        val unlockedSinceMs: Long? = null,
    ) : ChannelSwitchState
    data class WaitingForVideo(
        val original: Channel,
        val target: Channel,
        val deadlineMs: Long,
    ) : ChannelSwitchState
    data class Complete(val channel: Channel) : ChannelSwitchState
    data class Failed(val reason: String, val rollbackCommandsAccepted: Boolean) : ChannelSwitchState
}

/**
 * Coordinates a user-requested aircraft VTX change with the local VRX.
 *
 * Timing is driven by the caller's monotonic clock and video-lock observations, keeping the state machine
 * deterministic and testable. The first 2-second window waits for the old signal to disappear; after the VRX
 * retunes, a separate 2-second window waits for the new signal. Failure restores the original channel.
 */
class ChannelSwitchTransaction(
    private val control: ChannelSwitchControl,
    private val timeoutMs: Long = TIMEOUT_MS,
    private val changed: (ChannelSwitchState) -> Unit = {},
) {
    init { require(timeoutMs > 0) { "Channel-switch timeout must be positive." } }

    var state: ChannelSwitchState = ChannelSwitchState.Idle
        private set

    val isBusy: Boolean
        get() = state is ChannelSwitchState.WaitingForSignalDrop || state is ChannelSwitchState.WaitingForVideo

    /** Starts a transaction. The original VTX channel must be read from the flight controller, not guessed from UI state. */
    fun request(target: Channel, nowMs: Long, videoLockedAtRequest: Boolean): Boolean {
        if (isBusy || !videoLockedAtRequest) return false
        val original = control.currentVtxChannel()
            ?: return fail("Current VTX channel is unknown; cannot safely switch or roll back.", false)
        if (target == original) return false
        if (!control.setVtxChannel(target))
            return fail("Betaflight did not accept the requested VTX channel.", false)

        setState(ChannelSwitchState.WaitingForSignalDrop(original, target, nowMs + timeoutMs))
        return true
    }

    /** Feed the latest receiver lock state and monotonic time, normally from the activity's status poll. */
    fun update(videoLocked: Boolean, nowMs: Long) {
        when (val current = state) {
            is ChannelSwitchState.WaitingForSignalDrop -> when {
                videoLocked -> {
                    // A brief dropout is not enough evidence that the aircraft changed channel.
                    if (nowMs >= current.deadlineMs) {
                        rollback(current.original, "The old video signal did not drop within 2 seconds.", restoreReceiver = false)
                    } else if (current.unlockedSinceMs != null) {
                        setState(current.copy(unlockedSinceMs = null))
                    }
                }
                else -> {
                    val since = current.unlockedSinceMs ?: nowMs
                    if (nowMs <= current.deadlineMs && nowMs - since >= SIGNAL_DROP_CONFIRM_MS) {
                        if (!control.tuneReceiver(current.target)) {
                            // A failed retune may have partially changed hardware state. Always issue an explicit restore.
                            rollback(current.original, "Could not retune the receiver to the requested channel.", restoreReceiver = true)
                        } else {
                            setState(ChannelSwitchState.WaitingForVideo(
                                current.original, current.target, nowMs + timeoutMs,
                            ))
                        }
                    } else if (nowMs >= current.deadlineMs) {
                        rollback(current.original, "The old video signal did not remain lost long enough within 2 seconds.", restoreReceiver = false)
                    } else if (current.unlockedSinceMs == null) {
                        setState(current.copy(unlockedSinceMs = since))
                    }
                }
                nowMs >= current.deadlineMs ->
                    rollback(current.original, "The old video signal did not drop within 2 seconds.", restoreReceiver = false)
            }
            is ChannelSwitchState.WaitingForVideo -> when {
                videoLocked && nowMs <= current.deadlineMs -> setState(ChannelSwitchState.Complete(current.target))
                nowMs >= current.deadlineMs ->
                    rollback(current.original, "Video did not return within 2 seconds.", restoreReceiver = true)
            }
            else -> Unit
        }
    }

    private fun rollback(original: Channel, reason: String, restoreReceiver: Boolean) {
        val receiverRestored = !restoreReceiver || control.tuneReceiver(original)
        // Always send the original channel back to the aircraft, even if restoring the receiver failed.
        val vtxRestored = control.setVtxChannel(original)
        fail(reason, receiverRestored && vtxRestored)
    }

    private fun fail(reason: String, rollbackCommandsAccepted: Boolean): Boolean {
        setState(ChannelSwitchState.Failed(reason, rollbackCommandsAccepted))
        return false
    }

    private fun setState(next: ChannelSwitchState) {
        state = next
        changed(next)
    }

    companion object {
        /** Ignore short lock losses (e.g. a decoder re-acquisition blip) before retuning the VRX. */
        const val SIGNAL_DROP_CONFIRM_MS = 120L
        const val TIMEOUT_MS = 2000L
    }
}
