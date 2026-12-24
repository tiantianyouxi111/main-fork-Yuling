package top.izuna.yuling

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Wallpapers from sites such as haowallpaper are usually 4K/8K, 60 fps videos. Decoding and
 * compositing those full-resolution frames behind the lyric canvas is too expensive on tablets,
 * so each large video is transcoded once into a 1080p/30 fps H.264 cache file (video only,
 * muted) using the hardware decoder + encoder. The cached copy is then played by the existing
 * MediaPlayer background path. Any unsupported codec or failure simply falls back to the
 * original video, so the feature never blocks playback.
 */
internal object BackgroundVideoOptimizer {
    private const val TAG = "FoliaBgVideo"
    private const val DIR_NAME = "monet_bg_video"
    private const val MAX_SIDE = 1920
    private const val TARGET_FPS = 30
    private const val TARGET_FRAME_NS = 31_000_000L
    private const val TIMEOUT_MS = 150_000L
    private const val MAX_DURATION_MS = 300_000L
    private const val MIN_CACHE_BYTES = 4096L
    private const val EGL_RECORDABLE_ANDROID = 0x3142
    private const val EGL_OPENGL_ES2_BIT = 0x0004

    private val lock = Any()
    private var active: Session? = null

    fun cachedFile(context: Context, uri: String): File? {
        if (uri.isEmpty()) return null
        val file = File(cacheDir(context), "bg_${keyFor(uri)}.mp4")
        return file.takeIf { it.isFile && it.length() > MIN_CACHE_BYTES }
    }

    fun cachedUri(context: Context, uri: String): String? =
        cachedFile(context, uri)?.let { Uri.fromFile(it).toString() }

