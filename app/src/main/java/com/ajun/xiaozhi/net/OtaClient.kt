package com.ajun.xiaozhi.net

import com.ajun.xiaozhi.data.AppSettings
import com.ajun.xiaozhi.data.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class OtaConfig(
    val wsUrl: String? = null,
    val token: String? = null,
    /** MQTT 接入信息：官方现行链路，优先使用 */
    val mqttEndpoint: String? = null,
    val mqttClientId: String? = null,
    val mqttUsername: String? = null,
    val mqttPassword: String? = null,
    val mqttPublishTopic: String? = null,
    val mqttSubscribeTopic: String? = null,
    val activationCode: String? = null,
    val activationMessage: String? = null,
    val challenge: String? = null,
    val firmwareVersion: String? = null,
    val serverTimeMs: Long? = null,
    val timezoneOffsetMin: Int? = null
) {
    /** 服务器还在等用户在控制台输入激活码 */
    val needsActivation: Boolean get() = !activationCode.isNullOrBlank()

    /** MQTT 凭证齐全（官方链路可用） */
    val hasMqtt: Boolean
        get() = !mqttEndpoint.isNullOrBlank() && !mqttUsername.isNullOrBlank() &&
            !mqttPassword.isNullOrBlank() && !mqttClientId.isNullOrBlank()

    /** 有地址就算 ready（仅表示配置基本成形） */
    val ready: Boolean get() = !wsUrl.isNullOrBlank()

    /**
     * 能不能直接建连：有地址 + 服务器不再要求激活码。
     *
     * 令牌**不作为必要条件**。原因：官方服务器对未绑定设备下发字面量
     * `"token": "test-token"`，绑定之后多数情况仍然是它——设备身份靠
     * `Device-Id` / `Client-Id` 头部识别，令牌只是可选项（固件里也是
     * `if (!token.empty())` 才加 Authorization 头）。
     */
    val usable: Boolean
        get() = !wsUrl.isNullOrBlank() && activationCode.isNullOrBlank()

    /** 可以放进 Authorization 的真令牌；占位符或空返回 null（此时干脆不带该头） */
    val effectiveToken: String?
        get() = token?.trim()?.takeIf { it.isNotEmpty() && !OtaClient.isPlaceholderToken(it) }
}

sealed interface ActivateResult {
    data object Bound : ActivateResult
    data object Pending : ActivateResult

    /** 激活码窗口已过期，需要重新获取新的激活码 */
    data object Expired : ActivateResult
    data class Failed(val message: String) : ActivateResult
}

/**
 * 小智 OTA 接口：获取连接配置 / 激活码 / 轮询绑定状态。
 *
 * 官方文档：https://docs.xiaozhi.me/zh/reference/ota.html
 * 默认地址：https://api.tenclass.net/xiaozhi/ota/
 */
