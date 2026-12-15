package com.ajun.xiaozhi.net

import com.ajun.xiaozhi.data.DiagLog
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 小智 UDP 音频通道（协议 v3，对齐官方固件 udp_probe.h / mqtt_protocol.cc）。
 *
 * ## 音频包（客户端 ⇄ 服务端）
 * ```
 * |type 1u|flags 1u|payload_len 2u|ssrc 4u|timestamp 4u|sequence 4u| AES-CTR(opus) |
 * ```
 * 16 字节头本身就是 AES-128-CTR 的 IV（大端），key/nonce 由服务端 hello 下发。
 *
 * ## 探测包（客户端 → 服务端，**必须先成功**）
 * ```
 * |type 0x02|flags|len=16|ssrc 4|ts=0 4|seq 4| HMAC-SHA256(头部16B) 截断16B |
 * ```
 * 总共 **32 字节**。服务端用 AES key 当 HMAC key 校验签名，校验通过才记下
 * 「这台设备的 NAT 地址」，之后才会往这里推 TTS 音频。
 *
 * 回包是 32 字节：前 16 字节 = `0x03` + 我们探测包第 1~15 字节的原样回显，
 * 后 16 字节 = 同样算法算出来的签名。
 *
 * **踩过的坑**：早期版本只发 16 字节、不带签名，服务端一律丢弃 → 一个 pong 都
 * 收不到 → 它不知道往哪儿推音频 → 聊天只有文字没声音。官方固件在
 * `ParseServerHello` 里把 AES key 以 HMAC 方式导入，就是为这一层签名用的。
 */
