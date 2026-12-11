package com.hinnka.mycamera.livephoto

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.opengl.*
import android.os.Bundle
import android.view.Surface
import androidx.core.app.ActivityCompat
import com.hinnka.mycamera.lut.LutConfig
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live Photo 录制管理器 (重构版 - 解决 OOM)
 *
 * 采用“实时编码+样本缓冲”方案：
 * 1. 持续将预览帧发送到硬件编码器 (MediaCodec)。
 * 2. 缓冲编码后的压缩数据 (H.264 Samples) 而非原始像素。
 * 3. 内存占用从数百 MB 降低到约 2-5 MB。
 */
class LivePhotoRecorder(
    private val context: Context,
    private val bufferDurationMs: Long = 1500L,
    private val postCaptureDurationMs: Long = 1500L,
    private val frameRateHz: Int = 30
) {
    companion object {
        private const val TAG = "LivePhotoRecorder"
        private const val MIME_TYPE_VIDEO = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val VIDEO_BITRATE = 8_000_000
        private const val I_FRAME_INTERVAL = 1
        private const val I_FRAME_INTERVAL_US = I_FRAME_INTERVAL * 1_000_000L
        private const val ENCODER_DRAIN_TIMEOUT_MS = 2_000L

        private const val MIME_TYPE_AUDIO = MediaFormat.MIMETYPE_AUDIO_AAC
        private const val AUDIO_SAMPLE_RATE = 44100
        private const val AUDIO_BITRATE = 64000
        private const val AUDIO_CHANNEL_COUNT = 1
    }

    // 核心组件
    // 缓冲区大小增加一部分裕量 (如增加 2000ms)，以确保在裁剪时能找到前置关键帧
    private val bufferCapacity = bufferDurationMs + postCaptureDurationMs + 2000L
    private val circularVideoRecorder = CircularSampleRecorder(bufferCapacity)
    private val circularAudioRecorder = CircularSampleRecorder(bufferCapacity)
    private val samplesLock = Any()

    class Capture internal constructor(
        internal val retainedFromUs: Long,
        internal val encodedThroughUs: StateFlow<Long?>,
        internal val requiresPreShutterKeyframe: Boolean,
    )

    private val pendingCaptures = mutableSetOf<Capture>()
    // A null value wakes waiting exports when this recording stops.
    private var encodedThroughUs = MutableStateFlow<Long?>(null)
    private var lastEncodedKeyframeUs = 0L

    @Volatile
    private var videoEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null

    @Volatile
    private var audioEncoder: MediaCodec? = null
    @Volatile
    private var audioRecord: AudioRecord? = null

    private var videoFormat: MediaFormat? = null

    private var audioFormat: MediaFormat? = null

    // 渲染组件 (负责将纹理绘制到编码器 Surface)
    private var lutRenderer: HardwareLutVideoRenderer? = null

    // 状态控制
    @Volatile
    private var isRunning = false
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var videoDrainJob: Job? = null
    private var audioDrainJob: Job? = null
    private var audioRecordJob: Job? = null
    @Volatile
    private var pendingReleaseJob: Job? = null
    private val renderDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val hardwareMutex = Mutex()

    @Volatile
    private var lastFrameTimestampUs: Long = 0
    private var lastSharedContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var lastWidth: Int = 0
    private var lastHeight: Int = 0
    // Accessed on renderDispatcher.
    private var lastSyncRequestUs = 0L

    /**
     * 更新实时编码器的配置（如 LUT 或色彩配方）
     */
    fun updateConfig(lutConfig: LutConfig?, params: ColorRecipeParams?) {
        lutRenderer?.updateConfig(lutConfig, params)
    }

    /**
     * 开始录制 (当实况照片模式开启时调用)
     */
    fun startRecording() = synchronized(samplesLock) {
        if (isRunning) return@synchronized
        resetSamples()
        isRunning = true
        lastFrameTimestampUs = 0
        PLog.d(TAG, "Live Photo recording prepared")
    }

    private fun resetSamples() {
        encodedThroughUs.value = null
        encodedThroughUs = MutableStateFlow(Long.MIN_VALUE)
        lastEncodedKeyframeUs = 0L
        pendingCaptures.clear()
        circularVideoRecorder.startRecording()
        circularAudioRecorder.startRecording()
        videoFormat = null
        audioFormat = null
    }

    /**
     * 停止录制 (当实况照片模式关闭或相机关闭时调用)
     */
    fun stopRecording() = synchronized(samplesLock) {
        if (!isRunning) return@synchronized
        isRunning = false
        circularVideoRecorder.stopRecording()
        circularAudioRecorder.stopRecording()
        encodedThroughUs.value = null
        pendingReleaseJob = scope.launch(renderDispatcher) {
            hardwareMutex.withLock {
                releaseHardwareLocked()
            }
        }
        PLog.d(TAG, "Live Photo recording stopped")
    }

    fun stopRecordingAndAwaitRelease(timeoutMs: Long = 500L) {
        stopRecording()
        val releaseJob = pendingReleaseJob ?: return
        if (releaseJob.isCompleted) return
        val completed = runBlocking {
            withTimeoutOrNull(timeoutMs) {
                releaseJob.join()
                true
            } ?: false
        }
        if (!completed) {
            PLog.w(TAG, "Timed out waiting ${timeoutMs}ms for Live Photo hardware release")
        }
    }

    /**
     * 处理预览帧 (GL 线程调用)
     */
    fun onPreviewFrame(
        textureId: Int,
        transformMatrix: FloatArray,
        width: Int,
        height: Int,
        timestampNs: Long,
        lutConfig: LutConfig?,
        params: ColorRecipeParams?,
        sharedContext: EGLContext,
        sharedDisplay: EGLDisplay,
        fenceSync: EGLSync? = null,
        onFrameConsumed: (() -> Unit)? = null,
    ) {
        val timestampUs = timestampNs / 1000
        val frameReleased = AtomicBoolean(false)
        fun releasePendingFrame() {
            if (!frameReleased.compareAndSet(false, true)) return
            if (fenceSync != null && fenceSync != EGL15.EGL_NO_SYNC && sharedDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL15.eglDestroySync(sharedDisplay, fenceSync)
            }
            onFrameConsumed?.invoke()
        }

        val frameRecording = synchronized(samplesLock) {
            if (!isRunning || timestampUs <= lastFrameTimestampUs) null
            else {
                lastFrameTimestampUs = timestampUs
                encodedThroughUs
            }
        }
        if (frameRecording == null) {
            releasePendingFrame()
            return
        }

        val matrix = transformMatrix.clone()
        val job = scope.launch(renderDispatcher) {
            try {
                hardwareMutex.withLock {
                    var recording: MutableStateFlow<Long?> = frameRecording
                    fun isCurrentRecording() = synchronized(samplesLock) {
                        isRunning && recording === encodedThroughUs
                    }
                    if (!isCurrentRecording()) return@withLock

                    // 如果上下文发生了变化（比如 App 重入）或者分辨率发生了变化（旋转），必须释放旧编码器并重新创建
                    if (videoEncoder != null && (
                                (lastSharedContext != EGL14.EGL_NO_CONTEXT && lastSharedContext != sharedContext) ||
                                        (lastWidth != width || lastHeight != height)
                                )
                    ) {
                        PLog.w(TAG, "Shared EGL Context or dimensions changed, forcing encoder re-init.")
                        releaseHardwareLocked()
                        synchronized(samplesLock) {
                            if (!isRunning || recording !== encodedThroughUs) return@withLock
                            resetSamples()
                            recording = encodedThroughUs
                        }
                    }

                    // 延迟初始化编码器
                    if (videoEncoder == null && sharedContext != EGL14.EGL_NO_CONTEXT) {
                        initEncoder(width, height, lutConfig, params, sharedContext, sharedDisplay, recording)
                        lastSharedContext = sharedContext
                        lastWidth = width
                        lastHeight = height
                    }

                    if (!isCurrentRecording()) return@withLock

                    requestSyncFrameIfDue(timestampUs)
                    try {
                        lutRenderer?.renderFrame(textureId, matrix, timestampUs, fenceSync = fenceSync)
                    } catch (e: Exception) {
                        PLog.e(TAG, "Failed to render Live Photo frame: timestampUs=$timestampUs", e)
                    }
                }
            } finally {
                releasePendingFrame()
            }
        }
        if (job.isCancelled) {
            releasePendingFrame()
        }
    }

    private fun requestSyncFrameIfDue(timestampUs: Long) {
        val encoder = videoEncoder ?: return
        if (lastSyncRequestUs == 0L) lastSyncRequestUs = timestampUs
        val lastKeyframeUs = synchronized(samplesLock) { lastEncodedKeyframeUs }
        // Some encoders count frames for their configured GOP. Preview gaps then
        // make that GOP last much longer than one second on the capture timeline.
        if (timestampUs - maxOf(lastKeyframeUs, lastSyncRequestUs) < I_FRAME_INTERVAL_US) return
        lastSyncRequestUs = timestampUs
        try {
            encoder.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (e: IllegalStateException) {
            PLog.w(TAG, "Unable to request Live Photo keyframe: ${e.message}")
        }
    }

    private fun initEncoder(
        width: Int,
        height: Int,
        lutConfig: LutConfig?,
        params: ColorRecipeParams?,
        sharedContext: EGLContext,
        sharedDisplay: EGLDisplay,
        progress: MutableStateFlow<Long?>,
    ) {
        try {
            var w = width
            var h = height

            // Ensure even dimensions
            if (w % 2 != 0) w--
            if (h % 2 != 0) h--

            // Video Encoder
            val videoFormat = MediaFormat.createVideoFormat(MIME_TYPE_VIDEO, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRateHz)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }

            videoEncoder = MediaCodec.createEncoderByType(MIME_TYPE_VIDEO).apply {
                configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = createInputSurface()
                start()
            }
            lastSyncRequestUs = 0L

            // Audio Record & Encoder
            initAudio()

            lutRenderer = HardwareLutVideoRenderer(w, h, lutConfig, params).apply {
                initialize(inputSurface!!, sharedContext, sharedDisplay)
            }

            startDraining(progress)
            PLog.d(TAG, "Encoders initialized: ${w}x${h}")
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to init encoders", e)
        }
    }

    private fun initAudio() {
        try {
            val bufferSize = AudioRecord.getMinBufferSize(
                AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (bufferSize <= 0) return

            if (ActivityCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2
            )
            if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                audioRecord = recorder
                recorder.startRecording()
            } else {
                PLog.e(TAG, "AudioRecord state not initialized")
                recorder.release()
                return
            }

            val format = MediaFormat.createAudioFormat(MIME_TYPE_AUDIO, AUDIO_SAMPLE_RATE, AUDIO_CHANNEL_COUNT).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }

            audioEncoder = MediaCodec.createEncoderByType(MIME_TYPE_AUDIO).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            startAudioRecordingLoop()
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to init audio", e)
        }
    }

    private fun startAudioRecordingLoop() {
        audioRecordJob = scope.launch {
            val buffer = ByteArray(2048)
            while (isActive && isRunning) {
                try {
                    val record = audioRecord ?: break
                    val encoder = audioEncoder ?: break
                    val len = record.read(buffer, 0, buffer.size)
                    if (len > 0 && isRunning) {
                        val inputBufferIndex = try {
                            encoder.dequeueInputBuffer(10_000L)
                        } catch (e: IllegalStateException) {
                            break
                        }
                        if (!isActive || !isRunning) break
                        if (inputBufferIndex >= 0) {
                            val inputBuffer = encoder.getInputBuffer(inputBufferIndex)
                            inputBuffer?.clear()
                            if (inputBuffer == null || inputBuffer.remaining() < len) {
                                PLog.w(
                                    TAG,
                                    "Audio input buffer too small: len=$len, remaining=${inputBuffer?.remaining() ?: -1}"
                                )
                                try {
                                    encoder.queueInputBuffer(
                                        inputBufferIndex,
                                        0,
                                        0,
                                        android.os.SystemClock.elapsedRealtimeNanos() / 1000,
                                        0
                                    )
                                } catch (e: IllegalStateException) {
                                    break
                                }
                                continue
                            }
                            inputBuffer.put(buffer, 0, len)
                            try {
                                encoder.queueInputBuffer(
                                    inputBufferIndex,
                                    0,
                                    len,
                                    android.os.SystemClock.elapsedRealtimeNanos() / 1000,
                                    0
                                )
                            } catch (e: IllegalStateException) {
                                break
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e !is IllegalStateException) {
                        PLog.e(TAG, "Error in audio recording loop", e)
                    }
                    break
                }
            }
        }
    }

    internal fun snapshot(): Capture? = synchronized(samplesLock) {
        if (!isRunning) return@synchronized null
        val retainFromUs = lastFrameTimestampUs.takeIf { it > 0L }?.let(::earliestClipStartUs)
            ?: Long.MIN_VALUE
        reserveCapture(retainFromUs, requiresPreShutterKeyframe = false)
    }

    /** A cached still must already have a decodable pre-roll in the rolling buffer. */
    internal fun snapshotAt(imageTimestampUs: Long): Capture? = synchronized(samplesLock) {
        if (!isRunning || imageTimestampUs <= 0L) return@synchronized null
        val startIndex = findClipStart(
            circularVideoRecorder.snapshot(), imageTimestampUs, imageTimestampUs,
            earliestClipStartUs(imageTimestampUs), requiresPreShutterKeyframe = true,
        )
        if (startIndex < 0) return@synchronized null
        reserveCapture(earliestClipStartUs(imageTimestampUs), requiresPreShutterKeyframe = true)
    }

    private fun earliestClipStartUs(centerUs: Long): Long =
        centerUs - bufferDurationMs * 1_000L - I_FRAME_INTERVAL_US

    private fun reserveCapture(retainFromUs: Long, requiresPreShutterKeyframe: Boolean): Capture {
        // A regular still may arrive after this preview frame. Retain candidates here
        // and select the final keyframe against the still timestamp during export.
        circularVideoRecorder.retainFrom(retainFromUs)
        circularAudioRecorder.retainFrom(retainFromUs)
        return Capture(retainFromUs, encodedThroughUs, requiresPreShutterKeyframe).also { pendingCaptures.add(it) }
    }

    private fun releaseCaptureRetention(capture: Capture) {
        if (capture.encodedThroughUs !== encodedThroughUs) return
        circularVideoRecorder.releaseRetention(capture.retainedFromUs)
        circularAudioRecorder.releaseRetention(capture.retainedFromUs)
    }

    internal fun cancelCapture(capture: Capture) = synchronized(samplesLock) {
        if (pendingCaptures.remove(capture)) releaseCaptureRetention(capture)
    }

    private fun findClipStart(
        samples: List<CircularSampleRecorder.Sample>,
        centerUs: Long,
        endUs: Long,
        earliestStartUs: Long,
        requiresPreShutterKeyframe: Boolean,
    ): Int {
        val desiredStartUs = centerUs - bufferDurationMs * 1_000L
        val prerollStart = samples.indexOfLast {
            it.info.presentationTimeUs in earliestStartUs..desiredStartUs &&
                (it.info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
        }
        if (prerollStart >= 0) return prerollStart

        // Allow a shorter pre-roll when the encoder has no keyframe near the
        // desired start. A fresh still can also precede the first decodable frame.
        val latestStartUs = if (requiresPreShutterKeyframe) centerUs else endUs
        return samples.indexOfFirst {
            it.info.presentationTimeUs in maxOf(earliestStartUs, desiredStartUs)..latestStartUs &&
                (it.info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
        }
    }

    internal fun recordVideo(
        capture: Capture,
        centerUs: Long,
        onCaptured: (File, Long) -> Unit,
    ) {
        if (!synchronized(samplesLock) { pendingCaptures.remove(capture) }) {
            onCaptured(File("error"), 0L)
            return
        }
        val endUs = centerUs + postCaptureDurationMs * 1_000L
        scope.launch {
            var outputFile: File? = null
            val result = try {
                val clip = try {
                    withTimeout(postCaptureDurationMs + ENCODER_DRAIN_TIMEOUT_MS) {
                        capture.encodedThroughUs.first { it == null || it >= endUs }
                    }
                    synchronized(samplesLock) { snapshotClip(capture, centerUs, endUs) }
                } finally {
                    synchronized(samplesLock) { releaseCaptureRetention(capture) }
                }
                val videoFile = File(context.cacheDir, "livephoto_${java.util.UUID.randomUUID()}.mp4")
                outputFile = videoFile
                muxVideo(videoFile, clip)
                val coverTimestampUs = (centerUs - clip.videoSamples.first().info.presentationTimeUs)
                    .coerceAtLeast(0L)
                videoFile to coverTimestampUs
            } catch (e: Exception) {
                outputFile?.delete()
                PLog.e(
                    TAG,
                    "Failed to export Live Photo: center=$centerUs, end=$endUs, " +
                        "preview=$lastFrameTimestampUs, encoded=${capture.encodedThroughUs.value}, " +
                        "retainedFrom=${capture.retainedFromUs}",
                    e,
                )
                File("error") to 0L
            }
            onCaptured(result.first, result.second)
        }
    }

    private data class Clip(
        val videoSamples: List<CircularSampleRecorder.Sample>,
        val audioSamples: List<CircularSampleRecorder.Sample>,
        val videoFormat: MediaFormat,
        val audioFormat: MediaFormat?,
        val endUs: Long,
    )

    private fun snapshotClip(capture: Capture, centerUs: Long, endUs: Long): Clip {
        check(capture.encodedThroughUs === encodedThroughUs) { "Live Photo encoder changed during capture" }
        val samples = circularVideoRecorder.snapshot()
        val format = checkNotNull(videoFormat) { "No Live Photo video format" }
        val lastEncodedUs = samples.lastOrNull()?.info?.presentationTimeUs
        check(lastEncodedUs != null && lastEncodedUs >= endUs) { "Live Photo post-roll is incomplete" }

        val earliestStartUs = maxOf(capture.retainedFromUs, earliestClipStartUs(centerUs))
        val startIndex = findClipStart(
            samples, centerUs, endUs, earliestStartUs, capture.requiresPreShutterKeyframe,
        )
        // The first encoded sample at or after endUs confirms the end has arrived.
        // It may be far away if a still capture interrupted the preview.
        val endIndex = samples.indexOfLast { it.info.presentationTimeUs < endUs }
        check(startIndex >= 0 && endIndex > startIndex) {
            "No decodable Live Photo clip in [$earliestStartUs, $endUs]"
        }

        val videoSamples = samples.subList(startIndex, endIndex + 1)
        val firstUs = videoSamples.first().info.presentationTimeUs
        val lastUs = videoSamples.last().info.presentationTimeUs
        check(lastUs >= centerUs) { "Live Photo has no video at or after the still timestamp" }
        val audioSamples = circularAudioRecorder.snapshot().filter {
            it.info.presentationTimeUs in firstUs..lastUs
        }
        PLog.d(TAG, "Live Photo clip: center=$centerUs, selected=[$firstUs, $lastUs], end=$endUs")
        return Clip(videoSamples, audioSamples, format, audioFormat, endUs)
    }

    private fun startDraining(progress: MutableStateFlow<Long?>) {
        videoDrainJob = scope.launch {
            val bufferInfo = MediaCodec.BufferInfo()
            while (isActive && isRunning) {
                try {
                    val encoderRef = videoEncoder ?: break
                    val outputBufferIndex = try {
                        encoderRef.dequeueOutputBuffer(bufferInfo, 10_000L)
                    } catch (e: IllegalStateException) {
                        // 编码器可能在 dequeue 时被 stop 了
                        PLog.d(TAG, "Video encoder dequeue cancelled (encoder stopped)")
                        break
                    }
                    if (!isActive || !isRunning) break

                    if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        synchronized(samplesLock) {
                            if (isRunning && progress === encodedThroughUs) videoFormat = encoderRef.outputFormat
                        }
                        PLog.d(TAG, "Video encoder format changed: $videoFormat")
                    } else if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        //PLog.v(TAG, "Video encoder dequeue timeout")
                    } else if (outputBufferIndex >= 0) {
                        val outputBuffer = encoderRef.getOutputBuffer(outputBufferIndex)
                        if (outputBuffer != null && bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            synchronized(samplesLock) {
                                if (isRunning && progress === encodedThroughUs) {
                                    circularVideoRecorder.addSample(outputBuffer, bufferInfo)
                                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                        lastEncodedKeyframeUs = bufferInfo.presentationTimeUs
                                    }
                                    progress.value = bufferInfo.presentationTimeUs
                                }
                            }
                        }
                        encoderRef.releaseOutputBuffer(outputBufferIndex, false)
                    }
                } catch (e: Exception) {
                    PLog.e(TAG, "Error draining video encoder", e)
                    break
                }
            }
        }

        audioDrainJob = scope.launch {
            val bufferInfo = MediaCodec.BufferInfo()
            while (isActive && isRunning) {
                try {
                    val encoderRef = audioEncoder ?: break
                    val outputBufferIndex = try {
                        encoderRef.dequeueOutputBuffer(bufferInfo, 10_000L)
                    } catch (e: IllegalStateException) {
                        PLog.d(TAG, "Audio encoder dequeue cancelled (encoder stopped)")
                        break
                    }
                    if (!isActive || !isRunning) break

                    if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        synchronized(samplesLock) {
                            if (isRunning && progress === encodedThroughUs) audioFormat = encoderRef.outputFormat
                        }
                        PLog.d(TAG, "Audio encoder format changed: $audioFormat")
                    } else if (outputBufferIndex >= 0) {
                        val outputBuffer = encoderRef.getOutputBuffer(outputBufferIndex)
                        if (outputBuffer != null && bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            synchronized(samplesLock) {
                                if (isRunning && progress === encodedThroughUs) {
                                    circularAudioRecorder.addSample(outputBuffer, bufferInfo)
                                }
                            }
                        }
                        encoderRef.releaseOutputBuffer(outputBufferIndex, false)
                    }
                } catch (e: IllegalStateException) {
                    PLog.w(TAG, "Error draining audio encoder", e)
                    break
                } catch (e: Exception) {
                    PLog.e(TAG, "Error draining audio encoder", e)
                    break
                }
            }
        }
    }

    private fun muxVideo(outputFile: File, clip: Clip) {
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoTrackIndex = muxer.addTrack(clip.videoFormat)
            val audioTrackIndex = clip.audioFormat?.takeIf { clip.audioSamples.isNotEmpty() }?.let(muxer::addTrack)
            muxer.start()
            val baseTimeUs = clip.videoSamples.first().info.presentationTimeUs
            val endOfStream = ByteBuffer.allocateDirect(0)
            fun writeSamples(trackIndex: Int, samples: List<CircularSampleRecorder.Sample>) {
                val info = MediaCodec.BufferInfo()
                samples.forEach { sample ->
                    info.set(0, sample.info.size, sample.info.presentationTimeUs - baseTimeUs, sample.info.flags)
                    muxer.writeSampleData(trackIndex, ByteBuffer.wrap(sample.data), info)
                }
                // Bound the final sample duration even if the preceding frames had a long gap.
                info.set(0, 0, clip.endUs - baseTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                muxer.writeSampleData(trackIndex, endOfStream, info)
            }
            writeSamples(videoTrackIndex, clip.videoSamples)
            if (audioTrackIndex != null) writeSamples(audioTrackIndex, clip.audioSamples)
            muxer.stop()
        } finally {
            muxer.release()
        }
        PLog.d(TAG, "Muxed ${clip.videoSamples.size} video and ${clip.audioSamples.size} audio samples to ${outputFile.name}")
    }

    private suspend fun releaseHardwareLocked() {
        val jobs = listOfNotNull(videoDrainJob, audioDrainJob, audioRecordJob)
        videoDrainJob = null
        audioDrainJob = null
        audioRecordJob = null

        audioRecord?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
        }
        jobs.forEach { it.cancel() }
        jobs.joinAll()

        internalReleaseLocked()
    }

    private fun internalReleaseLocked() {
        videoEncoder?.let {
            try {
                it.stop()
                it.release()
            } catch (e: Exception) {
                PLog.w(TAG, "Error releasing video encoder: ${e.message}")
            }
        }
        videoEncoder = null
        inputSurface = null

        audioEncoder?.let {
            try {
                it.stop()
                it.release()
            } catch (e: Exception) {
                PLog.w(TAG, "Error releasing audio encoder: ${e.message}")
            }
        }
        audioEncoder = null

        audioRecord?.let {
            try {
                it.stop()
                it.release()
            } catch (e: Exception) {
                PLog.w(TAG, "Error releasing audio record: ${e.message}")
            }
        }
        audioRecord = null

        lutRenderer?.release()
        lutRenderer = null

        lastSharedContext = EGL14.EGL_NO_CONTEXT
        PLog.d(TAG, "Live Photo hardware resources released")
    }

    // 简单透出状态
    fun isRecording(): Boolean = isRunning
}
