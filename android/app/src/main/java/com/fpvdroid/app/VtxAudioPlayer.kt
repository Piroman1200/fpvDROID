package com.fpvdroid.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Returns the producer-rate correction in ppm. Positive values produce more PCM samples; therefore a
 * queue above its target must receive a negative correction so it can drain.
 */
internal fun audioRateCorrectionPpm(queued: Int, target: Int, integral: Double): Float =
    (((target.toDouble() - queued.toDouble()) * 0.1 + integral).coerceIn(-500.0, 500.0)).toFloat()

/** Frames submitted but not yet consumed, accounting for the playback-head epoch and 32-bit wrap. */
internal fun audioTrackPendingFrames(written: Long, playbackHead: Int, baseline: Long): Long {
    val mask = 0xffff_ffffL
    val current = playbackHead.toLong() and mask
    val played = (current - (baseline and mask)) and mask
    return (written - played).coerceAtLeast(0L)
}

/** Grow the active buffer by 5 ms, never beyond AudioTrack's allocated capacity. */
internal fun nextAudioTrackBufferSize(
    currentFrames: Int,
    capacityFrames: Int,
    newlyObservedUnderruns: Int = 1
): Int {
    if (newlyObservedUnderruns <= 0 || currentFrames >= capacityFrames) return currentFrames
    // Use Long arithmetic: a delayed worker may observe many underruns in one poll.
    val requested = currentFrames.toLong() + newlyObservedUnderruns.toLong() * 240L
    return minOf(capacityFrames.toLong(), requested).toInt().coerceAtLeast(currentFrames)
}

/** A stale-sample discard is a discontinuity; don't carry PI windup across the queue reset. */
internal fun audioRateIntegralAfterDrop(integral: Double, droppedSamples: Long): Double =
    if (droppedSamples > 0L) 0.0 else integral

/**
 * Conceals a brief carrier-loss mute by looping a short window of the immediately preceding audio.
 *
 * Only near-digital-silence blocks qualify; ordinary low-level/static audio is passed through. The
 * replacement is bounded to one second, fades at both ends, and is never fed back into the history.
 * This is intentionally a playback-only operation: the DVR receives the original PCM.
 */
internal class AudioGapFiller(
    private val sampleRate: Int = 48_000,
    private val historyMs: Int = 120,
    private val maxGapMs: Int = 1_000
) {
    private val history = FloatArray(sampleRate * historyMs / 1_000)
    private var writeAt = 0
    private var historyCount = 0
    private var gapSamples = 0
    private val maxGapSamples = sampleRate * maxGapMs / 1_000
    private val fadeSamples = sampleRate / 100 // 10 ms

    fun reset() {
        writeAt = 0
        historyCount = 0
        gapSamples = 0
    }

    fun process(samples: FloatArray, count: Int, enabled: Boolean): Int {
        if (!enabled) {
            reset()
            return count
        }
        if (count <= 0) return count
        var energy = 0.0
        var peak = 0f
        for (i in 0 until count) {
            val value = samples[i]
            energy += value.toDouble() * value
            peak = maxOf(peak, kotlin.math.abs(value))
        }
        val rms = kotlin.math.sqrt(energy / count)
        // The decoder mutes an unqualified carrier to zero. Requiring both low RMS and low peak
        // avoids treating ordinary static/noisy audio as a dropout.
        val isGap = rms < 0.0012 && peak < 0.006f
        if (!isGap) {
            for (i in 0 until count) {
                history[writeAt] = samples[i]
                writeAt = (writeAt + 1) % history.size
                if (historyCount < history.size) historyCount++
            }
            gapSamples = 0
            return count
        }
        if (historyCount < sampleRate / 50) return count // need at least 20 ms of real audio
        val loopLength = historyCount
        val loopStart = (writeAt - loopLength + history.size) % history.size
        for (i in 0 until count) {
            val elapsed = gapSamples++
            if (elapsed >= maxGapSamples) {
                samples[i] = 0f
                continue
            }
            val loopAt = elapsed % loopLength
            val first = history[(loopStart + loopAt) % history.size]
            val value = if (loopAt >= loopLength - fadeSamples && loopLength > fadeSamples) {
                val blend = (loopAt - (loopLength - fadeSamples)).toFloat() / fadeSamples
                val next = history[(loopStart + (loopAt - (loopLength - fadeSamples))) % history.size]
                first * (1f - blend) + next * blend
            } else first
            val fadeIn = (elapsed.toFloat() / fadeSamples).coerceIn(0f, 1f)
            val fadeOut = ((maxGapSamples - elapsed).toFloat() / fadeSamples).coerceIn(0f, 1f)
            samples[i] = value * minOf(fadeIn, fadeOut)
        }
        return count
    }
}

