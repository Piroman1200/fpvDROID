package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class ChannelSwitchTransactionTest {
    private val original = Channel('R', 1, 5658)
    private val target = Channel('R', 2, 5695)

    private class FakeControl(var current: Channel?) : ChannelSwitchControl {
        private val initial = current
        val vtxCommands = mutableListOf<Channel>()
        val receiverTunes = mutableListOf<Channel>()
        val receiverTuneAttempts = mutableListOf<Channel>()
        var acceptVtx = true
        var acceptReceiver = true
        var failReceiverRestore = false
        override fun currentVtxChannel() = current
        override fun setVtxChannel(channel: Channel): Boolean {
            if (!acceptVtx) return false
            vtxCommands += channel
            current = channel
            return true
        }
        override fun tuneReceiver(channel: Channel): Boolean {
            receiverTuneAttempts += channel
            if (!acceptReceiver || failReceiverRestore && channel == initial) return false
            receiverTunes += channel
            return true
        }
    }

    @Test
    fun changesVtxWaitsForDropRetunesReceiverAndCompletesOnVideoLock() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 100, videoLockedAtRequest = true))
        assertEquals(listOf(target), control.vtxCommands)
        assertTrue(tx.state is ChannelSwitchState.WaitingForSignalDrop)

        tx.update(videoLocked = true, nowMs = 1800)
        assertTrue(tx.state is ChannelSwitchState.WaitingForSignalDrop)
        tx.update(videoLocked = false, nowMs = 1900)
        tx.update(videoLocked = false, nowMs = 2020)
        assertEquals(listOf(target), control.receiverTunes)
        assertTrue(tx.state is ChannelSwitchState.WaitingForVideo)
        tx.update(videoLocked = true, nowMs = 2200)
        assertEquals(ChannelSwitchState.Complete(target), tx.state)
        assertFalse(tx.isBusy)
    }

    @Test
    fun failureToSeeSignalDropWithinTwoSecondsRestoresVtxWithoutRetuningReceiver() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))
        tx.update(videoLocked = true, nowMs = 1999)
        assertTrue(tx.isBusy)
        tx.update(videoLocked = true, nowMs = 2000)
        assertEquals(listOf(target, original), control.vtxCommands)
        assertTrue(control.receiverTunes.isEmpty())
        val failed = tx.state as ChannelSwitchState.Failed
        assertTrue(failed.rollbackCommandsAccepted)
    }

    @Test
    fun failedTargetRetuneStillAttemptsToRestoreOriginalReceiverChannel() {
        val control = FakeControl(original).apply { acceptReceiver = false }
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))

        tx.update(videoLocked = false, nowMs = 100)
        tx.update(videoLocked = false, nowMs = 220)

        assertEquals(listOf(target, original), control.receiverTuneAttempts)
        assertEquals(listOf(target, original), control.vtxCommands)
        val failed = tx.state as ChannelSwitchState.Failed
        assertFalse(failed.rollbackCommandsAccepted)
    }

    @Test
    fun failureToReacquireWithinSecondTwoSecondWindowRestoresBothSides() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))
        tx.update(videoLocked = false, nowMs = 100)
        tx.update(videoLocked = false, nowMs = 220)
        assertEquals(listOf(target), control.receiverTunes)
        tx.update(videoLocked = false, nowMs = 2219)
        assertTrue(tx.isBusy)
        tx.update(videoLocked = false, nowMs = 2220)
        assertEquals(listOf(target, original), control.receiverTuneAttempts)
        assertEquals(listOf(target, original), control.receiverTunes)
        assertEquals(listOf(target, original), control.receiverTuneAttempts)
        assertEquals(listOf(target, original), control.vtxCommands)
        val failed = tx.state as ChannelSwitchState.Failed
        assertTrue(failed.rollbackCommandsAccepted)
    }

    @Test
    fun aSecondRequestCannotInterleaveWithAnActiveSwitch() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))
        assertFalse(tx.request(Channel('R', 3, 5732), 50, videoLockedAtRequest = true))
        assertEquals(listOf(target), control.vtxCommands)
    }

    @Test
    fun refusesToStartWithoutAnExistingVideoLock() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertFalse(tx.request(target, 0, videoLockedAtRequest = false))
        assertTrue(control.vtxCommands.isEmpty())
        assertFalse(tx.isBusy)
    }

    @Test
    fun refusesToSwitchWhenOriginalVtxChannelCannotBeRead() {
        val control = FakeControl(null)
        val tx = ChannelSwitchTransaction(control)
        assertFalse(tx.request(target, 0, videoLockedAtRequest = true))
        assertTrue(control.vtxCommands.isEmpty())
        assertFalse(tx.isBusy)
        assertTrue(tx.state is ChannelSwitchState.Failed)
    }

    @Test
    fun refusesUnsupportedCommandsWithoutRetuningReceiver() {
        val control = FakeControl(original).apply { acceptVtx = false }
        val tx = ChannelSwitchTransaction(control)
        assertFalse(tx.request(target, 0, videoLockedAtRequest = true))
        assertTrue(control.receiverTunes.isEmpty())
        assertTrue(control.vtxCommands.isEmpty())
    }

    @Test
    fun reportsRollbackFailureInsteadOfClaimingSuccess() {
        val control = FakeControl(original).apply { failReceiverRestore = true }
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))
        tx.update(videoLocked = false, nowMs = 100)
        tx.update(videoLocked = false, nowMs = 220)
        tx.update(videoLocked = false, nowMs = 2220)
        val failed = tx.state as ChannelSwitchState.Failed
        assertFalse(failed.rollbackCommandsAccepted)
        assertEquals(listOf(target, original), control.receiverTuneAttempts)
        assertEquals(listOf(target), control.receiverTunes)
        assertEquals(listOf(target, original), control.vtxCommands)
    }
    @Test
    fun stableSignalDropConfirmedAtTheDeadlineIsAccepted() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))

        tx.update(videoLocked = false, nowMs = 1880)
        tx.update(videoLocked = false, nowMs = 2000)

        assertEquals(listOf(target), control.receiverTunes)
        assertTrue(tx.state is ChannelSwitchState.WaitingForVideo)
    }

    @Test
    fun unconfirmedSignalDropAtTheTwoSecondDeadlineRollsBack() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))

        tx.update(videoLocked = false, nowMs = 2000)

        assertTrue(control.receiverTuneAttempts.isEmpty())
        assertEquals(listOf(target, original), control.vtxCommands)
        assertTrue(tx.state is ChannelSwitchState.Failed)
    }

    @Test
    fun transientVideoDropIsIgnoredUntilLossIsStable() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))

        tx.update(videoLocked = false, nowMs = 100)
        tx.update(videoLocked = true, nowMs = 150)
        assertTrue(control.receiverTuneAttempts.isEmpty())
        tx.update(videoLocked = false, nowMs = 200)
        tx.update(videoLocked = false, nowMs = 320)

        assertEquals(listOf(target), control.receiverTunes)
        assertTrue(tx.state is ChannelSwitchState.WaitingForVideo)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveTimeout() {
        ChannelSwitchTransaction(FakeControl(original), timeoutMs = 0)
    }

    @Test
    fun signalDropAfterDeadlineRollsBackInsteadOfRetuningLate() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))

        tx.update(videoLocked = false, nowMs = 2001)

        assertTrue(control.receiverTuneAttempts.isEmpty())
        assertEquals(listOf(target, original), control.vtxCommands)
        assertTrue(tx.state is ChannelSwitchState.Failed)
    }

    @Test
    fun videoLockAfterReacquisitionDeadlineDoesNotCompleteLate() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))
        tx.update(videoLocked = false, nowMs = 100)
        tx.update(videoLocked = false, nowMs = 220)

        tx.update(videoLocked = true, nowMs = 2221)

        assertEquals(listOf(target, original), control.receiverTuneAttempts)
        assertEquals(listOf(target, original), control.vtxCommands)
        assertTrue(tx.state is ChannelSwitchState.Failed)
    }

    @Test
    fun videoLockAtTheSecondDeadlineIsAccepted() {
        val control = FakeControl(original)
        val tx = ChannelSwitchTransaction(control)
        assertTrue(tx.request(target, 0, videoLockedAtRequest = true))
        tx.update(videoLocked = false, nowMs = 100)
        tx.update(videoLocked = false, nowMs = 220)

        tx.update(videoLocked = true, nowMs = 2220)

        assertEquals(ChannelSwitchState.Complete(target), tx.state)
        assertEquals(listOf(target), control.vtxCommands)
    }

}
