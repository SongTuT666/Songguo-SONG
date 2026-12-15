package com.songguomusic.app.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Main-thread snapshots for the last few transitions, including the one that just
 * ended. Never store account details, song names, URIs, exceptions or audio. */
internal object MixDiagnostics {
    private val recent = ArrayDeque<MixReport>()
    private val view = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = view.asStateFlow()

    fun update(report: MixReport) {
        if (report !in recent) {
            recent.addFirst(report)
            if (recent.size > 3) recent.removeLast()
        }
        view.value = recent.flatMapIndexed { index, row ->
            val heading = when (index) {
                0 -> "最近一次"
                1 -> "\n上一次"
                else -> "\n再上一次"
            }
            listOf("$heading · 前曲 ${row.durationMs / 1000} 秒", row.status, row.analysis, row.enhancement, row.receipt)
                .filter { it.isNotBlank() }
        }
    }
}

internal class MixReport(val durationMs: Long) {
    var status = ""
    var analysis = ""
    var enhancement = ""
    var receipt = ""
    fun publish() = MixDiagnostics.update(this)
}

internal fun MixKind.displayName(): String = when (this) {
    MixKind.SMART -> "智能混音"
    MixKind.ADAPTIVE -> "自适应混音"
    MixKind.AI, MixKind.AI_CLASSIC, MixKind.AI_ARRANGED -> "AI 混音"
}

internal fun preparationReason(reason: String): String = when (reason) {
    "network" -> "在线音频读取失败"
    "resolution" -> "未取得可用播放地址"
    "timeout" -> "音频准备超时"
    "memory_limit", "headroom", "allocation" -> "应用堆余量不足"
    "live" -> "当前音频仅支持实时分析"
    "ineligible" -> "下一首暂不支持完整分析"
    "stale" -> "播放条件变化"
    "late" -> "已超过安全替换点"
    "silent" -> "没有可用的过渡片段"
    "read" -> "增强音频片段读取失败"
    "span" -> "没有可用的分轨区间"
    "invalid" -> "分轨结果未通过校验"
    "worker" -> "分轨服务中断"
    "resource" -> "系统暂时限制推理"
    else -> if (reason.startsWith("review")) "成品复评保留标准智能" else "未完成音频分析"
}
