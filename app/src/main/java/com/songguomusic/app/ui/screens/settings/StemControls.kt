package com.songguomusic.app.ui.screens.settings

import com.songguomusic.app.ai.StemModel
import com.songguomusic.app.ai.StemResources

internal enum class StemAction(val description: String) {
    DOWNLOAD("下载并开启增强"),
    RESUME("继续下载并开启增强"),
    RETRY("重试下载并开启增强"),
    IMPORT("导入 .sgai 离线包并开启增强"),
    PAUSE("暂停处理"),
    CHECKING("正在校验资源"),
    REMOVE("删除 AI 资源"),
    DISCARD("清除下载"),
    CONFIRM("确认删除"),
    CANCEL("取消删除"),
}

// The rightmost slot stays anchored during expansion. A second tap on the
// installed model's trash button lands on cancel, never on confirm.
internal data class StemControls(
    val primary: StemAction,
    val secondary: StemAction? = null,
    val extra: StemAction? = null,
    val detail: String = "",
)

internal fun StemResources.State.controls(confirm: Boolean, pickerFailed: Boolean): StemControls {
    val resumable = partial > 0L
    val readyDetail = modelLabel.ifEmpty { StemModel.installedSize }
    val downloadTotal = StemModel.SCNET_CKPT_BYTES
    return when {
        busy -> StemControls(
            if (cancellable) StemAction.PAUSE else StemAction.CHECKING,
            detail = label.removePrefix("正在") + if (percent >= 0) " · $percent%" else "",
        )
        confirm && (ready || resumable || error) -> StemControls(
            StemAction.CANCEL, StemAction.CONFIRM, detail = if (ready) readyDetail else "",
        )
        ready -> StemControls(StemAction.REMOVE, detail = readyDetail)
        else -> StemControls(
            primary = when {
                resumable -> StemAction.RESUME
                error -> StemAction.RETRY
                else -> StemAction.DOWNLOAD
            },
            secondary = StemAction.IMPORT,
            extra = if (resumable || error) StemAction.DISCARD else null,
            detail = when {
                pickerFailed -> "无法打开文件选择器"
                error -> label
                resumable -> "已暂停 · ${(partial.coerceAtMost(downloadTotal) * 100 / downloadTotal)}%"
                else -> "约 42 MB"
            },
        )
    }
}
