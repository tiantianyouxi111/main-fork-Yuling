package top.izuna.yuling

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.ExifInterface
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val BG_TAG = "FoliaMonetBackground"
private const val MAX_BG_DIMENSION = 1920

/** Decodes a persisted document URI for the Monet background. Two entries are kept so a
 * recomposed poster or its card preview does not decode the same large photo twice. */
internal object MonetBackgroundLoader {
    private val cache = LinkedHashMap<String, ImageBitmap?>(2, 0.75f, true)

    fun load(context: Context, uri: String): ImageBitmap? {
        synchronized(cache) {
            if (cache.containsKey(uri)) return cache[uri]
        }
        val decoded = runCatching { decode(context, Uri.parse(uri)) }
            .onFailure { Log.w(BG_TAG, "Could not decode background image", it) }
            .getOrNull()
            ?.asImageBitmap()
        synchronized(cache) {
            cache[uri] = decoded
            while (cache.size > 2) {
                cache.remove(cache.keys.first())
            }
        }
        return decoded
    }

    private fun decode(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val max = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                var sample = 1
                while (max / sample > MAX_BG_DIMENSION) sample *= 2
                decoder.setTargetSampleSize(sample)
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options()
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > MAX_BG_DIMENSION) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val orientation = resolver.openInputStream(uri)?.use { input ->
            runCatching {
                ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        return rotated(bitmap, orientation)
    }

    private fun rotated(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }
}

@Composable
internal fun MonetImageBackground(uri: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = withContext(Dispatchers.IO) {
            MonetBackgroundLoader.load(context.applicationContext, uri)
        }
    }
    bitmap?.let { image ->
        Image(
            bitmap = image,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop,
            alignment = Alignment.Center,
        )
    }
}

@Composable
internal fun MonetVideoBackground(uri: String, playing: Boolean, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context -> MonetVideoView(context, uri).also { it.setPlaying(playing) } },
        update = { it.setPlaying(playing) },
        onRelease = { it.release() },
    )
}

/** Muted, looping TextureView background. Kept below the transparent Monet poster so the
 * poster's title, portrait, spectrum and native lyric ticker stay on top. */
private class MonetVideoView(context: Context, uri: String) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private val appContext = context.applicationContext
    private val uri = Uri.parse(uri)
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var prepared = false
    private var playWhenReady = false
    private var released = false

    init {
        isOpaque = true
        isClickable = false
        isFocusable = false
        surfaceTextureListener = this
    }

    fun setPlaying(playing: Boolean) {
        if (playWhenReady == playing) return
        playWhenReady = playing
        val current = player ?: return
        if (!prepared) return
        runCatching { if (playing) current.start() else current.pause() }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        releasePlayer()
        val target = Surface(texture)
        surface = target
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setDataSource(appContext, uri)
            mp.setSurface(target)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
            mp.setOnPreparedListener { preparedPlayer ->
                if (released || player !== preparedPlayer) return@setOnPreparedListener
                prepared = true
                if (playWhenReady) runCatching { preparedPlayer.start() }
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.w(BG_TAG, "Background video error $what/$extra")
                true
            }
            mp.prepareAsync()
        } catch (error: Exception) {
            Log.w(BG_TAG, "Could not prepare background video", error)
            releasePlayer()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    fun release() {
        released = true
        releasePlayer()
    }

    private fun releasePlayer() {
        prepared = false
        val current = player
        player = null
        if (current != null) {
            runCatching { current.setSurface(null) }
            runCatching { current.reset() }
            runCatching { current.release() }
        }
        surface?.let { runCatching { it.release() } }
        surface = null
    }
}
