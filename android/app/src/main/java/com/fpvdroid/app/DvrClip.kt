package com.fpvdroid.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaMuxer
import android.media.MediaFormat
import java.nio.ByteBuffer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import java.io.FileDescriptor
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.concurrent.thread

/**
 * One clip's pictures on the native side (native/jni/dvr.cpp): the decoder's pictures go to the clip from the first
 * [open] that succeeds until [detach], or until the radio sends the picture elsewhere. Only the input worker calls
 * [open], [run] and [close].
 */
internal object DvrInput {
    /** A clip of the decoder's pictures, [width] x [height], with what lies over them (HDZero's OSD) in it if [osd]
     * (0: none could be made). */
    external fun begin(width: Int, height: Int, osd: Boolean): Long
    /** The clip takes no more pictures; its input worker draws out those queued. Again: nothing more. */
    external fun detach(handle: Long)
    /** Detached, by [detach] or by the radio. */
    external fun stopped(handle: Long): Boolean
    /** The input worker's EGL context on the encoder's [surface] (its raster [width] x [height]); false: not usable. */
    external fun open(handle: Long, surface: Surface, width: Int, height: Int): Boolean
    /** The input worker: every picture into the encoder until the clip ends. 0: ended, -1: a graphics error. */
    external fun run(handle: Long): Int
    external fun close(handle: Long)
    /** First picture capture time in steady-clock nanoseconds; -1 until the first frame is drawn. */
    external fun firstCapturedNs(handle: Long): Long
    /** After both workers: the clip's native side let go. Returns the pictures dropped (the queue full). */
    external fun dispose(handle: Long): Int
    /** The calling thread out of the way of the radio's: nice 10, on the slow cores (kp::calm_thread). */
    external fun calmThread(what: String)
}

/** EGL is thread-affine. The worker that validates the candidate keeps its context and feeds the
 * accepted surface. A rejected worker has finished all native teardown before the next trial. */
internal fun startDvrInput(open: () -> Boolean, feed: () -> Unit, close: () -> Unit): Thread {
    val ready = CompletableFuture<Unit>()
    val worker = thread(name = "DVR input") {
        try {
            check(open()) { "Cannot draw to DVR encoder surface" }
            ready.complete(Unit)
            feed()
        } catch (e: Throwable) {
            if (!ready.completeExceptionally(e)) throw e
        } finally { close() }
    }
    try {
        ready.join()
    } catch (e: CompletionException) {
        worker.join()
        throw IllegalStateException("Cannot start DVR input", e.cause)
    }
    return worker
}

/** The first of [candidates] to start; null: none does (logcat has each one's reason). */
internal fun <T : Any> startDvrCandidate(candidates: List<DvrCandidate>, start: (DvrCandidate) -> T): T? {
    for (candidate in candidates) {
        try {
            return start(candidate)
        } catch (e: Exception) {
            android.util.Log.w("fpvDROID", "DVR: ${candidate.encoder.name} rejected ${candidate.output}", e)
        }
    }
    return null
}

/** One foreground recording. The main thread starts and stops it, the input worker (native: [DvrInput.run]) puts
 * the pictures into the encoder, and a second worker drains the encoder to disk. A full codec surface can block
 * its submitter: draining on a separate thread lets the encoder keep returning output even during a slow swap.
 */
