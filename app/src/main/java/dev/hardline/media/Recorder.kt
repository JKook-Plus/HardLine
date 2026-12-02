package dev.hardline.media

import android.media.MediaCodec
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.util.Log
import dev.hardline.core.Keys
import dev.hardline.core.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer

data class RecordingState(val startedAt: Long, val bytes: Long, val paused: Boolean, val motion: Boolean, val fileName: String, val pausedMs: Long = 0)

/**
 * Writes the record stream and the shared AAC stream into MP4 files. A new file is started at a
 * keyframe when the segment length or the 3.5 GB FAT32 guard is reached.
 */
class Recorder(
    private val storage: Storage,
    private val settings: Settings,
    private val video: VideoBroadcast,
    private val audio: AudioBroadcast,
    private val hasAudioInput: () -> Boolean,
    private val deviceName: () -> String?,
    private val onFileFinished: (name: String, uri: Uri, motion: Boolean) -> Unit,
    private val onError: (String) -> Unit,
) : VideoSink, AudioSink {
    val state = MutableStateFlow<RecordingState?>(null)

    private val lock = Any()
    private var active = false
    private var motion = false
    private var paused = false
    private var expectAudio = false
    private var startedMs = 0L
    private var pausedTotalMs = 0L
    private var pauseStartMs = 0L

    private var videoConfig: VideoConfig? = null
    private var audioConfig: AudioConfig? = null
    private var muxer: MediaMuxer? = null
    private var output: Storage.Output? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var needKey = true
    private var split = false
    private val timeline = SegmentTimeline()
    private var bytes = 0L
    private var segmentBytes = 0L
    private var segmentStartMs = 0L
    private var lastStateMs = 0L
    private var openFailed = false
    private var writeFailed = false
    private var lastSpaceCheckMs = 0L
    private var spaceKnown = false
    private var session = 0
    private var ended = false

    /** When a recording last stopped by itself, by [SystemClock.elapsedRealtime]; 0 if none did. */
    @Volatile var failedAt = 0L
        private set
    private val info = MediaCodec.BufferInfo()

    val isRecording: Boolean get() = active
    val isMotionRecording: Boolean get() = active && motion

    fun start(motion: Boolean = false): Boolean {
        synchronized(lock) {
            if (active) return true
            active = true
            this.motion = motion
            paused = false
            expectAudio = hasAudioInput()
            startedMs = SystemClock.elapsedRealtime()
            pausedTotalMs = 0
            bytes = 0
            openFailed = false
            ended = false
            session++
            videoConfig = null
            audioConfig = null
            timeline.reset()
            state.value = RecordingState(startedMs, 0, false, motion, "")
        }
        video.subscribe(this)
        if (expectAudio) audio.subscribe(this)
        if (video.lastError != null) {
            failedAt = SystemClock.elapsedRealtime()
            onError("Recording could not start: ${video.lastError}")
            stop()
            return false
        }
        return true
    }

    fun stop() {
        synchronized(lock) {
            if (!active) return
            active = false
        }
        try {
            video.unsubscribe(this)
            audio.unsubscribe(this)
        } finally {
            synchronized(lock) {
                closeFile()
                state.value = null
            }
        }
    }

    /**
     * Stops a recording that cannot go on. Stopping waits for the pipeline, which may itself be waiting
     * for the encoder, so it must not happen on the encoder's thread, where packets arrive.
     */
    private fun end() {
        ended = true
        failedAt = SystemClock.elapsedRealtime()
        val ending = session
        Handler(Looper.getMainLooper()).post { if (synchronized(lock) { session == ending }) stop() }
    }

    fun setPaused(value: Boolean): Unit = synchronized(lock) {
        if (!active || paused == value) return
        paused = value
        val now = SystemClock.elapsedRealtime()
        if (value) pauseStartMs = now else {
            pausedTotalMs += now - pauseStartMs
            needKey = true
            video.requestKeyFrame()
        }
        publish(force = true)
    }

    override fun onVideoConfig(config: VideoConfig): Unit = synchronized(lock) {
        // A track keeps the format it was made with, so another codec or size needs another file.
        if (muxer != null && videoConfig?.fits(config) == false) {
            closeFile()
            video.requestKeyFrame()
        }
        videoConfig = config
    }

    override fun onAudioConfig(config: AudioConfig) = synchronized(lock) { audioConfig = config }

    private fun openFile(mayTrim: Boolean = true): Boolean {
        val vc = videoConfig?.format ?: return false
        // Give the audio encoder a moment to announce its format, then go on without sound.
        if (expectAudio && audioConfig?.format == null && SystemClock.elapsedRealtime() - startedMs < 1500 && muxer == null && bytes == 0L) return false
        val name = storage.fileName(if (motion) "MOTION" else "VID", "mp4", deviceName())
        val out = storage.create(name, "video/mp4", motion)
        if (out == null) {
            openFailed = true
            onError("Could not create the recording file. Check the storage location in Settings.")
            return false
        }
        val free = Storage.freeBytes(out.descriptor.fileDescriptor)
        if (free != null && free < MIN_FREE) {
            out.finish(keep = false)
            if (mayTrim && settings[if (motion) Keys.motionLoopRecording else Keys.loopRecording]) {
                trim(null)
                return openFile(mayTrim = false)
            }
            openFailed = true
            onError("There is too little free space to record.")
            return false
        }
        return try {
            val m = MediaMuxer(out.descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrack = m.addTrack(vc)
            audioTrack = audioConfig?.format?.let { m.addTrack(it) } ?: -1
            m.start()
            muxer = m
            output = out
            needKey = true
            timeline.reset()
            segmentBytes = 0
            writeFailed = false
            spaceKnown = false
            split = false
            segmentStartMs = SystemClock.elapsedRealtime()
            publish(force = true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "muxer", e)
            out.finish(keep = false)
            openFailed = true
            onError("This device cannot write ${videoConfig?.codec?.label} into MP4: ${e.message}")
            false
        }
    }

    /** Returns the file if it was kept. */
    private fun closeFile(): Storage.Output? {
        val m = muxer ?: return null
        val out = output
        muxer = null
        output = null
        val stopped = runCatching { m.stop() }.isSuccess
        runCatching { m.release() }
        // A file that could not be finished is kept, because it may still be repaired, but it is not uploaded.
        out?.finish(keep = segmentBytes > 0)
        if (out == null || segmentBytes == 0L) return null
        // Stopping can succeed without the index when an earlier write has failed.
        if (stopped && !writeFailed) onFileFinished(out.name, out.uri, motion) else onError("${out.name} could not be finished and may not play.")
        return out
    }

    /** Whether the file can take more. Android 8 to 10 do not report failed writes, so space and size are checked as well. */
    private fun canWrite(): Boolean {
        if (writeFailed) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastSpaceCheckMs < 1000) return true
        lastSpaceCheckMs = now
        val fd = output?.descriptor?.fileDescriptor ?: return true
        val free = Storage.freeBytes(fd)
        val size = if (Build.VERSION.SDK_INT <= 29) runCatching { Os.fstat(fd).st_size }.getOrNull() else null
        val health = health(free, spaceKnown, segmentBytes, size)
        spaceKnown = free != null
        if (health == Health.LOST) writeFailed = true
        return health == Health.GOOD
    }

    /** Ends a file that cannot grow any further and goes on in a new one, for which loop mode makes room. */
    private fun recover(): Boolean {
        val retry = segmentBytes > MIN_SEGMENT || segmentBytes == bytes && bytes > 0
        val finished = closeFile()
        if (retry) {
            trim(finished)
            if (openFile()) {
                video.requestKeyFrame()
                return true
            }
        }
        onError("Recording stopped, because the file could not be continued. The storage may be full, or it was removed.")
        return false
    }

    override fun onVideoPacket(packet: VideoPacket) {
        var failed = false
        synchronized(lock) {
            if (!active || ended) return
            if (paused) {
                timeline.pause(packet.ptsUs)
                return
            }
            if (muxer == null && !openFile()) {
                if (openFailed) failed = true else return
            }
            if (!failed && split && packet.key) {
                split = false
                trim(closeFile())
                if (!openFile()) failed = true
            }
            if (!failed) {
                if (needKey) {
                    if (!packet.key) return
                    needKey = false
                    timeline.resume(packet.ptsUs)
                }
                write(videoTrack, packet.data, timeline.video(packet.ptsUs), packet.key)
                if (!canWrite()) failed = !recover()
            }
            if (!failed) {
                val now = SystemClock.elapsedRealtime()
                val minutes = settings[if (motion) Keys.motionSegmentMinutes else Keys.segmentMinutes]
                if (!split && ((minutes > 0 && now - segmentStartMs >= minutes * 60_000L) || (settings[Keys.fourGbLimit] && segmentBytes > FAT32_GUARD))) {
                    split = true
                    video.requestKeyFrame()
                }
                publish(force = false)
            }
            if (failed) end()
        }
    }

    override fun onAudioPacket(packet: AudioPacket): Unit = synchronized(lock) {
        if (!active || ended || paused || muxer == null || needKey || audioTrack < 0) return
        val pts = timeline.audio(packet.ptsUs)
        if (pts < 0) return
        write(audioTrack, packet.data, pts, true)
    }

    private fun write(track: Int, data: ByteArray, ptsUs: Long, key: Boolean) {
        info.set(0, data.size, ptsUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        try {
            muxer?.writeSampleData(track, ByteBuffer.wrap(data), info)
            bytes += data.size
            segmentBytes += data.size
        } catch (e: Exception) {
            if (!writeFailed) Log.w(TAG, "write failed: ${e.message}")
            // A sample the muxer does not like costs one sample; anything else means the file has ended.
            if (e !is IllegalArgumentException) writeFailed = true
        }
    }

    /** Loop recording: make room before the next segment, without touching the one just [finished]. */
    private fun trim(finished: Storage.Output?) {
        val loop = settings[if (motion) Keys.motionLoopRecording else Keys.loopRecording]
        if (!loop) return
        val limitGb = settings[if (motion) Keys.motionSpaceLimitGb else Keys.spaceLimitGb]
        storage.trim(motion, limitGb * 1_000_000_000L, 500_000_000L, finished)
    }

    private fun publish(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastStateMs < 500) return
        lastStateMs = now
        val pausedMs = pausedTotalMs + if (paused) now - pauseStartMs else 0
        state.value = RecordingState(startedMs, bytes, paused, motion, output?.name ?: "", pausedMs)
    }

    companion object {
        private const val TAG = "Recorder"
        private const val FAT32_GUARD = 3_500_000_000L
        /** Enough for the index that is written when a file is closed. */
        private const val MIN_FREE = 50_000_000L
        /** A shorter file means that starting a new one did not help. */
        private const val MIN_SEGMENT = 1_000_000L
        /** More than the muxer ever holds back; a file this far behind has stopped growing. */
        private const val MAX_UNWRITTEN = 32_000_000L

        internal enum class Health { GOOD, FULL, LOST }

        /**
         * The state of a file that [written] bytes were handed to. [free] is the space on its volume, null if
         * it cannot be read, and [size] the size of the file where failed writes are not reported. [Health.FULL]
         * leaves room to finish the file; [Health.LOST] means that some of it never got there.
         */
        internal fun health(free: Long?, spaceKnown: Boolean, written: Long, size: Long?): Health = when {
            free == null && spaceKnown -> Health.LOST
            size != null && written - size >= MAX_UNWRITTEN -> Health.LOST
            free != null && free < MIN_FREE -> Health.FULL
            else -> Health.GOOD
        }
    }
}
