package com.ajun.xiaozhi.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量诊断日志。
 *
 * 只记录「连接 / 协议 / 鉴权」这类事件，**不记录音频内容、不记录对话正文**，
 * 因此可以安全地在设置页展示、复制给开发者排查问题。
 */
object DiagLog {

    private const val MAX_LINES = 200

    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text.asStateFlow()

    @Synchronized
    fun add(tag: String, message: String) {
        val line = "${fmt.format(Date())} [$tag] $message"
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        _text.value = lines.joinToString("\n")
    }

    @Synchronized
    fun dump(): String = if (lines.isEmpty()) "（暂无日志）" else lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        _text.value = ""
    }
}