internal class DvrClip(private val context: Context, private val std: VideoStd, private val wide: Boolean,
                       private val osd: Boolean, private val policy: DvrBitrate,
                       private val audioSource: DvrAudioSource = DvrAudioSource.OFF,
                       private val deviceGain: Float = 1f, private val vtxGain: Float = 1f) : Clip {
    @Volatile private var abandoned = false   // the encoder failed or the file could not be written: no end of stream
    @Volatile private var inputError: Exception? = null
    @Volatile private var eosAt = 0L
    private var handle = 0L

    /** On the main thread, as is [done]. The handle stays valid until both workers have returned. */
    fun start(done: (String) -> Unit) {
        handle = DvrInput.begin(std.width, std.height, osd)
        check(handle != 0L) { str(R.string.dvr_no_input) }
        val main = Handler(Looper.getMainLooper())
        thread(name = "DVR output") {
            // First, so that the codec's and the muxer's threads, which this one starts, inherit its cores.
            DvrInput.calmThread("DVR output")
            val result = try {
                saveClip()
            } catch (e: Exception) {
                context.getString(R.string.dvr_failed, e.message ?: e.javaClass.simpleName)
            }
            main.post {
                stop()
                val drops = DvrInput.dispose(handle)
                handle = 0
                done(if (drops == 0) result
                    else context.resources.getQuantityString(R.plurals.dvr_frames_dropped, drops, result, drops))
            }
        }
    }

    override fun stop() {
        if (handle != 0L) DvrInput.detach(handle)
    }

    override val stopping: Boolean get() = handle != 0L && DvrInput.stopped(handle)

    /** What went wrong, said to the user by a toast (a failure of Android's own says it in Android's words). */
    private fun str(id: Int): String = context.getString(id)

    /** An empty clip or a failed codec, write or finalization leaves no broken gallery entry ([SharedFolder.put]). */
    private fun saveClip(): String {
        val name = "fpvDROID-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".mp4"
        DvrFolder.shared.put(context, name, "video/mp4") { uri ->
            checkNotNull(context.contentResolver.openFileDescriptor(uri, "rw")).use { encode(it.fileDescriptor) }
        }
        return context.getString(R.string.dvr_saved, "${DvrFolder.PATH}/$name")
    }

    private data class Started(val codec: MediaCodec, val surface: Surface, val output: DvrFormat, val input: Thread)

    private fun startEncoder(): Started {
        val candidates = DvrEncoders.candidates(DvrEncoders.byFormat, std, wide, policy)
        return startDvrCandidate(candidates) { (output, encoder, bitrate) ->
            var codec: MediaCodec? = null
            var surface: Surface? = null
            try {
                codec = MediaCodec.createByCodecName(encoder.name)
                val format = output.mediaFormat(encoder.mime, bitrate)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()
                val input = startDvrInput({ DvrInput.open(handle, surface, output.width, output.height) },
                    { feed(codec) }, { DvrInput.close(handle) })
                Started(codec, surface, output, input)
            } catch (e: Exception) {
                // Release this vendor instance before trying another. No samples have entered the MP4.
                try { surface?.release() } finally { codec?.release() }
                throw e
            }
        } ?: error(str(R.string.dvr_no_encoder))
    }

    private fun makeAudioCodec(): MediaCodec {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            return codec
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    private fun encode(fd: FileDescriptor) {
        val (codec, surface, output, input) = startEncoder()
        var audioCodec: MediaCodec? = null
        var audioInput: DvrAudioInput? = null
        try {
            val effectiveAudioSource = if (audioSource.usesDevice &&
                context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                val fallback = if (audioSource.usesVtx) DvrAudioSource.VTX else DvrAudioSource.OFF
                Engine.get().log("DVR: microphone permission unavailable; using $fallback audio")
                fallback
            } else audioSource
            if (effectiveAudioSource != DvrAudioSource.OFF) {
                val audio = makeAudioCodec()
                audioCodec = audio
                val capture = DvrAudioInput(context, Engine.get(), effectiveAudioSource, deviceGain, vtxGain)
                audioInput = capture
                capture.start(audio)
            }
            val mux = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try { drain(codec, audioCodec, audioInput, mux) } finally { mux.release() }
        } finally {
            // Always stop/join the video producer, even if audio initialization or muxer creation fails.
            abandoned = true
            stop()
            val a = audioCodec
            val source = audioInput
            if (a != null && source != null) {
                try { source.stop(a, signalEos = false) } catch (_: Exception) {}
            }
            try {
                try { codec.stop() } finally { input.join() }
            } finally {
                try { a?.stop() } catch (_: Exception) {}
                try { a?.release() } finally {
                    try { surface.release() } finally { codec.release() }
                }
            }
        }
    }

    private fun feed(codec: MediaCodec) {
        try {
            val ended = DvrInput.run(handle)
            if (abandoned) return
            check(ended == 0) { str(R.string.dvr_encoder_refused) }
            eosAt = SystemClock.elapsedRealtime()
            codec.signalEndOfInputStream()
        } catch (e: Exception) {
            inputError = e
        }
    }

    private data class PendingSample(val audio: Boolean, val data: ByteArray, val pts: Long, val flags: Int)

    private fun drain(video: MediaCodec, audio: MediaCodec?, audioInput: DvrAudioInput?, mux: MediaMuxer) {
        val vi = MediaCodec.BufferInfo()
        val ai = MediaCodec.BufferInfo()
        var videoTrack = -1
        var audioTrack = -1
        var started = false
        var videoEnded = false
        var audioEnded = audio == null
        var audioStopped = false
        var videoSamples = 0
        var timelineSet = false
        var videoPtsOffsetUs = 0L
        var audioPtsOffsetUs = 0L
        var lastOutput = 0L
        var stopAt = 0L
        val pending = ArrayList<PendingSample>()

        fun beginMuxIfReady() {
            if (started || !timelineSet || videoTrack < 0 || audio != null && audioTrack < 0) return
            mux.start()
            started = true
            pending.sortBy { it.pts + if (it.audio) audioPtsOffsetUs else videoPtsOffsetUs }
            for (sample in pending) writeTimed(mux, sample, videoTrack, audioTrack, audioPtsOffsetUs, videoPtsOffsetUs)
            pending.clear()
        }

        while (!videoEnded || !audioEnded) {
            inputError?.let { throw it }
            audioInput?.error?.let { throw it }

            val v = if (!videoEnded) video.dequeueOutputBuffer(vi, 10_000) else MediaCodec.INFO_TRY_AGAIN_LATER
            if (v == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                videoTrack = mux.addTrack(video.outputFormat)
                beginMuxIfReady()
            } else if (v >= 0) {
                lastOutput = SystemClock.elapsedRealtime()
                try {
                    if (vi.size > 0 && vi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buffer = checkNotNull(video.getOutputBuffer(v)).duplicate()
                        buffer.position(vi.offset)
                        buffer.limit(vi.offset + vi.size)
                        val bytes = ByteArray(vi.size)
                        buffer.get(bytes)
                        if (!timelineSet) {
                            val videoStartNs = DvrInput.firstCapturedNs(handle)
                            check(videoStartNs >= 0L) { "DVR video capture timestamp is unavailable" }
                            val audioStartNs = audioInput?.startTimeNs ?: videoStartNs
                            val originNs = minOf(videoStartNs, audioStartNs)
                            videoPtsOffsetUs = (videoStartNs - originNs) / 1000L
                            audioPtsOffsetUs = (audioStartNs - originNs) / 1000L
                            timelineSet = true
                            beginMuxIfReady()
                        }
                        val sample = PendingSample(false, bytes, vi.presentationTimeUs, vi.flags)
                        if (started) writeTimed(mux, sample, videoTrack, audioTrack, audioPtsOffsetUs, videoPtsOffsetUs) else {
                            check(pending.size < 256) { str(R.string.dvr_encoder_stuck) }
                            pending += sample
                        }
                        videoSamples++
                    }
                } finally { video.releaseOutputBuffer(v, false) }
                if (vi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    videoEnded = true
                    if (audio != null && audioInput != null && !audioStopped) {
                        audioInput.stop(audio, signalEos = true)
                        audioStopped = true
                    }
                }
            }

            if (audio != null && !audioEnded) {
                val a = audio.dequeueOutputBuffer(ai, if (videoEnded) 10_000 else 0)
                if (a == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    audioTrack = mux.addTrack(audio.outputFormat)
                    beginMuxIfReady()
                } else if (a >= 0) {
                    lastOutput = SystemClock.elapsedRealtime()
                    try {
                        if (ai.size > 0 && ai.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buffer = checkNotNull(audio.getOutputBuffer(a)).duplicate()
                            buffer.position(ai.offset)
                            buffer.limit(ai.offset + ai.size)
                            val bytes = ByteArray(ai.size)
                            buffer.get(bytes)
                            val sample = PendingSample(true, bytes, ai.presentationTimeUs, ai.flags)
                            if (started) writeTimed(mux, sample, videoTrack, audioTrack, audioPtsOffsetUs, videoPtsOffsetUs) else {
                                check(pending.size < 256) { str(R.string.dvr_encoder_stuck) }
                                pending += sample
                            }
                        }
                    } finally { audio.releaseOutputBuffer(a, false) }
                    if (ai.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) audioEnded = true
                }
            }

            if (!started && videoTrack >= 0 && audio == null) beginMuxIfReady()
            if (!videoEnded && stopAt == 0L && DvrInput.stopped(handle)) stopAt = SystemClock.elapsedRealtime()
            val finishing = maxOf(stopAt, eosAt)
            if (finishing > 0 && SystemClock.elapsedRealtime() - maxOf(finishing, lastOutput) > 5000)
                error(str(R.string.dvr_encoder_stuck))
        }
        check(videoSamples > 0) { str(R.string.dvr_no_pictures) }
        check(started) { "DVR muxer did not receive encoder formats" }
        mux.stop()
    }

    private fun writeTimed(mux: MediaMuxer, sample: PendingSample, videoTrack: Int, audioTrack: Int,
                           audioPtsOffsetUs: Long, videoPtsOffsetUs: Long) {
        val info = MediaCodec.BufferInfo()
        val offset = if (sample.audio) audioPtsOffsetUs else videoPtsOffsetUs
        info.set(0, sample.data.size, sample.pts + offset, sample.flags)
        mux.writeSampleData(if (sample.audio) audioTrack else videoTrack, ByteBuffer.wrap(sample.data), info)
    }
}
