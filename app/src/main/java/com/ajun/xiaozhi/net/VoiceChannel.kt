package com.ajun.xiaozhi.net

/**
 * 语音通道的统一接口。
 *
 * 小智官方现在有两条链路：
 *  - [MqttChannel]：MQTT over TLS 跑控制消息 + UDP 跑音频（**官方现行链路，优先使用**）
 *  - [XiaoZhiSocket]：WebSocket 一条连接跑完控制 + 音频（旧链路，自建服务器仍可用）
 *
 * 上层只依赖这个接口，不关心底下走哪条。
 */
interface VoiceChannel {

    /** 是否已完成握手（收到服务端 hello），可以收发消息 */
    val isOpen: Boolean

    /**
     * 长连接是否还活着（但本轮会话可能已结束）。
     * 为 true 时再次 [connect] 只重新握手，不用重建底层连接。
     */
    val reusable: Boolean get() = false

    /**
     * 「活着」的判定要比 [isOpen] 严格：有些连接 socket 没断、握手状态也还在，
     * 但服务端早就把它回收了，消息发出去石沉大海。
     * 典型表现就是「点了发送没反应，手动刷新一下配置又能用了」。
     */
    val isAlive: Boolean get() = isOpen

    fun connect()

    /** mode: auto(服务端判断说话结束) / manual(松手即结束) / realtime */
    fun startListening(mode: String)

    fun stopListening()

    /** 文字输入：服务端直接当作用户说的话送进大模型，跳过语音识别 */
    fun sendText(text: String)

    fun abort(reason: String = "wake_word_detected")

    /** 发一帧 Opus 音频（上行固定 16kHz / 单声道 / 60ms） */
    fun sendAudio(opus: ByteArray)

    fun close()

    /** 音频链路统计（诊断用）：pong 是否通过、收到多少帧、解密失败几次 */
    fun audioStats(): String = ""

    interface Listener {
        fun onOpen()

        /** 服务端 hello：返回下行采样率与帧长 */
        fun onHello(sessionId: String, sampleRate: Int, frameDurationMs: Int)

        fun onStt(text: String)
        fun onAssistantSentence(text: String)

        /** @param sampleRate 服务端在 tts/start 里带的采样率，0 表示沿用 hello 里的 */
        fun onTtsStart(sampleRate: Int = 0)
        fun onTtsStop()

        /** 服务端下发的 alert（例如"文字太长"），只做提示，不进对话 */
        fun onAlert(message: String) = Unit

        /** 服务端主动结束本轮会话（goodbye）；链路本身仍然可用 */
        fun onSessionEnded() = Unit
        fun onAudioFrame(data: ByteArray)

        /**
         * 服务端下发情绪：emotion 是名字（happy/thinking…），emoji 是服务端一起下发的表情字符。
         * 控制台「主题配置」里的那 21 个表情就是按 emotion 名字对上的。
         */
        fun onEmotion(emotion: String, emoji: String = "")

        /**
         * @param handshakeDone 是否已经收到过服务端 hello
         * @param elapsedMs 从建连到断开的存活时长
         */
        fun onClosed(code: Int, reason: String, handshakeDone: Boolean, elapsedMs: Long)

        fun onFailure(message: String)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNELS = 1
        const val FRAME_DURATION_MS = 60
        const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_DURATION_MS / 1000
    }
}