class OtaClient(
    private val http: OkHttpClient = defaultClient()
) {

    suspend fun fetchConfig(settings: AppSettings): Result<OtaConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeBase(settings.otaUrl) + "xiaozhi/ota/"
            val body = buildRequestBody(settings)
            val request = Request.Builder()
                .url(url)
                .post(body.toRequestBody(JSON))
                .header("Device-Id", settings.deviceId)
                .header("Client-Id", settings.clientId)
                .header("User-Agent", userAgent(settings))
                .header("Accept-Language", "zh-CN")
                .header("Activation-Version", "1")
                .build()

            DiagLog.add("OTA", "POST $url")
            http.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    DiagLog.add("OTA", "HTTP ${resp.code} ${text.take(120)}")
                    error("服务器返回 HTTP ${resp.code}（请求地址 $url）\n${text.take(200)}")
                }
                val cfg = parseConfig(text)
                DiagLog.add(
                    "OTA",
                    "HTTP 200 url=${cfg.wsUrl ?: "-"} token=${mask(cfg.token ?: "")} " +
                        "activation=${cfg.activationCode ?: "-"} usable=${cfg.usable} " +
                        "group=${cfg.mqttClientId?.substringAfter("GID_", "")?.substringBefore("@@@") ?: "-"}"
                )
                cfg
            }
        }.recoverCatching { t ->
            // 用真实异常代替"无法连接"这种糊弄人的兜底文案
            val url = runCatching { normalizeBase(settings.otaUrl) + "xiaozhi/ota/" }
                .getOrDefault(settings.otaUrl)
            throw IllegalStateException(explain(t, url), t)
        }
    }

    /**
     * 网络自检：把「地址是否合法 → DNS → HTTPS 可达 → OTA 接口」四步分别报告，
     * 用来一眼定位到底是地址写错、网络不通，还是服务器没给令牌。
     */
    suspend fun selfCheck(settings: AppSettings): List<String> = withContext(Dispatchers.IO) {
        val lines = mutableListOf<String>()
        val base = runCatching { normalizeBase(settings.otaUrl) }.getOrDefault(settings.otaUrl)
        val otaUrl = base + "xiaozhi/ota/"
        val host = runCatching { java.net.URI(base).host }.getOrNull().orEmpty()

        lines += "① 请求地址：$otaUrl"
        if (host.isBlank()) {
            lines += "❌ 地址格式不合法，应形如 https://主机名/xiaozhi/ota/"
            return@withContext lines
        }
        lines += "② 设备 ID：${settings.deviceId}"

        val addrs = runCatching { java.net.InetAddress.getAllByName(host) }.getOrNull()
        if (addrs.isNullOrEmpty()) {
            lines += "❌ 域名解析失败：$host（DNS 异常或网络不可用）"
        } else {
            lines += "✅ DNS 解析成功：" + addrs.joinToString { it.hostAddress ?: "?" }
        }

        runCatching {
            val req = Request.Builder().url(base).head().build()
            http.newCall(req).execute().use { "✅ HTTPS 可达（HTTP ${it.code}）" }
        }.onSuccess { lines += it }
            .onFailure { lines += "❌ HTTPS 不可达\n" + explain(it, base) }

        fetchConfig(settings)
            .onSuccess { cfg ->
                lines += buildString {
                    append("✅ OTA 接口正常\n")
                    append("   语音地址：").append(cfg.wsUrl ?: "（无）").append('\n')
                    append("   MQTT：").append(cfg.mqttEndpoint ?: "（无 → 只能用 WebSocket）").append('\n')
                    append("   激活码：").append(cfg.activationCode ?: "（无 → 说明已绑定）").append('\n')
                    append("   令牌：").append(mask(cfg.token ?: ""))
                    if (isPlaceholderToken(cfg.token)) {
                        append("（占位符，正常，不影响连接）")
                    }
                    append('\n')
                    append("   设备身份：").append(deviceGroup(cfg.mqttClientId))
                }
            }
            .onFailure { lines += "❌ OTA 接口失败\n" + (it.message ?: it.toString()) }

        lines
    }

    /**
     * 把底层网络异常翻译成人能看懂的话，并带上请求地址，
     * 这样用户一眼就能区分"地址写错了"和"网络不通"。
     */
    private fun explain(t: Throwable, url: String): String {
        val detail = listOfNotNull(t.javaClass.simpleName, t.message?.takeIf { it.isNotBlank() })
            .joinToString(": ")
        return when {
            t is java.net.UnknownHostException ->
                "域名解析失败，找不到这台服务器。\n请求地址：$url\n请检查 OTA 地址是否写错，或手机是否连了不可用的网络/开了代理。\n($detail)"

            t is java.net.SocketTimeoutException ->
                "请求超时，连不上服务器。\n请求地址：$url\n请检查网络后重试。\n($detail)"

            t is java.net.ConnectException ->
                "连接被拒绝，服务器或网络不通。\n请求地址：$url\n($detail)"

            t is javax.net.ssl.SSLException ->
                "TLS 握手失败（证书/时间/网络拦截）。\n请求地址：$url\n如果手机时间不对，请先校准系统时间。\n($detail)"

            t is java.io.IOException ->
                "网络请求失败。\n请求地址：$url\n($detail)"

            else -> "$detail\n请求地址：$url"
        }
    }

    suspend fun activate(settings: AppSettings): ActivateResult = withContext(Dispatchers.IO) {
        try {
            val url = normalizeBase(settings.otaUrl) + "xiaozhi/ota/activate"
            val request = Request.Builder()
                .url(url)
                .post("{}".toRequestBody(JSON))
                .header("Device-Id", settings.deviceId)
                .header("Client-Id", settings.clientId)
                .header("User-Agent", userAgent(settings))
                .header("Activation-Version", "1")
                .build()

            http.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> ActivateResult.Bound
                    // 202 有两种含义：还在等绑定 / 激活码已过期（body 里带 timeout）
                    202 -> if (body.contains("timeout", ignoreCase = true)) {
                        DiagLog.add("BIND", "激活窗口已过期：${body.take(80)}")
                        ActivateResult.Expired
                    } else {
                        ActivateResult.Pending
                    }

                    else -> {
                        DiagLog.add("BIND", "activate HTTP ${resp.code} ${body.take(80)}")
                        ActivateResult.Failed("激活失败 HTTP ${resp.code}")
                    }
                }
            }
        } catch (e: Exception) {
            ActivateResult.Failed(e.message ?: "网络异常")
        }
    }

    private fun parseConfig(text: String): OtaConfig {
        val root = JSONObject(text)
        val ws = root.optJSONObject("websocket")
        val mqtt = root.optJSONObject("mqtt")
        val activation = root.optJSONObject("activation")
        val firmware = root.optJSONObject("firmware")
        val time = root.optJSONObject("server_time")
        return OtaConfig(
            wsUrl = ws?.optString("url")?.takeIf { it.isNotBlank() },
            token = ws?.optString("token")?.takeIf { it.isNotBlank() },
            mqttEndpoint = mqtt?.optString("endpoint")?.takeIf { it.isNotBlank() },
            mqttClientId = mqtt?.optString("client_id")?.takeIf { it.isNotBlank() },
            mqttUsername = mqtt?.optString("username")?.takeIf { it.isNotBlank() },
            mqttPassword = mqtt?.optString("password")?.takeIf { it.isNotBlank() },
            mqttPublishTopic = mqtt?.optString("publish_topic")?.takeIf { it.isNotBlank() },
            mqttSubscribeTopic = mqtt?.optString("subscribe_topic")?.takeIf { it.isNotBlank() },
            activationCode = activation?.optString("code")?.takeIf { it.isNotBlank() },
            activationMessage = activation?.optString("message")?.takeIf { it.isNotBlank() },
            challenge = activation?.optString("challenge")?.takeIf { it.isNotBlank() },
            firmwareVersion = firmware?.optString("version")?.takeIf { it.isNotBlank() },
            serverTimeMs = time?.optLong("timestamp")?.takeIf { it > 0 },
            timezoneOffsetMin = time?.optInt("timezone_offset")
        )
    }

    /**
     * 请求体按固件 OTA 文档构造。字段只用于让服务端识别"这是一台设备"，
     * 不含任何用户隐私数据。
     */
    private fun buildRequestBody(settings: AppSettings): String {
        val boardType = settings.boardType.ifBlank { AppSettings.DEFAULT_BOARD }
        val app = JSONObject()
            .put("name", "xiaozhi")
            .put("version", AppSettings.FIRMWARE_VERSION)

        val board = JSONObject()
            .put("type", boardType)
            .put("name", boardType)
            .put("mac", settings.deviceId)

        return JSONObject()
            .put("version", 2)
            .put("language", "zh-CN")
            .put("flash_size", 16777216)
            .put("minimum_free_heap_size", "65536")
            .put("mac_address", settings.deviceId)
            .put("uuid", settings.clientId)
            .put("chip_model_name", chipName(boardType))
            .put("application", app)
            .put("board", board)
            .put(
                "protocol",
                JSONObject().put(
                    "features",
                    JSONObject().put("mcp", false).put("aec", false).put("glyph_push", false)
                        .put("udp_probe", true)
                )
            )
            .toString()
    }

    private fun chipName(boardType: String): String =
        if (boardType.contains("c3") || boardType.contains("c6")) "esp32c3" else "esp32s3"

    /** 允许用户填 https://host、https://host/、https://host/xiaozhi/ota/ 三种写法 */
    private fun normalizeBase(raw: String): String {
        var url = raw.trim().ifBlank { AppSettings.DEFAULT_OTA_URL }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        url = url.removeSuffix("/xiaozhi/ota")
        url = url.removeSuffix("/xiaozhi/ota/")
        if (!url.endsWith("/")) url = "$url/"
        return url
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        fun userAgent(settings: AppSettings): String =
            "${settings.boardType.ifBlank { AppSettings.DEFAULT_BOARD }}/${AppSettings.FIRMWARE_VERSION}"

        /** 没有 settings 上下文时（WebSocket 层）用的默认 UA */
        val USER_AGENT: String
            get() = "${AppSettings.DEFAULT_BOARD}/${AppSettings.FIRMWARE_VERSION}"

        /** 未绑定设备服务器下发的占位令牌 */
        private const val PLACEHOLDER_TOKEN = "test-token"

        fun isPlaceholderToken(token: String?): Boolean {
            if (token.isNullOrBlank()) return true
            return token.trim().lowercase().startsWith(PLACEHOLDER_TOKEN)
        }

        fun mask(token: String): String = when {
            token.isBlank() -> "(空)"
            token.length <= 12 -> token
            else -> token.take(6) + "…" + token.takeLast(4)
        }

        /**
         * 服务端给的 MQTT client_id 形如 `GID_<分组>@@@<mac>@@@<uuid>`。
         * 分组是 `test` 说明这台设备在服务端眼里还没归到你的账号下（公共测试组），
         * 控制台因此会把它算作"离线"，也不让做主题自定义。
         */
        fun deviceGroup(clientId: String?): String {
            val raw = clientId?.trim().orEmpty()
            if (raw.isBlank()) return "（服务端未下发）"
            val group = raw.substringAfter("GID_", "").substringBefore("@@@")
            val mac = raw.split("@@@").getOrNull(1)?.replace('_', ':')?.uppercase().orEmpty()
            return buildString {
                append("GID_").append(group.ifBlank { "?" })
                if (mac.isNotBlank()) append("，MAC ").append(mac)
                if (group == "test") {
                    append("（公共测试组：服务端没把它当成你账号下的设备，控制台会显示离线）")
                }
            }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
