package com.songguomusic.app.ui.screens.home

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.songguomusic.app.R
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.util.withReadOnlyArtworkBitmap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val photoShape = RoundedCornerShape(4.dp)
private val stock = Brush.linearGradient(listOf(Color(0xFFFFFDF7), Color(0xFFFCF9F1), Color(0xFFF5F0E6)))
private val paperKeyInk = Color(0xFF253C38)
private val fibreTile by lazy {
    val noise = Random(47)
    Bitmap.createBitmap(IntArray(64 * 64) { (noise.nextInt(18) shl 24) or 0x00847257 },
        64, 64, Bitmap.Config.ARGB_8888)
}

private fun Modifier.embossedPaperKey(sweep: State<Float>?) = drawWithCache {
    val r = size.minDimension * .5f
    if (r <= 1f) return@drawWithCache onDrawBehind { }
    val contact = Offset(r * 1.035f, r * 1.075f)
    val shadow = Brush.radialGradient(
        .78f to Color(0x494B3824), .86f to Color(0x2B4B3824), 1f to Color(0x004B3824),
        center = contact, radius = r * 1.2f,
    )
    val edge = Brush.linearGradient(listOf(Color.White, Color(0xFFE2D8CC), Color(0xFFBCAB94)))
    val face = Brush.linearGradient(
        .04f to Color(0xFFFFFEFA), .46f to Color(0xECF6F4F0),
        .83f to Color(0xE4E7DCCD), 1f to Color(0xFFFFF8E9),
    )
    val reflection = Brush.radialGradient(
        listOf(Color(0xB3FFFFFF), Color.Transparent), center = Offset(.62f * r, .39f * r), radius = .92f * r,
    )
    val hairline = maxOf(1f, r * .022f)
    val stroke = Stroke(hairline)
    onDrawBehind {
        drawCircle(shadow, radius = r * 1.2f, center = contact)
        drawCircle(edge, radius = r)
        drawCircle(face, radius = r - hairline)
        drawCircle(reflection, radius = r - hairline)
        drawCircle(Color(0x77FFFFFF), radius = r - 1.5f * hairline, style = stroke)
        if (sweep != null) {
            val phase = sweep.value
            drawArc(Color(0xFFFFF9DE), -175f + phase * 265f, 52f, false,
                alpha = 4f * phase * (1f - phase), style = stroke)
        }
    }
}

private data class PaperBounce(val x: Float, val y: Float, val radius: Float, val tint: Color)

/** Use the same centre crop as ArtworkImage. A patch averages out fine lettering on the cover. */
private fun paperBounces(bitmap: Bitmap): List<PaperBounce> {
    val side = minOf(bitmap.width, bitmap.height)
    val left = (bitmap.width - side) / 2
    val top = (bitmap.height - side) / 2
    fun edge(x: Float, y: Float, radius: Float): PaperBounce {
        var red = 0f
        var green = 0f
        var blue = 0f
        var weight = 0f
        for (i in 0..5) for (j in 0..5) {
            val u = x * .86f + (i + .5f) * (.14f / 6f)
            val v = y * .86f + (j + .5f) * (.14f / 6f)
            val color = Color(bitmap.getPixel(left + (side * u).toInt(), top + (side * v).toInt()))
            weight += color.alpha
            red += color.red * color.alpha
            green += color.green * color.alpha
            blue += color.blue * color.alpha
        }
        // Dilute the reflected colour into white stock. Transparent patches cast no light.
        fun light(c: Float) = .51f + .49f * c / weight.coerceAtLeast(1f)
        val tint = Color(light(red), light(green), light(blue), .48f * weight / 36f)
        return PaperBounce(10f + 280f * x, 10f + 280f * y, radius, tint)
    }
    return listOf(
        edge(.23f, 0f, 113f), edge(.77f, 0f, 113f),
        edge(0f, .5f, 157f), edge(1f, .5f, 157f),
        edge(.23f, 1f, 130f), edge(.77f, 1f, 130f),
    )
}

