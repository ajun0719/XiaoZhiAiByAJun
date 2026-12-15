package com.ajun.xiaozhi.audio

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder

/**
 * Opus 编解码（纯 Java 实现，无需 NDK）。
 * 上行 16kHz 单声道 60ms 一帧；下行采样率由服务端 hello 决定（常见 24kHz）。
 */
class OpusCodec {

    private val encoder: OpusEncoder? = runCatching {
        OpusEncoder(SAMPLE_RATE, CHANNELS, OpusApplication.OPUS_APPLICATION_VOIP).apply {
            setBitrate(24000)
            setComplexity(5)
            setUseInbandFEC(true)
        }
    }.getOrNull()

    private var decoder: OpusDecoder? = null
    private var decoderRate = 0
    private val encodeBuffer = ByteArray(1500)

    val ready: Boolean get() = encoder != null

    @Synchronized
    fun encode(pcm: ShortArray): ByteArray {
        val enc = encoder ?: return EMPTY
        if (pcm.isEmpty()) return EMPTY
        return try {
            val n = enc.encode(pcm, 0, pcm.size, encodeBuffer, 0, encodeBuffer.size)
            if (n > 0) encodeBuffer.copyOf(n) else EMPTY
        } catch (t: Throwable) {
            EMPTY
        }
    }

    @Synchronized
    fun decode(data: ByteArray, sampleRate: Int): ShortArray {
        if (data.isEmpty()) return EMPTY_SHORT
        val rate = if (sampleRate > 0) sampleRate else SAMPLE_RATE
        return try {
            if (decoder == null || decoderRate != rate) {
                decoder = OpusDecoder(rate, CHANNELS)
                decoderRate = rate
            }
            // 单帧最长 120ms，留足空间
            val out = ShortArray(rate / 1000 * 120)
            val n = decoder!!.decode(data, 0, data.size, out, 0, out.size, false)
            if (n > 0) out.copyOf(n) else EMPTY_SHORT
        } catch (t: Throwable) {
            EMPTY_SHORT
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNELS = 1
        private val EMPTY = ByteArray(0)
        private val EMPTY_SHORT = ShortArray(0)
    }
}
