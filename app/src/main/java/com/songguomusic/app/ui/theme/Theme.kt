package com.songguomusic.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.motion.ProvideSongMotion

// ── 松果音乐品牌色：松树绿 / 松果棕 / 奶油米白（温暖和谐）──
val PineGreen = Color(0xFF4A7A57)          // 主色：松树绿
val PineconeBrown = Color(0xFFA9744F)      // 松果棕
val Terracotta = Color(0xFFC05B45)         // 陶土红棕（收藏心形等点缀）
val CreamBackground = Color(0xFFFAF6EE)    // 松果奶油底
val CreamSurface = Color(0xFFF3EDE0)       // 浅奶油面
val CreamSurfaceVariant = Color(0xFFEAE2CF) // 暖沙面
val WarmInk = Color(0xFF33291C)            // 暖棕黑（正文）
val WarmInkMuted = Color(0xFF6F6553)       // 暖灰棕（次要文字）

// 霓虹色保留给沉浸式播放页（暗色舞台的粒子光效）
val NeonCyan = Color(0xFF29D9E0)

// 播放页暖色暗底（沉浸式舞台，配合粒子光效）
val DeepBackground = Color(0xFF1D1711)

private val WarmLightColorScheme = lightColorScheme(
    primary = PineGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9E7DA),
    onPrimaryContainer = Color(0xFF1E3A26),
    secondary = PineconeBrown,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF3E1CF),
    onSecondaryContainer = Color(0xFF4A2E1A),
    tertiary = Terracotta,
    onTertiary = Color.White,
    background = CreamBackground,
    onBackground = WarmInk,
    surface = CreamSurface,
    onSurface = WarmInk,
    surfaceVariant = CreamSurfaceVariant,
    onSurfaceVariant = WarmInkMuted,
    outline = Color(0xFFD9CFB9),
)

@Composable
fun MineradioTheme(
    // 温暖浅色主题（播放页内部自带暗色舞台）
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = isSystemInDarkTheme(),
    animationSpeed: Float = 1f,
    customFontColorArgb: Long? = null,
    content: @Composable () -> Unit,
) {
    ProvideSongMotion(animationSpeed = animationSpeed) {
        CompositionLocalProvider(LocalSongTextColor provides songFontColorFromArgb(customFontColorArgb)) {
        GlassMaterialTheme(
            colorScheme = WarmLightColorScheme,
            content = content,
        )
        }
    }
}

/** Text only: image, icon, material, border and semantic accent colors keep their own policy. */
internal val LocalSongTextColor = staticCompositionLocalOf { Color.Unspecified }

/** Invalid persisted values must not create transparent text or change the automatic baseline. */
internal fun songFontColorFromArgb(argb: Long?): Color =
    if (argb != null && argb in 0xFF000000L..0xFFFFFFFFL) Color(argb) else Color.Unspecified

/** Matches Material3 1.3.0 Text's explicit color, style, then content-color precedence. */
internal fun resolveSongTextBaseColor(color: Color, styleColor: Color, contentColor: Color): Color = when {
    color.isSpecified -> color
    styleColor.isSpecified -> styleColor
    else -> contentColor
}

/** Preserve each label's own primary/secondary/disabled alpha; Auto is an identity operation. */
internal fun resolveSongTextColor(original: Color, custom: Color): Color =
    if (!custom.isSpecified) original
    else custom.copy(alpha = if (original.isSpecified) original.alpha else 1f)

/** For app-owned input text styles and other text-only drawing seams. */
@Composable
internal fun songTextColor(original: Color): Color {
    val custom = LocalSongTextColor.current
    if (!custom.isSpecified) return original
    return resolveSongTextColor(
        if (original.isSpecified) original else LocalContentColor.current,
        custom,
    )
}

/** Native Material3 1.3.0 parameters; Auto forwards every original argument unchanged. */
@Composable
internal fun SongText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    style: TextStyle = LocalTextStyle.current,
) {
    val custom = LocalSongTextColor.current
    val textColor = if (custom.isSpecified) resolveSongTextColor(
        resolveSongTextBaseColor(color, style.color, LocalContentColor.current), custom,
    ) else color
    MaterialText(
        text = text, modifier = modifier, color = textColor, fontSize = fontSize,
        fontStyle = fontStyle, fontWeight = fontWeight, fontFamily = fontFamily,
        letterSpacing = letterSpacing, textDecoration = textDecoration, textAlign = textAlign,
        lineHeight = lineHeight, overflow = overflow, softWrap = softWrap,
        maxLines = maxLines, minLines = minLines, onTextLayout = onTextLayout, style = style,
    )
}

@Composable
internal fun SongText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    inlineContent: Map<String, InlineTextContent> = mapOf(),
    onTextLayout: (TextLayoutResult) -> Unit = {},
    style: TextStyle = LocalTextStyle.current,
) {
    val custom = LocalSongTextColor.current
    val textColor = if (custom.isSpecified) resolveSongTextColor(
        resolveSongTextBaseColor(color, style.color, LocalContentColor.current), custom,
    ) else color
    MaterialText(
        text = text, modifier = modifier, color = textColor, fontSize = fontSize,
        fontStyle = fontStyle, fontWeight = fontWeight, fontFamily = fontFamily,
        letterSpacing = letterSpacing, textDecoration = textDecoration, textAlign = textAlign,
        lineHeight = lineHeight, overflow = overflow, softWrap = softWrap,
        maxLines = maxLines, minLines = minLines, inlineContent = inlineContent,
        onTextLayout = onTextLayout, style = style,
    )
}