/** The host positions the real neighbouring sheets. Only the front print carries controls. */
@Composable
internal fun DailyPhotoFallback(
    song: Song, index: Int, focused: Boolean, playing: Boolean, connecting: Boolean,
    favorite: Boolean, favoriteAmount: Float, foilTilt: Float,
    playEnabled: Boolean, onPlay: () -> Unit, onSelect: () -> Unit, modifier: Modifier = Modifier,
    settled: Boolean = true,
) {
    val vip = song.requiresVipBadge()
    val unavailable = song.dailyUnavailableReason()
    val motion = LocalSongMotion.current
    val keyMotion = focused && motion.animationsEnabled && motion.spatialMotionEnabled &&
        LocalDecorativeMotionAllowed.current && LocalWindowInfo.current.isWindowFocused &&
        LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val idleGlint = if (favorite && settled && keyMotion) {
        rememberInfiniteTransition(label = "dailyPhotoRim").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(motion.durationMillis(9000), easing = LinearEasing)),
            label = "dailyPhotoRimGlint",
        )
    } else null
    val context = LocalContext.current.applicationContext
    val uri = song.albumArtUri
    val ready = remember(uri) { mutableStateOf(false) }
    val bounces = remember(uri) { mutableStateOf<List<PaperBounce>?>(null) }
    // Reuse the shelf background's 192px request only after the real cover is displayed.
    if (uri != null && ready.value && favoriteAmount < 1f) {
        LaunchedEffect(uri) {
            if (bounces.value != null) return@LaunchedEffect
            bounces.value = try {
                withContext(Dispatchers.Default) {
                    withReadOnlyArtworkBitmap(context, uri, block = ::paperBounces)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(modifier.shadow(if (focused) 14.dp else 5.dp, photoShape, clip = false)
        .clip(photoShape).background(stock).border(.5.dp, Color(0x3376613A), photoShape)
        .clickable(role = Role.Button, onClick = onSelect)
        .semantics {
            contentDescription = buildString {
                append("第${index + 1}首，${song.title}，${song.displayArtist}")
                append("，${song.sourceDisplayName}")
                if (favorite) append("，已收藏")
                if (vip) append("，VIP")
                if (unavailable != null) append("，$unavailable")
            }
        }
        .drawWithCache {
            val grain = Paint().apply {
                shader = BitmapShader(fibreTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
            val unit = size.width / 300f
            val reflections = if (favoriteAmount < 1f && unit > 0f) bounces.value?.map { light ->
                Brush.radialGradient(
                    0f to light.tint, .48f to light.tint.copy(alpha = light.tint.alpha * .39f),
                    1f to light.tint.copy(alpha = 0f),
                    center = Offset(light.x, light.y) * unit, radius = light.radius * unit,
                )
            } else null
            val sweep = dailyCdRackSmoothStep(abs(foilTilt) / .26f)
            // Project a repeating optical gradient across the sheet, including the photograph.
            val coatings = if (favoriteAmount > 0f) {
                val slope = .36f + .085f * foilTilt.coerceIn(-1f, 1f)
                val axis = Offset(1f, slope) * (size.width / (1f + slope * slope))
                val start = Offset(size.width * .5f, size.height * .5f) - axis * (.56f + foilTilt)
                val stockFilm = Brush.linearGradient(
                    0f to Color(0xFFEDDFC9), .19f to Color(0xFFB6C6E7), .36f to Color(0xFF9BE9E5),
                    .45f to Color(0xFFCBEBFF), .49f to Color(0xFFFFFDF2), .57f to Color(0xFFCEB7FA),
                    .68f to Color(0xFFFFD2D7), .82f to Color(0xFFFFE0A4), 1f to Color(0xFFEDDFC9),
                    start = start, end = start + axis * 1.17f,
                    tileMode = androidx.compose.ui.graphics.TileMode.Repeated,
                )
                stockFilm to Brush.linearGradient(
                    0f to Color(0x00FFEABE), .21f to Color(0x0AFBDAB4), .36f to Color(0x3880EAD9),
                    .45f to Color(0x25BEEAFF), .49f to Color(0x4BFFFDF2), .53f to Color(0x20DAE0FF),
                    .57f to Color(0x3AA996FF), .68f to Color(0x20FFC7CC), .82f to Color(0x18FFDB8F),
                    1f to Color(0x00FFEABE), start = start, end = start + axis * 1.17f,
                    tileMode = androidx.compose.ui.graphics.TileMode.Repeated,
                )
            } else null
            val rim = if (coatings != null) Brush.linearGradient(listOf(
                Color(0xFF95683D), Color(0xFFFFF2CB), Color(0xFF9F8573),
                Color(0xFFFFFAEA), Color(0xFFBA8264),
            )) else null
            onDrawWithContent {
                // Only the foil and paper reflect the moving light. Keep the photograph clear.
                val glint = idleGlint?.let {
                    val x = (-154f + 605f * it.value) * unit
                    Brush.linearGradient(
                        0f to Color(0x00AFEEFF), .34f to Color(0x54C2F6FF),
                        .5f to Color(0xDBFFFFF5), .67f to Color(0x57FFE3B0), 1f to Color(0x00FFE3B0),
                        start = Offset(x - 60f * unit, 186f * unit),
                        end = Offset(x + 60f * unit, 214f * unit),
                    )
                }
                if (coatings != null) drawRect(coatings.first, alpha = .87f * favoriteAmount)
                if (reflections != null || glint != null) {
                    val canvas = drawContext.canvas.nativeCanvas
                    canvas.save()
                    canvas.clipOutRect(10f * unit, 10f * unit, 290f * unit, 290f * unit)
                    reflections?.forEach { drawRect(it, alpha = 1f - favoriteAmount) }
                    if (glint != null) drawRect(glint, alpha = .24f * favoriteAmount)
                    canvas.restore()
                }
                drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, grain)
                drawContent()
                if (coatings != null) {
                    val side = 280f * unit
                    val origin = 10f * unit
                    if (sweep > 0f) drawRect(coatings.second, Offset(origin, origin),
                        Size(side, side), alpha = favoriteAmount * sweep)
                    // Taper the stationary reflection over only the outer 4% of the print.
                    if (sweep < 1f) {
                        val band = .04f * side / 6f
                        for (i in 0 until 6) {
                            val inset = (i + .5f) * band
                            val width = side - 2f * inset
                            val fade = 1f - dailyCdRackSmoothStep((i + .5f) / 6f)
                            drawRect(coatings.second, Offset(origin + inset, origin + inset),
                                Size(width, width), alpha = .32f * fade * favoriteAmount * (1f - sweep),
                                style = Stroke(band))
                        }
                    }
                }
                if (rim != null) for (inset in listOf(2f, 6f)) {
                    val pad = unit * inset
                    val bounds = Size(size.width - 2 * pad, size.height - 2 * pad)
                    val radius = androidx.compose.ui.geometry.CornerRadius(2.2f * unit)
                    val stroke = Stroke(unit * if (inset == 2f) 1.6f else .65f)
                    drawRoundRect(rim, Offset(pad, pad), bounds, radius,
                        alpha = .92f * favoriteAmount, style = stroke)
                    if (glint != null) drawRoundRect(glint, Offset(pad, pad), bounds, radius,
                        alpha = .83f * favoriteAmount, style = stroke)
                }
                if (!focused) drawRect(Color(0x2117110A))
            }
        }) {
        // Centering a 280 × 380 interior on a 300 × 400 sheet gives a 10-unit top and side inset.
        Box(Modifier.align(Alignment.Center).fillMaxWidth(14f / 15f).fillMaxHeight(.95f)) {
            ArtworkImage(song.albumArtUri, Modifier.fillMaxWidth().aspectRatio(1f)
                .border(.45.dp, Color(0x3290724B), RoundedCornerShape(1.dp)),
                cornerRadius = 1.dp, fallbackSeed = song.albumId, onLoadSuccess = { ready.value = true })
        }
        if (focused) {
            val animate = settled && keyMotion
            val sweep = if (animate && playing && !connecting) {
                val phase = remember(song.stableKey) { Animatable(0f) }
                LaunchedEffect(phase, motion) {
                    delay(motion.delayMillis(650).toLong())
                    while (isActive) {
                        phase.animateTo(1f, tween(motion.durationMillis(2200), easing = LinearEasing))
                        phase.snapTo(0f)
                        delay(motion.delayMillis(3800).toLong())
                    }
                }
                phase.asState()
            } else null
            val resources = LocalResources.current
            val mark = remember(resources) {
                ImageBitmap.imageResource(resources, R.drawable.song_widget_pinecone_mark).asAndroidBitmap().extractAlpha()
            }
            val source = DailyPhotoSourceMark.forSong(song)
            val sourceMark = remember(resources, source) { source.bitmap(resources) }
            val canScroll = motion.animationsEnabled && motion.spatialMotionEnabled
            val title = remember(song.title, canScroll) { layoutPhotoTitle(song.title, canScroll) }
            Box(Modifier.matchParentSize().imprint(song, index, mark, sourceMark, vip, unavailable != null, playing, title, sweep, favoriteAmount))
            title.tail?.let { tail ->
                key(song.stableKey, song.title) {
                    PhotoTitleTail(title, tail, settled, Modifier.matchParentSize())
                }
            }
            // Keep the original hit area centred at (86%, 89.25%) around the smaller relief.
            BoxWithConstraints(Modifier.align(Alignment.BottomEnd).fillMaxWidth(.28f).fillMaxHeight(.215f),
                contentAlignment = Alignment.Center) {
                val hitDiameter = maxOf(56.dp, maxWidth * (.167f / .28f) * 1.14f)
                val diameter = maxWidth * (43f / 84f)
                Box(Modifier.requiredSize(hitDiameter).clip(CircleShape)
                    .testTag("daily_shelf_play")
                    .clickable(enabled = playEnabled && !connecting, role = Role.Button, onClick = onPlay)
                    .semantics {
                        contentDescription = if (playing) "暂停" else "播放这首"
                        stateDescription = when {
                            connecting -> "正在连接"
                            playing -> "播放中"
                            else -> "播放这首"
                        }
                    }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(diameter).embossedPaperKey(sweep), contentAlignment = Alignment.Center) {
                        // Keep the same glyph instance alive during connection and lift.
                        val pending = connecting && !playing
                        val waitTarget = if (pending) 1f else 0f
                        val wait = if (keyMotion) animateFloatAsState(
                            waitTarget, motion.optical(155, if (pending) 105 else 0), label = "dailyPhotoWait",
                        ) else null
                        if (wait != null && remember(wait) { derivedStateOf { wait.value > 0f } }.value) {
                            CircularProgressIndicator(
                                modifier = Modifier.fillMaxSize(.73f).graphicsLayer { alpha = wait.value * .86f },
                                color = paperKeyInk, strokeWidth = 1.dp,
                            )
                        } else if (!keyMotion && pending) {
                            Canvas(Modifier.fillMaxSize(.73f)) {
                                drawArc(paperKeyInk, -90f, 270f, false, style = Stroke(1.dp.toPx()))
                            }
                        }
                        key(if (keyMotion) null else playing) {
                            // SoftLiquidIcon blends the glyphs. Ease their existing optical sizes in the same slot.
                            val pauseScale = .38f / .44f
                            val target = if (playing) pauseScale else 1f
                            val scale = if (keyMotion) animateFloatAsState(
                                target, motion.spatialSpring(stiffness = 256f, visibilityThreshold = .0002f),
                                label = "dailyPhotoGlyphScale",
                            ) else null
                            SoftLiquidIcon(if (playing) SoftLiquidGlyph.PAUSE else SoftLiquidGlyph.PLAY,
                                tint = paperKeyInk, modifier = Modifier.fillMaxSize(.50f).graphicsLayer {
                                    alpha = 1f - .35f * (wait?.value ?: waitTarget)
                                    scaleX = scale?.value ?: target
                                    scaleY = scaleX
                                    // The play triangle's optical centre sits further left than the two bars.
                                    translationX = size.width * (.008f + (scaleX - pauseScale) * .5f)
                                    translationY = size.height * .015f
                                })
                        }
                    }
                }
            }
        }
    }
}

private data class PhotoTitle(val lines: StaticLayout, val tail: StaticLayout? = null) {
    val top = 355f - (lines.height + 21f) / 2f
}

private fun layoutPhotoTitle(text: String, canScroll: Boolean): PhotoTitle {
    val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = 0xFF1C2624.toInt()
        typeface = Typeface.SERIF
        letterSpacing = -.018f
        textSize = 25.3f
        textSize = (textSize * 206f / measureText(text).coerceAtLeast(1f)).coerceIn(20f, 25.3f)
    }
    while (true) {
        val lines = StaticLayout.Builder.obtain(text, 0, text.length, ink, 208)
            .setIncludePad(false).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
            .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build()
        val last = lines.lineCount - 1
        if (lines.getEllipsisCount(last) == 0 && lines.getLineEnd(last) == text.length) return PhotoTitle(lines)
        if (ink.textSize <= 17f) {
            if (!canScroll) {
                val flat = text.replace('\n', ' ').replace('\r', ' ')
                ink.textSize = 14f
                while (true) {
                    val block = StaticLayout.Builder.obtain(flat, 0, flat.length, ink, 208)
                        .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build()
                    if (block.height <= 52 || ink.textScaleX <= .05f) return PhotoTitle(block)
                    if (ink.textSize > 10f) ink.textSize -= 1f else ink.textScaleX *= .85f
                }
            }
            // Keep the first line still. Start at the actual break to preserve complete glyph clusters.
            val rest = text.substring(lines.getLineStart(last)).replace('\n', ' ').replace('\r', ' ')
            val width = ceil(Layout.getDesiredWidth(rest, ink)).toInt() + 2
            val tail = StaticLayout.Builder.obtain(rest, 0, rest.length, ink, width)
                .setIncludePad(false).build()
            return PhotoTitle(lines, tail)
        }
        ink.textSize = (ink.textSize - 1f).coerceIn(17f, 19f)
    }
}

@Composable
private fun PhotoTitleTail(title: PhotoTitle, tail: StaticLayout, settled: Boolean, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val unit = maxWidth / 300f
        val baseline = title.top + title.lines.getLineBaseline(title.lines.lineCount - 1)
        // The viewport wraps the marquee, which measures its inner width without a horizontal cap.
        Canvas(Modifier.align(AbsoluteAlignment.TopLeft)
            .absoluteOffset(unit * 17f, unit * (baseline - tail.getLineBaseline(0)))
            .size(unit * 208f, unit * tail.height).clipToBounds()
            .songMetadataMarquee(enabled = settled)
            .width(unit * tail.width)) {
            val canvas = drawContext.canvas.nativeCanvas
            val saved = canvas.save()
            val scale = unit.toPx()
            canvas.scale(scale, scale)
            tail.draw(canvas)
            canvas.restoreToCount(saved)
        }
    }
}

private fun Modifier.imprint(
    song: Song, index: Int, mark: Bitmap, sourceMark: Bitmap, vip: Boolean, locked: Boolean,
    playing: Boolean, title: PhotoTitle, sweep: State<Float>?, favoriteAmount: Float,
) = drawWithCache {
    fun ink(px: Float, argb: Int, face: Typeface = Typeface.SANS_SERIF) =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = px
            color = argb
            typeface = face
        }
    val gold = 0xFF88653D.toInt()
    val stamp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = LinearGradient(17f, 301f, 32f, 313f,
            intArrayOf(0xFF754923.toInt(), 0xFFE3BD76.toInt(), 0xFF744521.toInt()), null, Shader.TileMode.CLAMP)
    }
    val bounds = RectF(18.1f, 300f, 30.9f, 315f)
    val brand = ink(8.7f, gold, Typeface.DEFAULT_BOLD).apply { letterSpacing = .235f }
    val number = ink(10f, gold, Typeface.SERIF).apply { letterSpacing = .1f }
    val label = "No " + (index + 1).toString().padStart(2, '0')
    val labelX = 282f - number.measureText(label)
    val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = .65f
        shader = LinearGradient(83f, 0f, labelX - 10f, 0f,
            intArrayOf(0x5C805520, if (playing) 0xFFEFC571.toInt() else 0x71BF9457, 0x53785126),
            null, Shader.TileMode.CLAMP)
    }
    val glint = if (sweep == null) null else Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = rule.strokeWidth
        shader = LinearGradient(-24f, 0f, 24f, 0f,
            intArrayOf(0x00FFF4CA, 0xC4FFF9DB.toInt(), 0x00FFF4CA), null, Shader.TileMode.CLAMP)
    }
    val lines = title.lines
    val credit = ink(13f, 0xFF70716B.toInt())
    val seconds = song.durationMs / 1000L
    val time = if (seconds > 0) "  ·  ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else ""
    val badge = ink(8f, 0xFF9B683F.toInt(), Typeface.DEFAULT_BOLD)
    val outline = ink(8f, 0x66AA8056).apply {
        style = Paint.Style.STROKE
        strokeWidth = .7f
    }
    val tags = listOfNotNull("VIP".takeIf { vip }, "不可播".takeIf { locked })
    val sourceWidth = 15f
    val gap = 6f
    val available = tags.fold(208f - credit.measureText(time) - sourceWidth - gap) { width, tag ->
        width - badge.measureText(tag) - 7f - gap
    }
    val byline = TextUtils.ellipsize(song.displayArtist, credit, available, TextUtils.TruncateAt.END).toString() + time
    val top = title.top
    val base = top + lines.height + 17f
    val sourceLeft = 17f + credit.measureText(byline) + gap
    val sourceBounds = RectF(sourceLeft, base - 12.5f, sourceLeft + sourceWidth, base + 2.5f)
    val sourcePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val sparkle = if (favoriteAmount > 0f) android.graphics.Path().apply {
        moveTo(158f, 301f)
        quadTo(158.6f, 306.9f, 163f, 307.5f)
        quadTo(158.6f, 308.1f, 158f, 314f)
        quadTo(157.4f, 308.1f, 153f, 307.5f)
        quadTo(157.4f, 306.9f, 158f, 301f)
        close()
        for (x in listOf(149f, 167f)) {
            moveTo(x, 305.6f)
            lineTo(x + 1.45f, 307.5f)
            lineTo(x, 309.4f)
            lineTo(x - 1.45f, 307.5f)
            close()
        }
    } else null
    val goldInk = if (sparkle != null) Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(156f, 302f, 159f, 314f, intArrayOf(0xFF87411C.toInt(),
            0xFFE8AA54.toInt(), 0xFF954227.toInt()), null, Shader.TileMode.CLAMP)
        alpha = (255f * favoriteAmount).toInt()
    } else null
    onDrawBehind {
        val canvas = drawContext.canvas.nativeCanvas
        val saved = canvas.save()
        canvas.scale(size.width / 300f, size.height / 400f)
        canvas.drawBitmap(mark, null, bounds, stamp)
        canvas.drawText("SONG", 39f, 310.5f, brand)
        if (sparkle != null && goldInk != null) {
            canvas.drawPath(sparkle, goldInk)
            canvas.save()
            canvas.clipOutRect(158f - 13f * favoriteAmount, 300f, 158f + 13f * favoriteAmount, 316f)
        }
        canvas.drawLine(83f, 307.5f, labelX - 10f, 307.5f, rule)
        if (glint != null && sweep != null) {
            val start = 83f - 24f
            val end = labelX - 10f + 24f
            val layer = canvas.save()
            canvas.clipRect(83f, 306f, labelX - 10f, 309f)
            canvas.translate(start + (end - start) * sweep.value, 0f)
            canvas.drawLine(-24f, 307.5f, 24f, 307.5f, glint)
            canvas.restoreToCount(layer)
        }
        if (sparkle != null && goldInk != null) canvas.restore()
        canvas.drawText(label, labelX, 311f, number)
        canvas.drawText(byline, 17f, base, credit)
        canvas.drawBitmap(sourceMark, null, sourceBounds, sourcePaint)
        var x = sourceBounds.right
        for (tag in tags) {
            val width = badge.measureText(tag) + 7f
            x += gap
            canvas.drawRoundRect(x, base - 11f, x + width, base + 1f, 3f, 3f, outline)
            canvas.drawText(tag, x + 3.5f, base - 2f, badge)
            x += width
        }
        canvas.translate(17f, top)
        if (title.tail != null) canvas.clipRect(0f, 0f, 208f, lines.getLineTop(lines.lineCount - 1).toFloat())
        lines.draw(canvas)
        canvas.restoreToCount(saved)
    }
}