    /** Start preparing the optimized copy without waiting for the background page to open. */
    fun warm(context: Context, uri: String) {
        if (uri.isEmpty() || cachedFile(context, uri) != null) return
        Thread({
            runCatching { optimizeIfNeeded(context.applicationContext, uri) }
                .onFailure { Log.w(TAG, "Background video warm-up failed", it) }
        }, "FoliaBgVideoWarm").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    fun cancel() {
        synchronized(lock) { active?.cancel() }
    }

    /**
     * Blocking helper intended for a background dispatcher. Returns the optimized file when
     * available, or null when the source is already light enough / cannot be transcoded.
     */
    fun optimizeIfNeeded(context: Context, uri: String): File? {
        val app = context.applicationContext
        cachedFile(app, uri)?.let { return it }
        if (!needsOptimization(app, uri)) return null
        val key = keyFor(uri)
        val outFile = File(cacheDir(app), "bg_$key.mp4")
        var session: Session
        var owner = false
        synchronized(lock) {
            val current = active
            if (current != null && current.key == key && !current.cancelled) {
                session = current
            } else {
                current?.cancel()
                session = Session(app, Uri.parse(uri), key, outFile)
                active = session
                owner = true
            }
        }
        if (!owner) {
            session.await()
            return cachedFile(app, uri)
        }
        val ok = session.run()
        synchronized(lock) { if (active === session) active = null }
        return if (ok) outFile.takeIf { it.isFile && it.length() > MIN_CACHE_BYTES } else null
    }

    private fun cacheDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun keyFor(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(16)
        for (i in 0 until 8) out.append(String.format("%02x", digest[i].toInt() and 0xff))
        return out.toString()
    }

    private fun needsOptimization(context: Context, uri: String): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uri))
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?: return false
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?: return false
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull() ?: 0f
            // Rotation metadata is not transformed by the encoder pass; leave rotated phone clips alone.
            if (rotation != 0) return false
            if (duration <= 0L || duration > MAX_DURATION_MS) return false
            maxOf(width, height) > MAX_SIDE || fps > TARGET_FPS + 1.5f
        } catch (error: Throwable) {
            Log.w(TAG, "Could not inspect background video", error)
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun prune(context: Context, keep: File) {
        runCatching {
            val files = cacheDir(context).listFiles { file ->
                file.isFile && file.name.endsWith(".mp4") && file != keep
            }?.sortedBy { it.lastModified() }?.toMutableList() ?: return
            while (files.size > 2) {
                val old = files.removeAt(0)
                old.delete()
            }
        }
    }

    private class Session(
        private val context: Context,
        private val uri: Uri,
        val key: String,
        private val outFile: File,
    ) {
        val done = CountDownLatch(1)
        @Volatile var cancelled = false
        @Volatile var success = false

        private val error = AtomicReference<Throwable?>(null)
        private val encoderDone = AtomicBoolean(false)
        private var finished = false
        private var workerThread: HandlerThread? = null
        private var handler: Handler? = null
        private var drainThread: Thread? = null
        private var extractor: MediaExtractor? = null
        private var decoder: MediaCodec? = null
        private var encoder: MediaCodec? = null
        private var muxer: MediaMuxer? = null
        private var inputSurface: Surface? = null
        private var decoderSurface: Surface? = null
        private var surfaceTexture: SurfaceTexture? = null
        private var egl: EncoderEgl? = null
        private var stepRunnable: Runnable? = null
        private var startedAt = 0L
        private var lastFrameAt = 0L
        private var decoderEos = false
        private var inputDone = false
        private var eosSignaled = false
        private var renderedFrames = 0
        private var lastRenderedSourceNs = -1L
        private var firstSourceNs = -1L
        private var lastPresentationNs = -1L
        private val texMatrix = FloatArray(16)

        fun cancel() {
            cancelled = true
        }

        fun await() {
            runCatching { done.await(TIMEOUT_MS + 10_000L, TimeUnit.MILLISECONDS) }
        }

        fun run(): Boolean {
            val thread = HandlerThread("FoliaBgTranscode").apply { start() }
            workerThread = thread
            val h = Handler(thread.looper)
            handler = h
            h.post { start(h) }
            if (!runCatching { done.await(TIMEOUT_MS + 10_000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                cancelled = true
            }
            return success
        }

        private fun start(h: Handler) {
            if (finished) return
            if (cancelled) {
                finish(false)
                return
            }
            val tempFile = File(outFile.parentFile, outFile.name + ".part")
            try {
                tempFile.delete()
                val ex = MediaExtractor()
                extractor = ex
                ex.setDataSource(context, uri, null)
                var trackIndex = -1
                var sourceFormat: MediaFormat? = null
                for (i in 0 until ex.trackCount) {
                    val format = ex.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") && trackIndex < 0) {
                        trackIndex = i
                        sourceFormat = format
                    }
                }
                val format = sourceFormat ?: throw IllegalStateException("No video track")
                if (trackIndex < 0) throw IllegalStateException("No video track")
                val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IllegalStateException("Missing mime")
                val srcW = format.getInteger(MediaFormat.KEY_WIDTH)
                val srcH = format.getInteger(MediaFormat.KEY_HEIGHT)
                val rotation = runCatching { format.getInteger("rotation-degrees") }.getOrDefault(0)
                if (srcW <= 0 || srcH <= 0 || rotation != 0) throw IllegalStateException("Unsupported video geometry")
                val target = targetSize(srcW, srcH)
                val outW = target.first
                val outH = target.second
                val bitrate = if (maxOf(outW, outH) >= 1600) 4_000_000 else 2_500_000

                muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                encoder = enc
                val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                }
                enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val encInput = enc.createInputSurface()
                inputSurface = encInput
                enc.start()

                val eglHolder = EncoderEgl(encInput, outW, outH)
                egl = eglHolder
                eglHolder.makeCurrent()
                val textureId = eglHolder.createExternalTexture()

                val texture = SurfaceTexture(textureId)
                surfaceTexture = texture
                texture.setDefaultBufferSize(srcW, srcH)
                texture.setOnFrameAvailableListener({ onFrameAvailable() }, h)
                val decSurface = Surface(texture)
                decoderSurface = decSurface

                val dec = MediaCodec.createDecoderByType(mime)
                decoder = dec
                dec.configure(format, decSurface, null, 0)
                dec.start()
                ex.selectTrack(trackIndex)

                drainThread = Thread({ drainEncoder() }, "FoliaBgMuxer").apply {
                    isDaemon = true
                    start()
                }
                startedAt = SystemClock.uptimeMillis()
                val step = Runnable { step() }
                stepRunnable = step
                h.post(step)
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
                finish(false)
            }
        }

        private fun targetSize(srcW: Int, srcH: Int): Pair<Int, Int> {
            val maxSide = maxOf(srcW, srcH)
            val scale = if (maxSide > MAX_SIDE) MAX_SIDE.toFloat() / maxSide else 1f
            val width = (srcW * scale).roundToInt().coerceAtLeast(16)
            val height = (srcH * scale).roundToInt().coerceAtLeast(16)
            val aspect = srcW.toFloat() / srcH.toFloat()
            fun even(value: Int) = (value + 1) and 1.inv()
            if (abs(aspect - 16f / 9f) < 0.025f) {
                return if (maxSide >= MAX_SIDE) 1920 to 1080 else even(width) to even(height)
            }
            fun align16(value: Int) = ((value + 15) / 16) * 16
            return align16(width) to align16(height)
        }

        private fun onFrameAvailable() {
            if (finished || cancelled) return
            val texture = surfaceTexture ?: return
            val eglHolder = egl ?: return
            try {
                texture.updateTexImage()
                val sourceNs = texture.timestamp
                lastFrameAt = SystemClock.uptimeMillis()
                if (firstSourceNs < 0) firstSourceNs = sourceNs
                // 4K wallpapers are commonly 60 fps. Keep at most 30 fps in the cached copy.
                if (lastRenderedSourceNs >= 0 && sourceNs - lastRenderedSourceNs < TARGET_FRAME_NS) return
                val presentationNs = (sourceNs - firstSourceNs).coerceAtLeast(lastPresentationNs + 1_000_000L)
                texture.getTransformMatrix(texMatrix)
                eglHolder.draw(texMatrix, presentationNs)
                lastRenderedSourceNs = sourceNs
                lastPresentationNs = presentationNs
                renderedFrames++
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
                cancelled = true
            }
        }

        private fun pumpInput() {
            if (inputDone || cancelled) return
            val dec = decoder ?: return
            val ex = extractor ?: return
            repeat(8) {
                val index = dec.dequeueInputBuffer(0L)
                if (index < 0) return
                val buffer = dec.getInputBuffer(index) ?: return
                val size = ex.readSampleData(buffer, 0)
                if (size < 0) {
                    dec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                    return
                }
                val ptsUs = ex.sampleTime
                dec.queueInputBuffer(index, 0, size, ptsUs, 0)
                ex.advance()
            }
        }

        private fun drainDecoder() {
            val dec = decoder ?: return
            val info = MediaCodec.BufferInfo()
            while (true) {
                val index = dec.dequeueOutputBuffer(info, 0L)
                if (index >= 0) {
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    dec.releaseOutputBuffer(index, !eos)
                    if (eos) decoderEos = true
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    continue
                } else {
                    break
                }
            }
        }

        private fun step() {
            if (finished) return
            if (cancelled || error.get() != null) {
                finish(false)
                return
            }
            val h = handler ?: return
            val now = SystemClock.uptimeMillis()
            if (now - startedAt > TIMEOUT_MS) {
                error.compareAndSet(null, IllegalStateException("Background video transcode timed out"))
                finish(false)
                return
            }
            try {
                pumpInput()
                drainDecoder()
                if (decoderEos && !eosSignaled) {
                    if (renderedFrames > 0 && now - lastFrameAt > 180L) {
                        encoder?.signalEndOfInputStream()
                        eosSignaled = true
                    } else if (renderedFrames == 0 && now - startedAt > 2_000L) {
                        throw IllegalStateException("No frames decoded")
                    }
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
                finish(false)
                return
            }
            if (encoderDone.get() || cancelled) {
                finish(error.get() == null && renderedFrames > 0)
                return
            }
            h.postDelayed(stepRunnable ?: return, 4L)
        }

        private fun drainEncoder() {
            val enc = encoder ?: return
            val mux = muxer ?: return
            val info = MediaCodec.BufferInfo()
            var track = -1
            var started = false
            try {
                while (!cancelled) {
                    val index = enc.dequeueOutputBuffer(info, 10_000L)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!started) {
                            track = mux.addTrack(enc.outputFormat)
                            mux.start()
                            started = true
                        }
                    } else if (index >= 0) {
                        val buffer = enc.getOutputBuffer(index)
                        if (buffer != null && started && info.size > 0 &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            mux.writeSampleData(track, buffer, info)
                        }
                        enc.releaseOutputBuffer(index, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            } finally {
                if (started) runCatching { mux.stop() }
                encoderDone.set(true)
            }
        }

        private fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            val tempFile = File(outFile.parentFile, outFile.name + ".part")
            runCatching { drainThread?.join(800L) }
            // Stop the producer before tearing down the surfaces it renders into.
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { surfaceTexture?.release() }
            runCatching { egl?.release() }
            runCatching { inputSurface?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { extractor?.release() }
            runCatching { muxer?.release() }
            val good = ok && error.get() == null && renderedFrames > 0 &&
                tempFile.isFile && tempFile.length() > MIN_CACHE_BYTES
            if (good) {
                runCatching {
                    outFile.parentFile?.mkdirs()
                    if (outFile.exists()) outFile.delete()
                    if (tempFile.renameTo(outFile) && outFile.length() > MIN_CACHE_BYTES) {
                        success = true
                        prune(context, outFile)
                    } else {
                        tempFile.delete()
                    }
                }
            } else {
                tempFile.delete()
                error.get()?.let { Log.w(TAG, "Background video transcode failed; using original", it) }
            }
            runCatching { workerThread?.quitSafely() }
            done.countDown()
        }
    }

    private class EncoderEgl(
        private val encoderSurface: Surface,
        private val width: Int,
        private val height: Int,
    ) {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var texture = 0
        private var matrixLocation = -1
        private var samplerLocation = -1
        private val vertexBuffer = floatBuffer(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        private val textureBuffer = floatBuffer(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display === EGL14.EGL_NO_DISPLAY) throw IllegalStateException("No EGL display")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                throw IllegalStateException("EGL initialize failed")
            }
            val configs = arrayOfNulls<EGLConfig?>(1)
            val count = IntArray(1)
            var config: EGLConfig? = null
            val candidates = listOf(
                intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL_RECORDABLE_ANDROID, 1,
                    EGL14.EGL_NONE,
                ),
                intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_NONE,
                ),
            )
            for (attributes in candidates) {
                if (EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) &&
                    count[0] > 0 && configs[0] != null
                ) {
                    config = configs[0]
                    break
                }
            }
            val picked = config ?: throw IllegalStateException("No EGL config")
            context = EGL14.eglCreateContext(
                display, picked, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            if (context === EGL14.EGL_NO_CONTEXT) throw IllegalStateException("No EGL context")
            surface = EGL14.eglCreateWindowSurface(display, picked, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
            if (surface === EGL14.EGL_NO_SURFACE) throw IllegalStateException("No EGL encoder surface")
            if (!eglMakeCurrent()) throw IllegalStateException("EGL make current failed")
            EGL14.eglSwapInterval(display, 0)
            program = buildProgram()
            matrixLocation = GLES20.glGetUniformLocation(program, "uTexMatrix")
            samplerLocation = GLES20.glGetUniformLocation(program, "sTexture")
            if (matrixLocation < 0 || samplerLocation < 0) throw IllegalStateException("Missing shader uniforms")
        }

        fun makeCurrent(): Boolean = eglMakeCurrent()

        private fun eglMakeCurrent(): Boolean =
            EGL14.eglMakeCurrent(display, surface, surface, context)

        fun createExternalTexture(): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texture = ids[0]
            if (texture == 0) throw IllegalStateException("Could not create external texture")
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            return texture
        }

        fun draw(matrix: FloatArray, presentationTimeNs: Long) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glUniform1i(samplerLocation, 0)
            GLES20.glUniformMatrix4fv(matrixLocation, 1, false, matrix, 0)
            vertexBuffer.position(0)
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
            GLES20.glEnableVertexAttribArray(0)
            textureBuffer.position(0)
            GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, textureBuffer)
            GLES20.glEnableVertexAttribArray(1)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(0)
            GLES20.glDisableVertexAttribArray(1)
            GLES20.glUseProgram(0)
            EGLExt.eglPresentationTimeANDROID(display, surface, presentationTimeNs)
            if (!EGL14.eglSwapBuffers(display, surface)) {
                throw IllegalStateException("EGL swap failed")
            }
        }

        fun release() {
            if (display !== EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglMakeCurrent(display, surface, surface, context) }
                if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
                if (texture != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(texture), 0) }
                runCatching {
                    EGL14.eglMakeCurrent(
                        display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
                    )
                }
                if (surface !== EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, surface) }
                if (context !== EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, context) }
                runCatching { EGL14.eglTerminate(display) }
            }
            display = EGL14.EGL_NO_DISPLAY
            context = EGL14.EGL_NO_CONTEXT
            surface = EGL14.EGL_NO_SURFACE
            program = 0
            texture = 0
        }

        private fun buildProgram(): Int {
            val vertex = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER.trimIndent())
            val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER.trimIndent())
            val result = GLES20.glCreateProgram()
            if (result == 0) throw IllegalStateException("Could not create GL program")
            GLES20.glAttachShader(result, vertex)
            GLES20.glAttachShader(result, fragment)
            GLES20.glBindAttribLocation(result, 0, "aPosition")
            GLES20.glBindAttribLocation(result, 1, "aTextureCoord")
            GLES20.glLinkProgram(result)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, linked, 0)
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            if (linked[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(result)
                GLES20.glDeleteProgram(result)
                throw IllegalStateException("GL link failed: $log")
            }
            return result
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            if (shader == 0) throw IllegalStateException("Could not create shader")
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("GL compile failed: $log")
            }
            return shader
        }

        private fun floatBuffer(vararg values: Float): java.nio.FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }

        companion object {
            private const val GL_TEXTURE_EXTERNAL_OES = 0x8D65
            private const val VERTEX_SHADER = """
                uniform mat4 uTexMatrix;
                attribute vec4 aPosition;
                attribute vec4 aTextureCoord;
                varying vec2 vTextureCoord;
                void main() {
                    gl_Position = aPosition;
                    vTextureCoord = (uTexMatrix * aTextureCoord).xy;
                }
            """
            private const val FRAGMENT_SHADER = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES sTexture;
                varying vec2 vTextureCoord;
                void main() {
                    gl_FragColor = texture2D(sTexture, vTextureCoord);
                }
            """
        }
    }
}