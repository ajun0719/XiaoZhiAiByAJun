package com.ajun.xiaozhi.net

import com.ajun.xiaozhi.data.DiagLog
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 小智 WebSocket 语音通道（协议 v1，旧链路）。
 *
 * 注意：官方 api.tenclass.net 现在**不再接受**这条链路（101 升级成功后 1~3ms 直接关闭，
 * code 1005），官方设备改走 MQTT + UDP，见 [MqttChannel]。
 * 这里保留是为了自建服务器（xiaozhi-esp32-server 等仍以 WebSocket 为主）。
 *
 * 文档：https://github.com/78/xiaozhi-esp32/blob/main/docs/websocket.md
 */
class XiaoZhiSocket(
    private val deviceId: String,
    private val clientId: String,
    private val url: String,
    private val token: String,
    private val listener: VoiceChannel.Listener,
    private val http: OkHttpClient = defaultClient()
) : VoiceChannel {

    private var socket: WebSocket? = null
    private var sessionId: String = ""
    private var closedByUser = false

    @Volatile
    private var handshakeDone = false

    @Volatile
    private var openedAt = 0L

    /** 服务端可能同时下发 llm.text 与 tts.sentence_start，用这个字段去重 */
    private var lastSentence = ""

    override val isOpen: Boolean get() = socket != null && handshakeDone

    override fun connect() {
        closedByUser = false
        handshakeDone = false
        openedAt = 0L
        lastSentence = ""
        val builder = Request.Builder().url(url)
            .header("Device-Id", deviceId)
            .header("Client-Id", clientId)
            .header("Protocol-Version", PROTOCOL_VERSION.toString())
            .header("User-Agent", OtaClient.USER_AGENT)
        // 占位符 test-token 直接不带：设备身份本来就靠 Device-Id 识别
        val real = token.trim().takeIf { it.isNotEmpty() && !OtaClient.isPlaceholderToken(it) }
        if (real != null) {
            builder.header("Authorization", if (real.startsWith("Bearer ")) real else "Bearer $real")
        }
        DiagLog.add("WS", "连接 $url（token=${if (real == null) "无" else OtaClient.mask(real)}）")
        socket = http.newWebSocket(builder.build(), socketListener)
    }

    private fun sendHello() {
        val msg = JSONObject()
            .put("type", "hello")
            .put("version", PROTOCOL_VERSION)
            .put("transport", "websocket")
            .put("features", JSONObject().put("mcp", false).put("aec", false))
            .put(
                "audio_params",
                JSONObject()
                    .put("format", "opus")
                    .put("sample_rate", VoiceChannel.SAMPLE_RATE)
                    .put("channels", VoiceChannel.CHANNELS)
                    .put("frame_duration", VoiceChannel.FRAME_DURATION_MS)
            )
        sendJson(msg)
    }

    override fun startListening(mode: String) {
        sendJson(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "start")
                .put("mode", mode)
        )
    }

    override fun stopListening() {
        sendJson(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "stop")
        )
    }

    override fun sendText(text: String) {
        sendJson(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "detect")
                .put("text", text)
        )
    }

    override fun abort(reason: String) {
        sendJson(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "abort")
                .put("reason", reason)
        )
    }

    override fun sendAudio(opus: ByteArray) {
        val ws = socket ?: return
        if (!handshakeDone) return
        ws.send(opus.toByteString())
    }

    override fun close() {
        closedByUser = true
        handshakeDone = false
        socket?.close(1000, "bye")
        socket = null
    }

    private fun sendJson(json: JSONObject) {
        socket?.send(json.toString())
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            openedAt = System.currentTimeMillis()
            DiagLog.add("WS", "已建立连接")
            listener.onOpen()
            sendHello()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            runCatching { handleJson(JSONObject(text)) }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            listener.onAudioFrame(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val handshake = handshakeDone
            val elapsed = if (openedAt == 0L) 0L else System.currentTimeMillis() - openedAt
            handshakeDone = false
            socket = null
            if (!closedByUser) {
                DiagLog.add(
                    "WS",
                    "被服务端关闭 code=$code reason=${reason.ifBlank { "-" }} " +
                        "握手=$handshake 存活=${elapsed}ms"
                )
            }
            listener.onClosed(code, reason, handshake, elapsed)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            handshakeDone = false
            socket = null
            val detail = response?.let { "HTTP ${it.code}" } ?: t.message ?: "连接失败"
            DiagLog.add("WS", "连接失败：$detail（${t.javaClass.simpleName}）")
            listener.onFailure(detail)
        }
    }

    private fun handleJson(json: JSONObject) {
        when (json.optString("type")) {
            "hello" -> {
                sessionId = json.optString("session_id")
                val params = json.optJSONObject("audio_params")
                val rate = params?.optInt("sample_rate")?.takeIf { it > 0 }
                    ?: VoiceChannel.SAMPLE_RATE
                val frame = params?.optInt("frame_duration")?.takeIf { it > 0 }
                    ?: VoiceChannel.FRAME_DURATION_MS
                handshakeDone = true
                DiagLog.add("WS", "握手完成 session=${sessionId.ifBlank { "-" }} 下行采样率=$rate")
                listener.onHello(sessionId, rate, frame)
            }

            "stt" -> json.optString("text").takeIf { it.isNotBlank() }?.let(listener::onStt)

            "tts" -> when (json.optString("state")) {
                "start" -> {
                    lastSentence = ""
                    listener.onTtsStart(json.optInt("sample_rate"))
                }

                "sentence_start" -> json.optString("text")
                    .takeIf { it.isNotBlank() && it != lastSentence }
                    ?.let {
                        lastSentence = it
                        listener.onAssistantSentence(it)
                    }

                "stop" -> listener.onTtsStop()
            }

            "llm" -> {
                run {
                    val emotion = json.optString("emotion")
                    val emoji = json.optString("text")
                    if (emotion.isNotBlank() || emoji.isNotBlank()) listener.onEmotion(emotion, emoji)
                }
                json.optString("text")
                    .takeIf { it.isNotBlank() && it != lastSentence }
                    ?.let {
                        lastSentence = it
                        listener.onAssistantSentence(it)
                    }
            }

            "alert" -> {
                val msg = json.optString("message")
                DiagLog.add("WS", "服务端提示：$msg")
                if (msg.isNotBlank()) listener.onStt("⚠️ $msg")
            }
        }
    }

    companion object {
        const val PROTOCOL_VERSION = 1

        /**
         * 不主动发 ping：官方服务端对 ping 的处理不一致，主动 ping 可能被当成异常断开。
         * 掉线由上层在发送失败时兜底重连。
         */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
