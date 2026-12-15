package com.ajun.xiaozhi.net

import com.ajun.xiaozhi.data.DiagLog
import org.json.JSONObject
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * 小智 MQTT 语音通道（官方现行链路，协议 v3）。
 *
 * 分工：
 *  - MQTT over TLS(8883)：控制消息（hello / listen / stt / tts / llm / abort），JSON 文本
 *  - UDP：Opus 音频，AES-128-CTR 加密（[UdpAudio]）
 *
 * 握手序列（实测通过）：
 *  CONNECT → CONNACK
 *  → SUBSCRIBE devices/p2p/<mac>
 *  → PUBLISH device-server {"type":"hello","version":3,"transport":"udp",...}
 *  → 服务端 hello 里带 udp.server/port/encryption/key/nonce + session_id + 下行采样率
 */
class MqttChannel(
    private val endpoint: String,
    private val clientId: String,
    private val username: String,
    private val password: String,
    private val publishTopic: String,
    private val subscribeTopic: String,
    private val deviceId: String,
    private val listener: VoiceChannel.Listener
) : VoiceChannel {

    @Volatile
    private var socket: SSLSocket? = null

    @Volatile
    private var out: OutputStream? = null

    @Volatile
    private var running = false

    @Volatile
    private var ready = false

    @Volatile
    private var closedByUser = false

    @Volatile
    private var openedAt = 0L

    @Volatile
    private var sessionId = ""

    @Volatile
    private var lastIncoming = 0L

    @Volatile
    private var writeErrors = 0

    private var udp: UdpAudio? = null
    private var reader: Thread? = null
    private var pinger: Thread? = null
    private val writeLock = Any()
    private var packetId = 1

    /** 服务端可能同时下发 llm.text 与 tts.sentence_start，用这个字段去重 */
    private var lastSentence = ""

    override val isOpen: Boolean get() = ready

    /**
     * 握手完成 + 线程还在 + 最近 2 分钟内收到过服务端任何报文（含 PINGRESP）。
     * 超过 2 分钟没声音，基本就是服务端把连接回收了，必须重连而不是继续往死连接里塞消息。
     */
    override val isAlive: Boolean
        get() = ready && running && lastIncoming > 0L &&
            System.currentTimeMillis() - lastIncoming < 120_000L

    override val reusable: Boolean get() = running && socket?.isClosed == false

    override fun connect() {
        closedByUser = false
        openedAt = System.currentTimeMillis()

        // MQTT 长连接还活着、只是上一轮会话被服务端结束：不用重连 TLS，
        // 直接重新 hello 开一条新的音频通道即可（协议规定 goodbye 只断 UDP）
        if (running && socket?.isClosed == false) {
            DiagLog.add("MQTT", "复用已有连接，重新申请音频通道")
            ready = false
            runCatching { udp?.close() }
            udp = null
            sessionId = ""
            lastIncoming = System.currentTimeMillis()
            publishHello()
            return
        }

        ready = false
        lastIncoming = openedAt

        reader = Thread({ runLoop() }, "mqtt-rx").apply {
            isDaemon = true
            start()
        }
    }

    // ------------------------------------------------------------------ 主循环

    private fun runLoop() {
        val parts = endpoint.split(":")
        val host = parts[0]
        val port = parts.getOrNull(1)?.toIntOrNull() ?: 8883
        try {
            DiagLog.add("MQTT", "连接 $host:$port（client=${clientId.take(24)}）")
            val raw = Socket()
            raw.connect(InetSocketAddress(host, port), 15000)
            raw.tcpNoDelay = true
            val ssl = (SSLContext.getInstance("TLS").apply { init(null, null, null) }
                .socketFactory.createSocket(raw, host, port, true)) as SSLSocket
            ssl.startHandshake()
            socket = ssl
            out = ssl.outputStream
            running = true

            write(connectPacket())
            startPinger()

            val input = ssl.inputStream
            while (running) {
                val header = readByte(input)
                val type = header ushr 4
                val length = readRemainingLength(input)
                val payload = readN(input, length)
                lastIncoming = System.currentTimeMillis()

                when (type) {
                    TYPE_CONNACK -> {
                        val rc = payload.getOrElse(1) { 1 }
                        if (rc.toInt() != 0) {
                            fail("MQTT 鉴权失败（CONNACK rc=$rc）")
                            return
                        }
                        DiagLog.add("MQTT", "已连接，开始握手")
                        listener.onOpen()
                        subscribe(publishTopicFallback(subscribeTopic))
                        publishHello()
                    }

                    TYPE_PUBLISH -> handlePublish(payload, (header shr 1) and 0x03)
                    TYPE_PINGRESP -> Unit
                    else -> Unit
                }
            }
        } catch (t: Throwable) {
            if (running || !closedByUser) {
                fail(
                    when (t) {
                        is javax.net.ssl.SSLException -> "TLS 握手失败：${t.message.orEmpty()}"
                        is java.net.SocketTimeoutException -> "连接超时"
                        is java.net.UnknownHostException -> "域名解析失败：$host"
                        is EOFException -> "服务端断开了连接"
                        else -> "${t.javaClass.simpleName}: ${t.message.orEmpty()}"
                    }
                )
            }
        } finally {
            running = false
            runCatching { udp?.close() }
            udp = null
            runCatching { socket?.close() }
            socket = null
        }
    }

    private fun startPinger() {
        pinger = Thread({
            while (running) {
                try {
                    Thread.sleep(45_000)
                    if (!running) break
                    write(byteArrayOf(0xC0.toByte(), 0x00))
                    if (System.currentTimeMillis() - lastIncoming > 100_000) {
                        fail("MQTT 心跳超时（服务端 100 秒无响应）")
                        break
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (t: Throwable) {
                    if (running) fail("心跳发送失败：${t.javaClass.simpleName}")
                    break
                }
            }
        }, "mqtt-ping").apply {
            isDaemon = true
            start()
        }
    }

    // ------------------------------------------------------------------ 收发

    private fun write(data: ByteArray): Boolean = synchronized(writeLock) {
        return try {
            out?.write(data)
            out?.flush()
            true
        } catch (t: Throwable) {
            // 以前这里静默返回 false，导致"App 显示已发送、服务端却什么都没收到"。
            // 主线程网络写、TLS 连接半死都会落到这里，必须留痕。
            writeErrors++
            if (writeErrors <= 3) {
                DiagLog.add("MQTT", "写入失败（第 $writeErrors 次）：${t.javaClass.simpleName} ${t.message.orEmpty()}")
            }
            false
        }
    }

    private fun publish(topic: String, message: String) {
        if (!running) return
        val t = topic.toByteArray()
        val m = message.toByteArray()
        val body = ByteArray(2 + t.size + m.size)
        body[0] = ((t.size ushr 8) and 0xFF).toByte()
        body[1] = (t.size and 0xFF).toByte()
        System.arraycopy(t, 0, body, 2, t.size)
        System.arraycopy(m, 0, body, 2 + t.size, m.size)
        write(packet(TYPE_PUBLISH shl 4, body))
    }

    private fun subscribe(topic: String) {
        if (topic.isBlank() || topic == "null") return
        val t = topic.toByteArray()
        val id = packetId++
        val body = ByteArray(2 + 2 + t.size + 1)
        body[0] = ((id ushr 8) and 0xFF).toByte()
        body[1] = (id and 0xFF).toByte()
        body[2] = ((t.size ushr 8) and 0xFF).toByte()
        body[3] = (t.size and 0xFF).toByte()
        System.arraycopy(t, 0, body, 4, t.size)
        body[4 + t.size] = 0
        write(packet(0x82, body))
    }

    private fun publishHello() {
        // 订阅自己的 p2p 主题，服务端的回复都发在这里
        subscribe(p2pTopic())
        val hello = JSONObject()
            .put("type", "hello")
            .put("version", 3)
            .put("transport", "udp")
            .put(
                "features",
                JSONObject().put("mcp", false).put("aec", false).put("udp_probe", true)
            )
            .put(
                "audio_params",
                JSONObject()
                    .put("format", "opus")
                    .put("sample_rate", VoiceChannel.SAMPLE_RATE)
                    .put("channels", VoiceChannel.CHANNELS)
                    .put("frame_duration", VoiceChannel.FRAME_DURATION_MS)
            )
        publish(publishTopicFallback(publishTopic), hello.toString())
        DiagLog.add("MQTT", "已发送 hello，等待服务端分配音频通道")
    }

    private fun handlePublish(payload: ByteArray, qos: Int) {
        if (payload.size < 3) return
        val topicLen = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        var offset = 2 + topicLen
        // QoS1/2 的报文在主题后面还跟着 2 字节报文标识
        val pidPos = offset
        if (qos > 0) offset += 2
        if (payload.size < offset) return
        if (qos == 1) {
            write(packet(TYPE_PUBACK shl 4, byteArrayOf(payload[pidPos], payload[pidPos + 1])))
        }
        val text = String(payload, offset, payload.size - offset)
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.optString("type")) {
            "hello" -> onServerHello(json)
            "goodbye" -> {
                // 服务端结束这一轮会话：只断音频通道，MQTT 长连接保留，
                // 下次说话复用连接直接重新 hello，省掉一次 2 秒的重连
                DiagLog.add("MQTT", "服务端结束本轮会话（MQTT 保持连接）")
                ready = false
                runCatching { udp?.close() }
                udp = null
                listener.onSessionEnded()
            }

            "stt" -> {
                val t = json.optString("text")
                if (t.isNotBlank()) {
                    DiagLog.add("MQTT", "识别到：${t.take(30)}")
                    listener.onStt(t)
                }
            }

            "tts" -> when (json.optString("state")) {
                "start" -> {
                    lastSentence = ""
                    val rate = json.optInt("sample_rate")
                    DiagLog.add("MQTT", "TTS 开始${if (rate > 0) "（下行 ${rate}Hz）" else ""}")
                    listener.onTtsStart(rate)
                }

                "sentence_start" -> json.optString("text")
                    .takeIf { it.isNotBlank() && it != lastSentence }
                    ?.let {
                        lastSentence = it
                        listener.onAssistantSentence(it)
                    }

                "stop" -> {
                    DiagLog.add("MQTT", "TTS 结束")
                    listener.onTtsStop()
                }
            }

            "llm" -> {
                // 官方固件里 llm 只用来下发情绪：emotion 是名字，text 是表情字符，
                // 正文走 tts/sentence_start。别把表情当成一句回答塞进对话。
                val emotion = json.optString("emotion")
                val emoji = json.optString("text")
                if (emotion.isNotBlank() || emoji.isNotBlank()) {
                    listener.onEmotion(emotion, emoji)
                }
            }

            "alert" -> {
                val msg = json.optString("message")
                DiagLog.add("MQTT", "服务端提示：$msg")
                if (msg.isNotBlank()) listener.onAlert(msg)
            }

            "mcp" -> Unit
        }
    }

    private fun onServerHello(json: JSONObject) {
        sessionId = json.optString("session_id")
        val params = json.optJSONObject("audio_params")
        val rate = params?.optInt("sample_rate")?.takeIf { it > 0 } ?: 24000
        val frame = params?.optInt("frame_duration")?.takeIf { it > 0 } ?: VoiceChannel.FRAME_DURATION_MS

        // 服务端是否也支持带签名的探测包：我们 hello 里报了 udp_probe=true，
        // 它回 false 就说明只能靠音频包本身让它学习地址（纯文字对话将拿不到音频）
        val probeSupported = json.optJSONObject("features")?.optBoolean("udp_probe") ?: false

        val udpCfg = json.optJSONObject("udp")
        val server = udpCfg?.optString("server").orEmpty()
        val port = udpCfg?.optInt("port") ?: 0
        val key = udpCfg?.optString("key").orEmpty()
        val nonce = udpCfg?.optString("nonce").orEmpty()

        if (server.isNotBlank() && port > 0 && key.length == 32 && nonce.length == 32) {
            runCatching { udp?.close() }
            udp = runCatching {
                UdpAudio(server, port, key, nonce) { opus -> listener.onAudioFrame(opus) }
            }.onFailure { fail("音频通道初始化失败：${it.message}") }.getOrNull()
            udp?.start()
            // 握手完成后立刻补两帧静音，把「服务端往哪个地址推音频」先绑定好。
            // 只靠 pong 不够：官方文档说探测不能改变音频目的地址，只有真实上行音频包才行。
            // 先绑好，用户第一句话就能听到声音，不用等第二句。
            udp?.let { u -> repeat(2) { u.sendAndWait(SILENCE_OPUS, 200) } }
        } else {
            DiagLog.add("MQTT", "服务端没给 UDP 参数，只走文本")
        }

        ready = true
        DiagLog.add(
            "MQTT",
            "握手完成 session=${sessionId.ifBlank { "-" }} 下行=${rate}Hz 帧=${frame}ms " +
                "探活=${if (probeSupported) "签名探测" else "不支持（仅音频包）"}"
        )
        listener.onHello(sessionId, rate, frame)
    }

    // ------------------------------------------------------------------ 对外操作

    override fun startListening(mode: String) {
        send(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "start")
                .put("mode", mode)
        )
    }

    override fun stopListening() {
        send(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "stop")
        )
    }

    override fun sendText(text: String) {
        // ⚠️ 关键：服务端只有在收到过**上行音频包**之后，才会把 TTS 音频推到这个 UDP 地址。
        // 探测包只用来验证 UDP 往返，官方文档明确写了「探测不得用于改变现有音频目的地址绑定」。
        // 打字聊天没有上行音频 → 服务端不知道往哪推 → 只有文字没声音。
        // 这里先补两帧 Opus 静音（3 字节 f8 ff fe），把下行地址绑上，再发文字。
        // 必须是「发完再发文字」，否则两个线程抢跑，文字先到就白绑了。
        val u = udp
        if (u == null) {
            DiagLog.add("MQTT", "发送文字时 UDP 通道还没建好，这轮可能没声音")
        } else {
            repeat(2) { u.sendAndWait(SILENCE_OPUS, 150) }
        }

        // ⚠️ 另一个坑：detect 状态在服务端是给唤醒词用的，超过约 20 字会被直接拒收，
        // 回一条 alert「Detect is only for wake words, do not send long texts」并且不回答。
        // 实测：12 字能过、24 字被拒；同一 session 里连续三句短文本都能正常回答。
        // 所以长句子必须在客户端按标点拆开，逐句送进去（同一 session，上下文仍然连贯）。
        val parts = splitForDetect(text)
        if (parts.size > 1) {
            DiagLog.add("MQTT", "文字 ${text.length} 字超过单句上限，已拆成 ${parts.size} 句发送")
        }
        if (parts.size == 1) {
            sendDetect(parts[0])
            return
        }
        Thread({
            parts.forEachIndexed { i, p ->
                if (i > 0) runCatching { Thread.sleep(900) }
                if (!running) return@Thread
                sendDetect(p)
            }
        }, "text-split").apply {
            isDaemon = true
            start()
        }
    }

    private fun sendDetect(text: String) {
        send(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "listen")
                .put("state", "detect")
                .put("text", text)
        )
    }

    /**
     * 按标点把长文本拆成服务端能接受的短句。
     * 优先在句号/问号/分号处断开，其次逗号，最后兜底硬切。
     */
    private fun splitForDetect(text: String): List<String> {
        val max = 14
        val pieces = text
            .split(Regex("[。！？!?；;\n]"))
            .flatMap { it.split(Regex("[，,、]")) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return listOf(text)

        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (p in pieces) {
            if (p.length > max) {
                if (cur.isNotEmpty()) {
                    out.add(cur.toString())
                    cur.setLength(0)
                }
                var i = 0
                while (i < p.length) {
                    out.add(p.substring(i, minOf(i + max, p.length)))
                    i += max
                }
                continue
            }
            if (cur.length + p.length > max) {
                if (cur.isNotEmpty()) out.add(cur.toString())
                cur.setLength(0)
            }
            cur.append(p)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out.ifEmpty { listOf(text) }
    }

    override fun abort(reason: String) {
        send(
            JSONObject()
                .put("session_id", sessionId)
                .put("type", "abort")
                .put("reason", reason)
        )
    }

    override fun sendAudio(opus: ByteArray) {
        if (!ready) return
        udp?.send(opus)
    }

    override fun audioStats(): String = udp?.stats().orEmpty()

    override fun close() {
        closedByUser = true
        runCatching { write(byteArrayOf(0xE0.toByte(), 0x00)) }
        closeInternal("用户关闭", 1000)
    }

    private fun send(json: JSONObject) {
        if (!running) return
        publish(publishTopicFallback(publishTopic), json.toString())
    }

    private fun closeInternal(reason: String, code: Int) {
        val wasRunning = running
        running = false
        ready = false
        runCatching { udp?.close() }
        udp = null
        runCatching { socket?.close() }
        socket = null
        if (wasRunning && !closedByUser) {
            val elapsed = if (openedAt == 0L) 0L else System.currentTimeMillis() - openedAt
            listener.onClosed(code, reason, true, elapsed)
        }
    }

    private fun fail(message: String) {
        running = false
        ready = false
        runCatching { udp?.close() }
        udp = null
        runCatching { socket?.close() }
        socket = null
        DiagLog.add("MQTT", "失败：$message")
        if (!closedByUser) listener.onFailure(message)
    }

    private fun p2pTopic(): String {
        val mac = deviceId.lowercase().replace(':', '_')
        return "devices/p2p/$mac"
    }

    private fun publishTopicFallback(topic: String): String =
        topic.takeIf { it.isNotBlank() && it != "null" } ?: "device-server"

    // ------------------------------------------------------------------ MQTT 报文编解码

    private fun connectPacket(): ByteArray {
        val id = clientId.toByteArray()
        val user = username.toByteArray()
        val pass = password.toByteArray()
        val body = ByteArray(10 + 2 + id.size + 2 + user.size + 2 + pass.size)
        var i = 0
        body[i++] = 0x00
        body[i++] = 0x04
        "MQTT".toByteArray().forEach { body[i++] = it }
        body[i++] = 0x04               // 协议级别 3.1.1
        body[i++] = 0xC2.toByte()      // username + password + clean session
        body[i++] = 0x00               // keepalive 60s
        body[i++] = 0x3C
        i = putString(body, i, id)
        i = putString(body, i, user)
        putString(body, i, pass)
        return packet(TYPE_CONNECT shl 4, body)
    }

    private fun putString(dst: ByteArray, offset: Int, bytes: ByteArray): Int {
        var i = offset
        dst[i++] = ((bytes.size ushr 8) and 0xFF).toByte()
        dst[i++] = (bytes.size and 0xFF).toByte()
        System.arraycopy(bytes, 0, dst, i, bytes.size)
        return i + bytes.size
    }

    private fun packet(firstByte: Int, body: ByteArray): ByteArray {
        val header = ArrayList<Byte>(8)
        header.add(firstByte.toByte())
        var len = body.size
        do {
            var digit = len % 128
            len /= 128
            if (len > 0) digit = digit or 0x80
            header.add(digit.toByte())
        } while (len > 0)
        val outArr = ByteArray(header.size + body.size)
        header.forEachIndexed { index, b -> outArr[index] = b }
        System.arraycopy(body, 0, outArr, header.size, body.size)
        return outArr
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw EOFException()
        return b
    }

    private fun readRemainingLength(input: InputStream): Int {
        var multiplier = 1
        var value = 0
        var byte: Int
        do {
            byte = readByte(input)
            value += (byte and 0x7F) * multiplier
            multiplier *= 128
            if (multiplier > 128 * 128 * 128) throw IllegalStateException("MQTT 报文长度非法")
        } while (byte and 0x80 != 0)
        return value
    }

    private fun readN(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val read = input.read(buf, off, n - off)
            if (read < 0) throw EOFException()
            off += read
        }
        return buf
    }

    private companion object {
        const val TYPE_CONNECT = 1
        const val TYPE_CONNACK = 2
        const val TYPE_PUBLISH = 3
        const val TYPE_PUBACK = 4
        const val TYPE_PINGRESP = 13

        /** 3 字节的 Opus 静音帧，用来把 UDP 音频目的地址绑到本机（见 sendText） */
        val SILENCE_OPUS = byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte())
    }
}
