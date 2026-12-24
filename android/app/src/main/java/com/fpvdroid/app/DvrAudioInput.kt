package com.fpvdroid.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaRecorder
import android.os.SystemClock
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Audio inputs written to the DVR's stereo track: Device is left, VTX is right. */
enum class DvrAudioSource(val usesDevice: Boolean, val usesVtx: Boolean) {
    OFF(false, false), DEVICE(true, false), VTX(false, true), BOTH(true, true)
}

/**
 * Captures Device (the Android handset microphone), VTX PCM from the native DSP queue, or both. Both is mixed
 * with independent gains into one 48 kHz mono AAC track. Audio input is isolated from the video/DSP workers.
 */
internal class DvrAudioInput(
    private val context: Context,
    private val engine: Engine,
    private val source: DvrAudioSource,
    private val deviceGain: Float,
    private val vtxGain: Float,
) {
    @Volatile private var running = false
    @Volatile var error: Exception? = null
        private set
    private var recorder: AudioRecord? = null
    private var worker: Thread? = null
    private var samplesSent = 0L
    @Volatile private var eosSent = false
    private var eosWorker: Thread? = null
    @Volatile var startTimeNs: Long = 0L
        private set

    fun start(codec: MediaCodec) {
        if (source.usesDevice) {
            val minimum = AudioRecord.getMinBufferSize(48_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0) { "48 kHz microphone capture is not supported" }
            val mic = AudioRecord(MediaRecorder.AudioSource.MIC, 48_000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 3, 8192))
            check(mic.state == AudioRecord.STATE_INITIALIZED) { mic.release(); "Cannot initialize Device audio capture" }
            recorder = mic
            val builtInMic = context.getSystemService(AudioManager::class.java)
                .getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtInMic == null) {
                recorder = null
                mic.release()
                throw IllegalStateException("The built-in Device microphone is unavailable")
            }
            try {
                mic.setPreferredDevice(builtInMic)
                mic.startRecording()
            } catch (e: Exception) {
                recorder = null
                mic.release()
                throw e
            }
        }
        if (source.usesVtx) engine.setDvrAudioEnabled(true)
        startTimeNs = System.nanoTime()
        running = true
        worker = thread(name = "DVR audio input", isDaemon = true) {
            val device = ShortArray(480)
            val vtx = FloatArray(480)
            val vtxRead = FloatArray(480)
            val mixed = ShortArray(480)
            // Both uses the microphone clock as master. Keep VTX PCM in a bounded FIFO and
            // correct its consumption rate slowly to absorb the independent hardware clocks.
            val vtxBuffer = FloatArray(4800)
            var vtxCount = 0
            var vtxPhase = 0.0
            var vtxIntegral = 0.0
            fun appendVtx(samples: FloatArray, n: Int) {
                if (n <= 0) return
                val take = minOf(n, vtxBuffer.size)
                val skipInput = n - take
                val overflow = maxOf(0, vtxCount + take - vtxBuffer.size)
                if (overflow > 0) {
                    System.arraycopy(vtxBuffer, overflow, vtxBuffer, 0, vtxCount - overflow)
                    vtxCount -= overflow
                    vtxPhase = (vtxPhase - overflow).coerceAtLeast(0.0)
                }
                System.arraycopy(samples, skipInput, vtxBuffer, vtxCount, take)
                vtxCount += take
            }
            val vtxSilence = FloatArray(480)
            fun appendVtxSilence(samples: Long) {
                if (samples <= 0L) return
                if (samples > vtxBuffer.size) {
                    vtxCount = 0
                    vtxPhase = 0.0
                }
                var left = minOf(samples, vtxBuffer.size.toLong()).toInt()
                while (left > 0) {
                    val n = minOf(left, vtxSilence.size)
                    appendVtx(vtxSilence, n)
                    left -= n
                }
            }
            // VTX-only recording needs a valid AAC track even if the carrier is absent (e.g. HDZero).
            var lastVtxPcmAt = SystemClock.elapsedRealtime() - 10
            var lastDevicePcmAt = System.nanoTime()
            try {
                while (running) {
                    var nd = if (source.usesDevice) checkNotError(recorder!!.read(device, 0, device.size, AudioRecord.READ_BLOCKING)) else 0
                    if (source.usesDevice) {
                        val now = System.nanoTime()
                        if (nd > 0) lastDevicePcmAt = now
                        else if (now - lastDevicePcmAt >= 10_000_000L) {
                            // A stalled/short microphone read still occupies its 10 ms place on the shared timeline.
                            device.fill(0)
                            nd = device.size
                            lastDevicePcmAt = now
                        } else {
                            Thread.sleep(2)
                            continue
                        }
                    }
                    val droppedVtx = if (source.usesVtx) engine.readDvrAudioDropped() else 0L
                    if (droppedVtx > 0L) {
                        if (source == DvrAudioSource.BOTH) appendVtxSilence(droppedVtx)
                        else samplesSent += droppedVtx
                    }
                    var nv = if (source.usesVtx) engine.readDvrAudio(vtx) else 0
                    if (nv > 0) lastVtxPcmAt = SystemClock.elapsedRealtime()
                    if (source.usesDevice && nd < device.size) device.fill(0, nd, device.size)
                    var count = if (source.usesDevice) device.size else maxOf(nd, nv)
                    if (source == DvrAudioSource.BOTH && nd > 0) {
                        appendVtx(vtx, nv)
                        while (true) {
                            val extra = engine.readDvrAudio(vtxRead)
                            if (extra <= 0) break
                            appendVtx(vtxRead, extra)
                        }
                        if (vtxCount == 0) {
                            vtx.fill(0f)
                            vtxPhase = 0.0
                            vtxIntegral = 0.0
                        } else {
                            // Run the clock controller on both sides of the target. A small negative FIFO
                            // error slows consumption; a positive one speeds it up. Underflow is padded with
                            // silence but does not disable correction on the next block.
                            val error = (vtxCount - device.size).toDouble()
                            vtxIntegral = (vtxIntegral + error * 0.001).coerceIn(-500.0, 500.0)
                            val ppm = (error * 100.0 + vtxIntegral).coerceIn(-500.0, 500.0)
                            val step = 1.0 + ppm * 1e-6
                            for (i in 0 until device.size) {
                                val at = vtxPhase
                                val index = at.toInt()
                                val fraction = (at - index).toFloat()
                                vtx[i] = when {
                                    index >= vtxCount -> 0f
                                    index + 1 < vtxCount -> vtxBuffer[index] + (vtxBuffer[index + 1] - vtxBuffer[index]) * fraction
                                    else -> vtxBuffer[index]
                                }
                                vtxPhase += step
                            }
                            val consumed = vtxPhase.toInt().coerceIn(0, vtxCount)
                            if (consumed > 0) {
                                System.arraycopy(vtxBuffer, consumed, vtxBuffer, 0, vtxCount - consumed)
                                vtxCount -= consumed
                                vtxPhase -= consumed
                            }
                        }
                        nv = device.size
                        count = device.size
                    }
                    if (count <= 0) {
                        // No analogue VTX-audio stream (e.g. HDZero): keep the AAC track alive with silence.
                        val now = SystemClock.elapsedRealtime()
                        if (source.usesVtx && !source.usesDevice && now - lastVtxPcmAt >= 10) {
                            mixed.fill(0)
                            count = mixed.size
                            lastVtxPcmAt = now
                        } else {
                            Thread.sleep(2)
                            continue
                        }
                    }
                    for (i in 0 until count) {
                        val d = if (i < nd) device[i] / 32768f * deviceGain else 0f
                        val v = if (source == DvrAudioSource.BOTH || i < nv) vtx[i] * vtxGain else 0f
                        mixed[i] = ((d + v).coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                    }
                    var queued = false
                    while (running && !queued) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index < 0) continue
                        val input = checkNotNull(codec.getInputBuffer(index))
                        input.clear()
                        input.order(ByteOrder.LITTLE_ENDIAN)
                        val shorts = input.asShortBuffer()
                        val n = minOf(count, shorts.remaining())
                        shorts.put(mixed, 0, n)
                        codec.queueInputBuffer(index, 0, n * 2, samplesSent * 1_000_000L / 48_000L, 0)
                        samplesSent += n
                        queued = true
                    }
                }
            } catch (e: Exception) {
                if (running) error = e
            }
        }
    }

    /** Stops capture and optionally queues AAC input EOS. Safe to call again from failure cleanup. */
    fun stop(codec: MediaCodec, signalEos: Boolean = true) {
        if (!running && eosSent) return
        running = false
        try { recorder?.stop() } catch (_: Exception) {}
        worker?.interrupt()
        worker?.join(1000)
        worker = null
        recorder?.release()
        recorder = null
        if (source.usesVtx) engine.setDvrAudioEnabled(false)
        if (signalEos && !eosSent && eosWorker == null) {
            // Queue EOS on a separate worker: the muxer thread must keep draining AAC output while
            // the encoder waits for an input slot, otherwise a full output queue can deadlock shutdown.
            eosWorker = thread(name = "DVR audio EOS", isDaemon = true) {
                try {
                    var index = -1
                    val deadline = SystemClock.elapsedRealtime() + 5000
                    while (index < 0 && SystemClock.elapsedRealtime() < deadline &&
                        !Thread.currentThread().isInterrupted) {
                        index = codec.dequeueInputBuffer(10_000)
                    }
                    check(index >= 0) { "Timed out finishing DVR audio input" }
                    codec.queueInputBuffer(index, 0, 0, samplesSent * 1_000_000L / 48_000L,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosSent = true
                } catch (e: Exception) {
                    error = e
                }
            }
        } else if (!signalEos) {
            eosWorker?.interrupt()
            eosWorker?.join(1000)
        }
    }

    private fun checkNotError(n: Int): Int {
        check(n >= 0) { "Device audio capture failed ($n)" }
        return n
    }
}