class UdpAudio(
    server: String,
    private val port: Int,
    keyHex: String,
    nonceHex: String,
    private val onFrame: (ByteArray) -> Unit
) {

    private val key = hexToBytes(keyHex)
    private val baseNonce = hexToBytes(nonceHex)
    private val target: InetAddress = InetAddress.getByName(server)
    private val socket = DatagramSocket()
    private val cipher = Cipher.getInstance("AES/CTR/NoPadding")

    /** 探测包固定部分（type/len/ssrc），签名与序号在发送时逐包生成 */
    private val probeHeader = ByteArray(HEADER).also {
        it[0] = TYPE_PROBE.toByte()
        // 第 3 字节 = 16，即被签名/回显的头部长度（官方固件 packet_[3] = 16）
        it[3] = HEADER.toByte()
        if (baseNonce.size >= 8) System.arraycopy(baseNonce, 4, it, 4, 4)
    }

    private var sequence = 0
    private var timestamp = 0
    private var probeSeq = 0
    private var probeAttempts = 0

    /** Opus 静音帧（f8 ff fe）：既用来绑下行地址，也用来做保活 */
    private val keepAliveSilence = byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte())

    @Volatile
    private var running = true

    @Volatile
    private var confirmed = false

    @Volatile
    private var warned = false

    @Volatile
    private var audioPackets = 0

    @Volatile
    private var decryptErrors = 0

    @Volatile
    private var uplinkPackets = 0

    @Volatile
    private var sendErrors = 0

    /**
     * 专用发送线程：有界队列 + 丢最旧，避免录音高频写入把内存撑爆。
     * 单线程保证 timestamp / sequence 递增与实际发出顺序一致。
     */
    private val sender = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(64),
        java.util.concurrent.ThreadFactory { r -> Thread(r, "udp-audio-tx").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private val receiver = Thread({
        val buf = ByteArray(2048)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.soTimeout = 800
                socket.receive(packet)
                val len = packet.length
                if (len < HEADER) continue
                when (buf[0].toInt()) {
                    TYPE_PONG.toInt() -> onPong(len)
                    TYPE_AUDIO.toInt() -> {
                        val data = buf.copyOfRange(packet.offset, packet.offset + len)
                        val frame = decode(data)
                        if (frame != null && frame.isNotEmpty()) {
                            audioPackets++
                            if (audioPackets == 1) {
                                DiagLog.add("UDP", "收到首帧音频 ${frame.size} 采样（下行链路正常）")
                            } else if (audioPackets % 100 == 0) {
                                DiagLog.add("UDP", "已收音频 $audioPackets 帧")
                            }
                            onFrame(frame)
                        }
                    }
                }
            } catch (_: java.net.SocketTimeoutException) {
                // 正常：对端暂时没数据
            } catch (t: Throwable) {
                if (running) DiagLog.add("UDP", "接收失败：${t.javaClass.simpleName}")
                if (!running) break
            }
        }
    }, "udp-audio-rx")

    /**
     * 探活节奏照抄固件：立刻发一次 → 第 1 秒重发 → 第 3 秒重发 → 5 秒还没回应算失败；
     * 成功之后每 15 秒发一次（顺便给 NAT 保活）。
     */
    private val prober = Thread({
        var round = 0
        while (running) {
            try {
                if (!confirmed) {
                    // 1s、3s、5s 三次重试，之后放弃本轮（下一轮仍然会重试）
                    val plan = intArrayOf(1_000, 2_000, 2_000)
                    if (round < plan.size) {
                        Thread.sleep(plan[round].toLong())
                        round++
                        if (!confirmed && running) sendProbe()
                    } else {
                        Thread.sleep(PROBE_INTERVAL_MS)
                        round = 0
                        if (!confirmed && running) sendProbe()
                    }
                } else {
                    Thread.sleep(PROBE_INTERVAL_MS)
                    if (running) {
                        sendProbe()
                        // 15 秒没有上行音频时补一帧 Opus 静音。
                        // 服务端长时间收不到上行音频会丢掉"音频目的地址"绑定，
                        // 表现就是"刚聊两句有声音，隔一会儿再问就没声音了"。
                        send(keepAliveSilence)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (t: Throwable) {
                break
            }
        }
    }, "udp-audio-probe")

    fun start() {
        receiver.isDaemon = true
        receiver.start()
        prober.isDaemon = true
        prober.start()
        DiagLog.add("UDP", "音频通道就绪 ${target.hostAddress}:$port")
        sendProbe()
    }

    private fun onPong(len: Int) {
        val first = !confirmed
        confirmed = true
        probeAttempts = 0
        if (first) {
            DiagLog.add("UDP", "音频通道已确认（收到 ${len}B pong），服务端会往这里推 TTS 音频")
        }
    }

    private fun sendProbe() {
        if (!running) return
        try {
            probeAttempts++
            probeSeq++
            putIntBe(probeHeader, 12, probeSeq)

            // 32 字节包：16 字节头 + 16 字节 HMAC-SHA256 签名（截断）
            val packet = ByteArray(HEADER + TAG)
            System.arraycopy(probeHeader, 0, packet, 0, HEADER)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            mac.update(probeHeader, 0, HEADER)
            val tag = mac.doFinal()
            System.arraycopy(tag, 0, packet, HEADER, TAG)

            socket.send(DatagramPacket(packet, packet.size, target, port))
            if (probeAttempts == 1) {
                DiagLog.add("UDP", "已发送探测包（${packet.size}B，带 HMAC 签名）")
            }
            if (probeAttempts >= 3 && !confirmed && !warned) {
                warned = true
                DiagLog.add(
                    "UDP",
                    "探测包连发 3 次没回应：服务端可能收不到你的 UDP（运营商/校园网/代理限制），" +
                        "这种情况下只能看到文字、听不到声音"
                )
            }
        } catch (t: Throwable) {
            DiagLog.add("UDP", "探测包发送失败：${t.javaClass.simpleName} ${t.message.orEmpty()}")
        }
    }

    /**
     * 发送一帧 Opus（异步）。
     *
     * 所有发包都丢给一个专门的发送线程：调用方可能是主线程（打字）也可能是录音线程
     * （按住说话）。Android 主线程直接做 socket 写会被 NetworkOnMainThreadException
     * 拦下来，而异常一旦被上层 try-catch 吞掉就表现为"消息发出去了但服务端没收到"。
     */
    fun send(opus: ByteArray) {
        if (!running || opus.isEmpty()) return
        runCatching { sender.execute { doSend(opus) } }
    }

    /**
     * 发送并**等待真正写完**。
     *
     * 绑定下行地址靠的是"服务端先收到上行音频包，再收到 listen/detect"这个顺序。
     * 如果两者分别走不同线程，文字可能先到，服务端在没绑地址的情况下开始合成语音，
     * 结果就是开头几帧甚至整段音频都推不出来。这里必须保证顺序。
     */
    fun sendAndWait(opus: ByteArray, timeoutMs: Long = 400) {
        if (!running || opus.isEmpty()) return
        try {
            sender.submit { doSend(opus) }.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            DiagLog.add("UDP", "上行包发送超时/失败：${t.javaClass.simpleName}")
        }
    }

    private fun doSend(opus: ByteArray) {
        if (!running) return
        try {
            val nonce = baseNonce.copyOf()
            val len = opus.size
            // 只改长度/时间戳/序号，flags 与 ssrc 保持服务端下发的原值
            nonce[0] = TYPE_AUDIO.toByte()
            nonce[2] = ((len ushr 8) and 0xFF).toByte()
            nonce[3] = (len and 0xFF).toByte()
            putIntBe(nonce, 8, timestamp)
            putIntBe(nonce, 12, ++sequence)
            timestamp += VoiceChannel.FRAME_SAMPLES

            synchronized(cipher) {
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(nonce))
                val encrypted = cipher.doFinal(opus)
                val datagram = ByteArray(nonce.size + encrypted.size)
                System.arraycopy(nonce, 0, datagram, 0, nonce.size)
                System.arraycopy(encrypted, 0, datagram, nonce.size, encrypted.size)
                socket.send(DatagramPacket(datagram, datagram.size, target, port))
            }
            uplinkPackets++
            if (uplinkPackets == 1) {
                DiagLog.add("UDP", "已发出首帧上行音频（${opus.size}B），服务端可以绑定下行地址了")
            }
        } catch (t: Throwable) {
            sendErrors++
            if (sendErrors <= 3) {
                DiagLog.add("UDP", "上行发送失败：${t.javaClass.simpleName} ${t.message.orEmpty()}")
            }
        }
    }

    private fun decode(data: ByteArray): ByteArray? {
        if (data.size < HEADER) return null
        val len = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        if (len <= 0 || data.size < HEADER + len) return null
        return try {
            synchronized(cipher) {
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(data, 0, HEADER))
                cipher.doFinal(data, HEADER, len)
            }
        } catch (t: Throwable) {
            decryptErrors++
            if (decryptErrors <= 3) {
                DiagLog.add("UDP", "解密失败（第 $decryptErrors 次）：${t.javaClass.simpleName}")
            }
            null
        }
    }

    fun close() {
        running = false
        runCatching { sender.shutdownNow() }
        runCatching { socket.close() }
    }

    /** 诊断：pong 有没有通、上行发了多少、收了多少帧、解密失败几次 */
    fun stats(): String =
        "pong=${if (confirmed) "OK" else "无"} 上行=${uplinkPackets}帧 " +
            "收到=${audioPackets}帧 解密失败=${decryptErrors} 发送失败=${sendErrors}"

    private companion object {
        const val HEADER = 16
        const val TAG = 16
        const val TYPE_AUDIO = 0x01
        const val TYPE_PROBE = 0x02
        const val TYPE_PONG = 0x03
        const val PROBE_INTERVAL_MS = 15_000L

        fun putIntBe(arr: ByteArray, offset: Int, value: Int) {
            arr[offset] = ((value ushr 24) and 0xFF).toByte()
            arr[offset + 1] = ((value ushr 16) and 0xFF).toByte()
            arr[offset + 2] = ((value ushr 8) and 0xFF).toByte()
            arr[offset + 3] = (value and 0xFF).toByte()
        }

        fun hexToBytes(hex: String): ByteArray {
            val clean = hex.trim()
            val out = ByteArray(clean.length / 2)
            for (i in out.indices) {
                out[i] = ((Character.digit(clean[i * 2], 16) shl 4) or
                    Character.digit(clean[i * 2 + 1], 16)).toByte()
            }
            return out
        }
    }
}
