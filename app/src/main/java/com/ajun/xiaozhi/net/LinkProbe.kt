package com.ajun.xiaozhi.net

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * 语音链路自检：真的建一次连接并完成 hello 握手，不录音、不发音频。
 *
 * 把"连不上"拆成三种可区分的情况：
 *  1. 根本没连上（DNS / TLS / 网络 / 鉴权）
 *  2. 连上了但被服务端关闭 → 服务端不认这台设备
 *  3. 正常收到 hello → 链路没问题，问题在别处（权限、音频、TTS）
 */
object LinkProbe {

    data class Result(
        val transport: String,
        val opened: Boolean = false,
        val helloReceived: Boolean = false,
        val closeCode: Int? = null,
        val closeReason: String? = null,
        val elapsedMs: Long = 0,
        val failure: String? = null
    ) {
        /** 给人看的一句话结论 */
        fun describe(): String = when {
            helloReceived -> "✅ $transport 链路正常（握手 ${elapsedMs}ms）"
            failure != null -> "❌ 建连失败：$failure"
            opened && closeCode != null ->
                "⚠️ 连上了但被服务端关闭：code=$closeCode" +
                    (closeReason?.takeIf { it.isNotBlank() }?.let { " reason=$it" } ?: "") +
                    "，存活 ${elapsedMs}ms"
            opened -> "⚠️ 连上了但 ${elapsedMs}ms 内没收到服务端 hello"
            else -> "❌ 没有建立连接（${elapsedMs}ms 无响应）"
        }
    }

    suspend fun run(
        transport: String,
        create: (VoiceChannel.Listener) -> VoiceChannel
    ): Result = withTimeoutOrNull(TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            val start = System.currentTimeMillis()
            var channel: VoiceChannel? = null

            fun finish(r: Result) {
                if (!done.compareAndSet(false, true)) return
                runCatching { channel?.close() }
                if (cont.isActive) cont.resume(r)
            }

            val listener = object : VoiceChannel.Listener {
                override fun onOpen() = Unit

                override fun onHello(sessionId: String, sampleRate: Int, frameDurationMs: Int) {
                    finish(
                        Result(
                            transport = transport,
                            opened = true,
                            helloReceived = true,
                            elapsedMs = System.currentTimeMillis() - start
                        )
                    )
                }

                override fun onStt(text: String) = Unit
                override fun onAssistantSentence(text: String) = Unit
                override fun onTtsStart(sampleRate: Int) = Unit
                override fun onTtsStop() = Unit
                override fun onAudioFrame(data: ByteArray) = Unit
                override fun onEmotion(emotion: String, emoji: String) = Unit

                override fun onClosed(
                    code: Int,
                    reason: String,
                    handshakeDone: Boolean,
                    elapsedMs: Long
                ) {
                    finish(
                        Result(
                            transport = transport,
                            opened = true,
                            closeCode = code,
                            closeReason = reason,
                            elapsedMs = System.currentTimeMillis() - start
                        )
                    )
                }

                override fun onFailure(message: String) {
                    finish(
                        Result(
                            transport = transport,
                            failure = message,
                            elapsedMs = System.currentTimeMillis() - start
                        )
                    )
                }
            }

            val created = runCatching { create(listener) }
            if (created.isFailure) {
                finish(
                    Result(
                        transport = transport,
                        failure = created.exceptionOrNull()?.message ?: "创建通道失败"
                    )
                )
            } else {
                channel = created.getOrNull()
                channel?.connect()
            }
        }
    } ?: Result(transport = transport, failure = "超过 ${TIMEOUT_MS / 1000} 秒没有任何响应")

    private const val TIMEOUT_MS = 12_000L
}
