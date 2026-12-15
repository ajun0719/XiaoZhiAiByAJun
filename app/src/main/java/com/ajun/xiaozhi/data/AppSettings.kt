package com.ajun.xiaozhi.data

import java.util.UUID

/** 唤醒方式 */
enum class WakeMode {
    /** 免唤醒：本地 VAD 检测到说话就自动开始 */
    VAD,

    /** 唤醒词：需要 Picovoice AccessKey */
    KEYWORD,

    /** 关闭：只能按住按钮说话 */
    OFF
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 说话按钮交互：按住说话 / 点一下开始再点一下结束 */
enum class InputMode { HOLD, TAP }

/** 板型选项：type 是固件里的 BOARD_TYPE，name 是给人看的 */
data class BoardOption(val type: String, val name: String)

data class AppSettings(
    /** OTA 配置地址，官方默认 https://api.tenclass.net/xiaozhi/ota/ */
    val otaUrl: String = DEFAULT_OTA_URL,
    /** 设备唯一标识（MAC 格式），首次启动随机生成并持久化 */
    val deviceId: String = "",
    /** 客户端实例标识（UUID），首次启动随机生成并持久化 */
    val clientId: String = "",
    /** OTA 下发的 WebSocket 地址 */
    val wsUrl: String = "",
    /** OTA 下发的访问令牌 */
    val token: String = "",
    /** OTA 下发的 MQTT 接入信息（官方现行链路，优先使用） */
    val mqttEndpoint: String = "",
    val mqttClientId: String = "",
    val mqttUsername: String = "",
    val mqttPassword: String = "",
    val mqttPublishTopic: String = "",
    val mqttSubscribeTopic: String = "",
    /** 是否已完成绑定 */
    val bound: Boolean = false,

    /** 高级：手动指定 WebSocket 地址，填了就不再走 OTA 激活 */
    val manualWsUrl: String = "",
    val manualToken: String = "",

    val wakeMode: WakeMode = WakeMode.VAD,
    /** Porcupine 内置唤醒词名称，例如 JARVIS */
    val wakeKeyword: String = "JARVIS",
    /** 自定义 .ppn 模型文件的绝对路径（中文唤醒词用） */
    val wakePpnPath: String = "",
    val porcupineKey: String = "",

    /** 静音：只显示文字，不播放 TTS */
    val muteTts: Boolean = false,
    /** 自动续聊：回答结束后自动继续聆听 */
    val autoContinue: Boolean = true,
    val saveHistory: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val inputMode: InputMode = InputMode.HOLD,
    /** 0f~1f，越大越灵敏 */
    val vadSensitivity: Float = 0.5f,

    /**
     * 上报给服务端的板型。控制台按这个字段判断设备有没有屏幕，
     * 有屏的板型才会开放「主题配置」（自定义表情/字体/背景）。
     */
    val boardType: String = DEFAULT_BOARD
) {
    /** MQTT 凭证是否齐全（齐全就走官方现行链路） */
    val hasMqtt: Boolean
        get() = mqttEndpoint.isNotBlank() && mqttUsername.isNotBlank() &&
            mqttPassword.isNotBlank() && mqttClientId.isNotBlank()

    companion object {
        const val DEFAULT_OTA_URL = "https://api.tenclass.net/xiaozhi/ota/"

        /** 固件版本号，和官方 ESP32 固件保持一致，服务端会拿它做兼容判断 */
        const val FIRMWARE_VERSION = "2.6.0"

        const val DEFAULT_BOARD = "esp32-s3-box-3"

        /** 可以上报的板型：带屏的才会在控制台里出现「主题配置」 */
        val BOARDS = listOf(
            BoardOption("esp32-s3-box-3", "ESP32-S3-BOX-3 · 320×240 带屏"),
            BoardOption("esp32-s3-box", "ESP32-S3-BOX · 320×240 带屏"),
            BoardOption("esp32-s3-touch-lcd-1.85", "微雪 1.85 寸触摸屏"),
            BoardOption("esp32-s3-touch-amoled-1.8", "AMOLED 1.8 寸"),
            BoardOption("esp32-s3-korvo2-v3", "Korvo2 · 带屏音频板"),
            BoardOption("bread-compact-wifi", "面包板 · 无屏")
        )

        /**
         * 生成设备 MAC。
         *
         * 这里必须用**真实厂商 OUI**（乐鑫 3C:DC:75 / 7C:DF:A1 / AC:67:B2 …）。
         * 实测：`02:` 开头的本地管理地址会被服务端当成无效设备身份——不给激活码、
         * 设备也进不了控制台的设备列表（一直显示离线），自然也没法做主题自定义。
         * 换成乐鑫 OUI 后 OTA 立刻返回激活码，控制台就能正常识别、绑定、在线。
         */
        private val ESPRESSIF_OUI = listOf(
            "3C:DC:75", "7C:DF:A1", "AC:67:B2", "24:0A:C4",
            "30:AE:A4", "84:F3:EB", "48:27:E2", "08:B6:1F"
        )

        fun newDeviceId(): String {
            val rnd = java.util.Random()
            val oui = ESPRESSIF_OUI[rnd.nextInt(ESPRESSIF_OUI.size)].split(":")
            val bytes = ByteArray(6)
            oui.forEachIndexed { i, hex -> bytes[i] = hex.toInt(16).toByte() }
            for (i in 3..5) bytes[i] = rnd.nextInt(256).toByte()
            return bytes.joinToString(":") { String.format("%02X", it.toInt() and 0xFF) }
        }

        /** 是不是本地管理地址（第一字节 bit1 = 1），这类 MAC 服务端不认 */
        fun isLocalMac(id: String): Boolean {
            val first = id.substringBefore(":").toIntOrNull(16) ?: return false
            return (first and 0x02) != 0
        }

        fun newClientId(): String = UUID.randomUUID().toString()
    }
}
