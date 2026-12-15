package com.songguomusic.app.player

import androidx.media3.common.PlaybackException
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.PlaybackFailureKind
import com.songguomusic.app.data.remote.RemoteMusicRepository.PlaybackResolution

/** Only a failed recording is skippable. A lost session, quota or network affects the whole queue. */
internal enum class QueueFailure { RETRY, SKIP_TRACK, STOP }

private val sessionErrors = listOf(
    "登录", "登陆", "扫码", "验证", "授权已过期", "会话失效", "身份失效", "账号或播放设置正在变化",
    "账户异常", "账号异常", "账号已切换", "账号已变更", "频率受限", "太频繁", "限流", "操作频繁",
    "频繁请求", "请求过于频繁", "次数已达", "429", "401", "403", "已停用", "不符", "来源不一致",
    "需要另行适配", "插件未启用", "未安装插件", "请先授权", "请授权", "未授权访问", "需要授权",
)
private val transientErrors = listOf(
    "网络", "超时", "请求失败", "连接中断", "服务异常", "服务器繁忙", "服务暂时不可用",
    "timeout", "connection reset", "502", "503", "504",
)
private val unavailableTrackErrors = listOf(
    "会员", "绿钻", "VIP", "版权", "下架", "试听", "无权", "地区限制", "已删除", "付费", "需购买",
    "播放权益", "没有权限", "不可播放", "无法播放", "暂不支持播放", "不支持匿名播放", "不提供播放",
    "暂未提供", "暂未向", "未提供", "没有可用音源", "没有可用的播放地址", "未返回播放地址",
    "插件未返回", "缺少有效", "缺少歌曲标识", "缺少歌曲编号", "资源不存在", "歌曲不存在",
    "曲目不存在", "已失效的歌曲", "音频格式不支持", "不支持该音频", "无法解码",
)

/** Typed provider outcomes win. Metadata alone proves neither denial nor a network failure. */
internal fun PlaybackResolution.queueFailure(source: MusicSource): QueueFailure {
    if (song != null || externalStarted || source == MusicSource.LOCAL || source == MusicSource.SPOTIFY) {
        return QueueFailure.STOP
    }
    when (failureKind) {
        PlaybackFailureKind.TRANSIENT -> return QueueFailure.RETRY
        PlaybackFailureKind.SESSION, PlaybackFailureKind.RATE_LIMIT -> return QueueFailure.STOP
        PlaybackFailureKind.TRACK_UNAVAILABLE -> return QueueFailure.SKIP_TRACK
        null -> Unit
    }
    val text = message.orEmpty()
    if (sessionErrors.any { it in text }) return QueueFailure.STOP
    if (vipRequired) return QueueFailure.SKIP_TRACK
    if (transientErrors.any { text.contains(it, ignoreCase = true) }) return QueueFailure.RETRY
    if (unavailableTrackErrors.any { text.contains(it, ignoreCase = true) } ||
        (source == MusicSource.NETEASE && text.startsWith("网易云") && text.endsWith("当前不可用"))
    ) return QueueFailure.SKIP_TRACK
    return QueueFailure.RETRY
}

internal fun shouldRetryOnlinePlaybackResolution(resolution: PlaybackResolution, source: MusicSource) =
    resolution.queueFailure(source) == QueueFailure.RETRY

/** Consider only track-specific errors after the normal URI/stream and decoder recovery attempts. */
internal fun skippableMediaFailure(errorCode: Int, httpStatus: Int? = null): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> httpStatus in setOf(404, 410, 451)
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FAILED -> true
    else -> false
}
