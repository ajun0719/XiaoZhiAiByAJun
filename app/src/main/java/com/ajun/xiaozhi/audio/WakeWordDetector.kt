package com.ajun.xiaozhi.audio

import android.content.Context
import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineManager
import java.io.File

/**
 * 离线唤醒词（Picovoice Porcupine）。
 * 需要用户自己申请免费 AccessKey 才会启用；不填就完全不会加载。
 */
class WakeWordDetector(private val context: Context) {

    private var manager: PorcupineManager? = null

    var lastError: String? = null
        private set

    val isRunning: Boolean get() = manager != null

    fun start(
        accessKey: String,
        builtinKeyword: String,
        ppnPath: String,
        sensitivity: Float,
        onDetected: () -> Unit
    ): Boolean {
        stop()
        lastError = null
        if (accessKey.isBlank()) {
            lastError = "还没有填写 Picovoice AccessKey"
            return false
        }
        return try {
            val builder = PorcupineManager.Builder()
                .setAccessKey(accessKey.trim())
                .setSensitivity(sensitivity.coerceIn(0.1f, 0.95f))

            if (ppnPath.isNotBlank() && File(ppnPath).exists()) {
                builder.setKeywordPath(ppnPath)
            } else {
                builder.setKeyword(resolveKeyword(builtinKeyword))
            }

            manager = builder.build(context) { onDetected() }
            manager?.start()
            true
        } catch (t: Throwable) {
            lastError = friendly(t.message)
            stop()
            false
        }
    }

    fun stop() {
        manager?.let {
            runCatching { it.stop() }
            runCatching { it.delete() }
        }
        manager = null
    }

    private fun resolveKeyword(name: String): Porcupine.BuiltInKeyword {
        val normalized = name.trim().uppercase().replace(' ', '_').replace('-', '_')
        return runCatching { Porcupine.BuiltInKeyword.valueOf(normalized) }
            .getOrDefault(Porcupine.BuiltInKeyword.JARVIS)
    }

    private fun friendly(message: String?): String {
        val m = message.orEmpty()
        return when {
            m.contains("AccessKey", true) || m.contains("0000", true) -> "AccessKey 无效，请检查是否复制完整"
            m.contains("keyword", true) -> "唤醒词模型不可用，请检查文件"
            m.isBlank() -> "唤醒词初始化失败"
            else -> m
        }
    }

    companion object {
        /** Picovoice 内置的免费唤醒词，无需训练即可使用 */
        val BUILTIN_KEYWORDS = listOf(
            "JARVIS", "COMPUTER", "ALEXA", "HEY_GOOGLE", "OK_GOOGLE",
            "PICOVOICE", "PORCUPINE", "TERMINATOR", "BLUEBERRY",
            "BUMBLEBEE", "GRAPEFRUIT", "GRASSHOPPER", "AMERICANO"
        )
    }
}