/** Bounded native PCM queue -> batched AudioTrack writes. This worker never runs on a video/DSP thread. */
internal class VtxAudioPlayer(private val engine: Engine) {
    @Volatile private var running = false
    @Volatile private var fillGaps = false
    @Volatile private var generation = 0L
    private var worker: Thread? = null
    private var track: AudioTrack? = null

    fun setFillGaps(on: Boolean) { fillGaps = on }

    @Synchronized fun setEnabled(on: Boolean) {
        if (on && worker?.isAlive == true) return
        if (!on && worker == null && track == null) {
            engine.setAudioEnabled(false)
            engine.setAudioRatePpm(0f)
            return
        }
        if (!on) {
            running = false
            engine.setAudioEnabled(false)
            engine.setAudioRatePpm(0f)
            val stoppingWorker = worker
            val stoppingTrack = track
            // Stop the blocking AudioTrack writer before joining it. Releasing a track while
            // WRITE_BLOCKING is still in flight can race the worker and crash native audio code.
            stoppingTrack?.let {
                try { it.pause(); it.flush(); it.stop() } catch (_: IllegalStateException) {}
            }
            stoppingWorker?.interrupt()
            stoppingWorker?.join(2_000)
            if (stoppingWorker?.isAlive == true) {
                engine.log("VTX audio: worker did not stop within 2 s; retaining AudioTrack until it exits")
                return
            }
            worker = null
            stoppingTrack?.release()
            track = null
            return
        }
        track?.let { old ->
            try { old.pause(); old.flush(); old.stop() } catch (_: IllegalStateException) {}
            old.release()
        }
        track = null
        worker = null
        generation++
        val myGeneration = generation
        val minimum = AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "48 kHz mono playback is not supported" }
        val output = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(48_000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(maxOf(minimum, 3840))
            .build()
        check(output.state == AudioTrack.STATE_INITIALIZED) { output.release(); "Cannot initialize audio output" }
        val capacityFrames = output.bufferCapacityInFrames
        val requestedInitialFrames = minOf(960, capacityFrames)
        val actualInitialFrames = output.setBufferSizeInFrames(requestedInitialFrames)
        if (actualInitialFrames < 0 || actualInitialFrames < requestedInitialFrames) {
            engine.log("VTX audio: initial buffer request $requestedInitialFrames frames returned $actualInitialFrames; active=${output.bufferSizeInFrames}, capacity=$capacityFrames")
        }
        track = output
        engine.setAudioEnabled(true)
        running = true
        output.play()
        worker = thread(name = "VTX audio", isDaemon = true) {
            val floats = FloatArray(480)
            val gapFiller = AudioGapFiller()
            val shorts = ShortArray(480)
            var integral = 0.0
            var nativeAudioGeneration = engine.audioGeneration()
            var droppedSinceLog = 0L
            var lastDropLogNs = System.nanoTime()
            var writtenFrames = 0L
            var playbackHeadBaseline = output.playbackHeadPosition.toLong() and 0xffff_ffffL
            var underruns = 0
            var lastStatsNs = System.nanoTime()
            var bufferAtCapacityLogged = false
            try {
                while (running && generation == myGeneration) {
                    val currentAudioGeneration = engine.audioGeneration()
                    if (currentAudioGeneration != nativeAudioGeneration) {
                        // Pause before flushing so no old-channel samples remain queued for playback.
                        output.pause()
                        output.flush()
                        playbackHeadBaseline = output.playbackHeadPosition.toLong() and 0xffff_ffffL
                        writtenFrames = 0L
                        output.play()
                        gapFiller.reset() // never conceal a new channel with audio from the previous one
                        nativeAudioGeneration = currentAudioGeneration
                    }
                    val count = engine.readAudio(floats)
                    if (engine.audioGeneration() != nativeAudioGeneration) continue
                    if (count > 0) {
                        gapFiller.process(floats, count, fillGaps)
                        for (i in 0 until count) shorts[i] = (floats[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                        var at = 0
                        while (at < count && running && generation == myGeneration) {
                            val n = output.write(shorts, at, count - at, AudioTrack.WRITE_BLOCKING)
                            if (n <= 0) {
                                if (n < 0 && generation == myGeneration) running = false
                                break
                            }
                            at += n
                            writtenFrames += n
                        }
                    } else Thread.sleep(3)

                    // A fast stale-backlog trim is a discontinuity. Clear accumulated PI windup
                    // before applying the slow clock-drift controller to the recovered queue.
                    val droppedNow = engine.readAudioDropped()
                    droppedSinceLog += droppedNow
                    integral = audioRateIntegralAfterDrop(integral, droppedNow)

                    // PI feedback is only for steady-state clock drift; the native live queue
                    // independently trims a >60 ms stall backlog to 30 ms on its next read.
                    val queued = engine.audioQueued()
                    val error = (1440 - queued).toDouble()
                    integral = (integral + error * 0.000002).coerceIn(-250.0, 250.0)
                    engine.setAudioRatePpm(audioRateCorrectionPpm(queued, 1440, integral))

                    // AudioTrack can clamp the active buffer; grow only within the allocated capacity.
                    val nowUnderruns = output.underrunCount
                    if (nowUnderruns > underruns) {
                        val currentFrames = output.bufferSizeInFrames
                        val newlyObserved = nowUnderruns - underruns
                        val requestedFrames = nextAudioTrackBufferSize(
                            currentFrames, capacityFrames, newlyObserved
                        )
                        if (requestedFrames > currentFrames) {
                            val actualFrames = output.setBufferSizeInFrames(requestedFrames)
                            if (actualFrames < 0) {
                                engine.log("VTX audio: buffer growth failed (error=$actualFrames, requested=$requestedFrames frames)")
                            } else if (actualFrames < requestedFrames) {
                                engine.log("VTX audio: buffer growth clamped to $actualFrames/$requestedFrames frames")
                            }
                            if (actualFrames >= capacityFrames) bufferAtCapacityLogged = true
                        } else if (!bufferAtCapacityLogged) {
                            engine.log("VTX audio: underrun recovery reached buffer capacity ($capacityFrames frames)")
                            bufferAtCapacityLogged = true
                        }
                        underruns = nowUnderruns
                    }

                    val nowNs = System.nanoTime()
                    if (nowNs - lastStatsNs >= 5_000_000_000L) {
                        val pending = audioTrackPendingFrames(
                            writtenFrames, output.playbackHeadPosition, playbackHeadBaseline
                        )
                        engine.log("VTX audio: queue=${queued / 48} ms, track=${pending / 48} ms, " +
                            "buffer=${output.bufferSizeInFrames / 48} ms, capacity=${capacityFrames / 48} ms, " +
                            "underruns=$underruns, " +
                            "lowLatency=${output.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY}")
                        lastStatsNs = nowNs
                    }

                    // Report queue recovery/overflow at a low rate, not on every audio batch.
                    if (droppedSinceLog > 0L && nowNs - lastDropLogNs >= 5_000_000_000L) {
                        engine.log("VTX audio: discarded $droppedSinceLog stale/overflow samples; queue=$queued samples")
                        droppedSinceLog = 0L
                        lastDropLogNs = nowNs
                    }
                }
            } catch (_: InterruptedException) {
                if (generation == myGeneration) running = false
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                if (generation == myGeneration) running = false
            } finally {
                if (droppedSinceLog > 0L) {
                    engine.log("VTX audio: discarded $droppedSinceLog stale/overflow samples before playback stopped")
                }
                if (generation == myGeneration) {
                    engine.setAudioEnabled(false)
                    engine.setAudioRatePpm(0f)
                }
            }
        }
    }

    @Synchronized fun close() = setEnabled(false)
}
