package com.ajun.xiaozhi.data

/**
 * 服务端下发的 21 种情绪（和官方固件 Lang::Emotions 表一一对应）。
 *
 * 控制台「主题配置 → 表情集合」里给这 21 个名字各配一张图；
 * 服务端每次回答都会用 `{"type":"llm","emotion":"happy","text":"🙂"}` 告诉我们当前情绪。
 * App 没有导入主题包时，就用这里的内置表情兜底。
 */
object Emotion {

    private val builtIn = linkedMapOf(
        "neutral" to "😶",
        "happy" to "🙂",
        "laughing" to "😆",
        "funny" to "😂",
        "sad" to "😔",
        "angry" to "😠",
        "crying" to "😭",
        "loving" to "😍",
        "embarrassed" to "😳",
        "surprised" to "😯",
        "shocked" to "😱",
        "thinking" to "🤔",
        "winking" to "😉",
        "cool" to "😎",
        "relaxed" to "😌",
        "delicious" to "🤤",
        "kissy" to "😘",
        "confident" to "😏",
        "sleepy" to "😴",
        "silly" to "😜",
        "confused" to "🙄"
    )

    val names: List<String> = builtIn.keys.toList()

    /**
     * 取一个可以直接显示的字符。
     * 服务端通常会一起下发表情字符（text），能直接用就用它；否则按名字查内置表。
     */
    fun emoji(name: String, fromServer: String = ""): String {
        if (fromServer.isNotBlank() && fromServer.length <= 4) return fromServer
        builtIn[name.lowercase()]?.let { return it }
        return fromServer.ifBlank { "🙂" }
    }
}
