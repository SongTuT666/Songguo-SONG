package com.songguomusic.app.visual.emily

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import com.songguomusic.app.player.VisualHandoff
import java.io.ByteArrayOutputStream
import com.songguomusic.app.visual.immersive.StageBackdropMix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.songguomusic.app.util.ArtworkRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil3.request.allowHardware
import coil3.asDrawable

internal suspend fun loadStageArtwork(context: android.content.Context, uri: String, size: Int): Bitmap? = try {
    val result = context.imageLoader.execute(ImageRequest.Builder(context).data(ArtworkRequest(android.net.Uri.parse(uri)))
        .size(size).allowHardware(false).build())
    withContext(Dispatchers.Default) { (result as? SuccessResult)?.image?.asDrawable(context.resources)?.toBitmap() }
} catch (e: CancellationException) { throw e } catch (_: Exception) { null }

internal class StageHandoff(val mix: VisualHandoff, val duet: JSONObject?)

/** One optional, view-scoped preview. No remote URL or playback resource is sent to WebView. */
internal class HandoffArtwork(private val context: Context) {
    var backdrop: StageBackdropMix? = null
    private data class Preview(val revision: Long, val bytes: ByteArray, val mime: String, val bitmap: Bitmap)
    private var revision = 0L
    private var target: String? = null
    private var artwork: String? = null
    private var pending: Job? = null
    @Volatile private var preview: Preview? = null

    fun clear() {
        revision++
        pending?.cancel()
        pending = null
        backdrop?.sample = null
        preview = null
        target = null
        artwork = null
    }

    fun resource(id: Long?): Pair<ByteArray, String>? =
        preview?.takeIf { it.revision == id }?.let { it.bytes to it.mime }

    fun reuseEncoded(key: String, uri: String?): Pair<ByteArray, String>? =
        preview?.takeIf { target == key && !uri.isNullOrBlank() && artwork == uri }
            ?.let { it.bytes to it.mime }

    fun snapshot(handoff: VisualHandoff?, key: String): JSONObject? {
        val mix = handoff?.takeIf { it.includes(key) }
        if (mix == null) {
            backdrop?.sample = null
            // Retain the already-encoded incoming cover for the landed target song so a slightly
            // delayed submitCover() still hits reuseEncoded() in 0 ms instead of re-encoding JPEG.
            if (target != null && (target != key || preview == null)) clear()
            return null
        }
        if (target != mix.to || artwork != mix.artwork) {
            clear()
            target = mix.to
            artwork = mix.artwork
            val uri = mix.artwork
            if (key == mix.from && !uri.isNullOrBlank()) prepare(uri, revision)
        }
        backdrop?.sample = preview?.takeIf { mix.progress > 0f }?.let {
            StageBackdropMix.Sample(mix.from, mix.to, it.bitmap, mix.progress)
        }
        return JSONObject().apply {
            put("from", mix.from)
            put("to", mix.to)
            put("progress", mix.progress.toDouble())
            put("lengthMs", mix.lengthMs)
            put("splitMs", mix.splitMs)
            preview?.let {
                val ext = if (it.mime == "image/jpeg") "jpg" else "png"
                put("url", "${EmilySceneView.ORIGIN}/emily/mix-cover/${it.revision}.$ext")
            }
        }
    }

    private fun prepare(uri: String, ticket: Long) {
        pending = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val bitmap = loadStageArtwork(context, uri, 512) ?: return@launch
                val encoded = withContext(Dispatchers.Default) {
                    val useJpeg = !bitmap.hasAlpha()
                    val format = if (useJpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
                    val quality = if (useJpeg) 92 else 100
                    val mime = if (useJpeg) "image/jpeg" else "image/png"
                    ByteArrayOutputStream().use { buffer ->
                        if (bitmap.compress(format, quality, buffer)) buffer.toByteArray() to mime else null
                    }
                }
                if (ticket == revision && encoded != null) preview = Preview(ticket, encoded.first, encoded.second, bitmap)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A normal current-song cover request will still run on handoff.
            } catch (_: OutOfMemoryError) {
                if (ticket == revision) preview = null
            }
        }
    }
}
