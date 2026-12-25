package com.fpvdroid.app

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Returns the producer-rate correction in ppm. Positive values produce more PCM samples; therefore a
 * queue above its target must receive a negative correction so it can drain.
 */
internal fun audioRateCorrectionPpm(queued: Int, target: Int, integral: Double): Float =
    (((target.toDouble() - queued.toDouble()) * 0.1 + integral).coerceIn(-500.0, 500.0)).toFloat()

/** Bounded native PCM queue -> batched AudioTrack writes. This worker never runs on a video/DSP thread. */
internal class VtxAudioPlayer(private val engine: Engine) {
    @Volatile private var running = false
    @Volatile private var generation = 0L
    private var worker: Thread? = null
    private var track: AudioTrack? = null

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
            worker?.interrupt()
            worker?.join(1000)
            worker = null
            track?.let {
                try { it.pause(); it.flush(); it.stop() } catch (_: IllegalStateException) {}
                it.release()
            }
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
        val output = AudioTrack(AudioManager.STREAM_MUSIC, 48_000, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 4, 8192), AudioTrack.MODE_STREAM)
        check(output.state == AudioTrack.STATE_INITIALIZED) { output.release(); "Cannot initialize audio output" }
        track = output
        engine.setAudioEnabled(true)
        running = true
        output.play()
        worker = thread(name = "VTX audio", isDaemon = true) {
            val floats = FloatArray(480)
            val shorts = ShortArray(480)
            var integral = 0.0
            var nativeAudioGeneration = engine.audioGeneration()
            var droppedSinceLog = 0L
            var lastDropLogNs = System.nanoTime()
            try {
                while (running && generation == myGeneration) {
                    val currentAudioGeneration = engine.audioGeneration()
                    if (currentAudioGeneration != nativeAudioGeneration) {
                        // A retune/mode change invalidates native queued PCM and anything already buffered by AudioTrack.
                        output.pause()
                        output.flush()
                        output.play()
                        nativeAudioGeneration = currentAudioGeneration
                        // Preserve the learned clock-drift term across retunes; only the stale queue is reset.
                    }
                    val count = engine.readAudio(floats)
                    if (engine.audioGeneration() != nativeAudioGeneration) continue
                    if (count > 0) {
                        for (i in 0 until count) shorts[i] = (floats[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                        var at = 0
                        while (at < count && running && generation == myGeneration) {
                            val n = output.write(shorts, at, count - at, AudioTrack.WRITE_BLOCKING)
                            if (n <= 0) {
                                if (n < 0 && generation == myGeneration) running = false
                                break
                            }
                            at += n
                        }
                    } else Thread.sleep(3)
                    // PI feedback: excess queued PCM slows production; a low queue speeds it up.
                    val queued = engine.audioQueued()
                    val error = (2880 - queued).toDouble()
                    integral = (integral + error * 0.000002).coerceIn(-250.0, 250.0)
                    engine.setAudioRatePpm(audioRateCorrectionPpm(queued, 2880, integral))

                    // Report queue recovery/overflow at a low rate, not on every audio batch.
                    droppedSinceLog += engine.readAudioDropped()
                    val nowNs = System.nanoTime()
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
