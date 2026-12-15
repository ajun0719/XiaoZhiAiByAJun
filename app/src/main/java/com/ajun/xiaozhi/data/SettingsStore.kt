package com.ajun.xiaozhi.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 所有私人配置都存在本机 SharedPreferences 里，不上传任何第三方。
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("xiaozhi_settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    val current: AppSettings get() = _state.value

    private fun load(): AppSettings {
        var deviceId = prefs.getString(KEY_DEVICE_ID, "").orEmpty()
        var clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        if (deviceId.isBlank()) {
            deviceId = AppSettings.newDeviceId()
            prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply()
        }
        if (clientId.isBlank()) {
            clientId = AppSettings.newClientId()
            prefs.edit().putString(KEY_CLIENT_ID, clientId).apply()
        }
        return AppSettings(
            otaUrl = prefs.getString(KEY_OTA_URL, AppSettings.DEFAULT_OTA_URL)
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_OTA_URL,
            deviceId = deviceId,
            clientId = clientId,
            wsUrl = prefs.getString(KEY_WS_URL, "").orEmpty(),
            token = prefs.getString(KEY_TOKEN, "").orEmpty(),
            mqttEndpoint = prefs.getString(KEY_MQTT_ENDPOINT, "").orEmpty(),
            mqttClientId = prefs.getString(KEY_MQTT_CLIENT, "").orEmpty(),
            mqttUsername = prefs.getString(KEY_MQTT_USER, "").orEmpty(),
            mqttPassword = prefs.getString(KEY_MQTT_PASS, "").orEmpty(),
            mqttPublishTopic = prefs.getString(KEY_MQTT_PUB, "").orEmpty(),
            mqttSubscribeTopic = prefs.getString(KEY_MQTT_SUB, "").orEmpty(),
            bound = prefs.getBoolean(KEY_BOUND, false),
            manualWsUrl = prefs.getString(KEY_MANUAL_WS, "").orEmpty(),
            manualToken = prefs.getString(KEY_MANUAL_TOKEN, "").orEmpty(),
            wakeMode = WakeMode.entries.getOrElse(prefs.getInt(KEY_WAKE_MODE, 0)) { WakeMode.VAD },
            wakeKeyword = prefs.getString(KEY_WAKE_KEYWORD, "JARVIS").orEmpty(),
            wakePpnPath = prefs.getString(KEY_WAKE_PPN, "").orEmpty(),
            porcupineKey = prefs.getString(KEY_PORCUPINE_KEY, "").orEmpty(),
            muteTts = prefs.getBoolean(KEY_MUTE, false),
            autoContinue = prefs.getBoolean(KEY_AUTO_CONTINUE, true),
            saveHistory = prefs.getBoolean(KEY_SAVE_HISTORY, true),
            theme = ThemeMode.entries.getOrElse(prefs.getInt(KEY_THEME, 0)) { ThemeMode.SYSTEM },
            inputMode = InputMode.entries.getOrElse(prefs.getInt(KEY_INPUT_MODE, 0)) { InputMode.HOLD },
            vadSensitivity = prefs.getFloat(KEY_VAD_SENS, 0.5f),
            boardType = prefs.getString(KEY_BOARD, AppSettings.DEFAULT_BOARD).orEmpty()
                .ifBlank { AppSettings.DEFAULT_BOARD }
        )
    }

    private fun update(block: (AppSettings) -> AppSettings) {
        val next = block(_state.value)
        _state.value = next
        prefs.edit()
            .putString(KEY_OTA_URL, next.otaUrl)
            .putString(KEY_DEVICE_ID, next.deviceId)
            .putString(KEY_CLIENT_ID, next.clientId)
            .putString(KEY_WS_URL, next.wsUrl)
            .putString(KEY_TOKEN, next.token)
            .putString(KEY_MQTT_ENDPOINT, next.mqttEndpoint)
            .putString(KEY_MQTT_CLIENT, next.mqttClientId)
            .putString(KEY_MQTT_USER, next.mqttUsername)
            .putString(KEY_MQTT_PASS, next.mqttPassword)
            .putString(KEY_MQTT_PUB, next.mqttPublishTopic)
            .putString(KEY_MQTT_SUB, next.mqttSubscribeTopic)
            .putBoolean(KEY_BOUND, next.bound)
            .putString(KEY_MANUAL_WS, next.manualWsUrl)
            .putString(KEY_MANUAL_TOKEN, next.manualToken)
            .putInt(KEY_WAKE_MODE, next.wakeMode.ordinal)
            .putString(KEY_WAKE_KEYWORD, next.wakeKeyword)
            .putString(KEY_WAKE_PPN, next.wakePpnPath)
            .putString(KEY_PORCUPINE_KEY, next.porcupineKey)
            .putBoolean(KEY_MUTE, next.muteTts)
            .putBoolean(KEY_AUTO_CONTINUE, next.autoContinue)
            .putBoolean(KEY_SAVE_HISTORY, next.saveHistory)
            .putInt(KEY_THEME, next.theme.ordinal)
            .putInt(KEY_INPUT_MODE, next.inputMode.ordinal)
            .putFloat(KEY_VAD_SENS, next.vadSensitivity)
            .putString(KEY_BOARD, next.boardType)
            .apply()
    }

    fun setOtaUrl(v: String) = update { it.copy(otaUrl = v.trim()) }
    fun setManualWs(url: String, token: String) = update { it.copy(manualWsUrl = url.trim(), manualToken = token.trim()) }
    fun setWakeMode(v: WakeMode) = update { it.copy(wakeMode = v) }
    fun setWakeKeyword(v: String) = update { it.copy(wakeKeyword = v) }
    fun setWakePpnPath(v: String) = update { it.copy(wakePpnPath = v) }
    fun setPorcupineKey(v: String) = update { it.copy(porcupineKey = v.trim()) }
    fun setMuteTts(v: Boolean) = update { it.copy(muteTts = v) }
    fun setAutoContinue(v: Boolean) = update { it.copy(autoContinue = v) }
    fun setSaveHistory(v: Boolean) = update { it.copy(saveHistory = v) }
    fun setTheme(v: ThemeMode) = update { it.copy(theme = v) }
    fun setInputMode(v: InputMode) = update { it.copy(inputMode = v) }
    fun setVadSensitivity(v: Float) = update { it.copy(vadSensitivity = v) }
    fun setBoardType(v: String) =
        update { it.copy(boardType = v.ifBlank { AppSettings.DEFAULT_BOARD }) }

    fun setConnection(wsUrl: String, token: String, bound: Boolean) =
        update { it.copy(wsUrl = wsUrl, token = token, bound = bound) }

    /** 保存一整套服务端配置（WebSocket + MQTT），OTA 每次返回都刷新一遍 */
    fun setServerConfig(
        wsUrl: String,
        token: String,
        mqttEndpoint: String,
        mqttClientId: String,
        mqttUsername: String,
        mqttPassword: String,
        mqttPublishTopic: String,
        mqttSubscribeTopic: String,
        bound: Boolean
    ) = update {
        it.copy(
            wsUrl = wsUrl,
            token = token,
            mqttEndpoint = mqttEndpoint,
            mqttClientId = mqttClientId,
            mqttUsername = mqttUsername,
            mqttPassword = mqttPassword,
            mqttPublishTopic = mqttPublishTopic,
            mqttSubscribeTopic = mqttSubscribeTopic,
            bound = bound
        )
    }

    fun setBound(bound: Boolean) = update { it.copy(bound = bound) }

    /** 重置设备身份：会生成新的 Device-Id，需要重新在小智官网绑定 */
    fun resetIdentity() = update {
        it.copy(
            deviceId = AppSettings.newDeviceId(),
            clientId = AppSettings.newClientId(),
            bound = false,
            wsUrl = "",
            token = "",
            mqttEndpoint = "",
            mqttClientId = "",
            mqttUsername = "",
            mqttPassword = "",
            mqttPublishTopic = "",
            mqttSubscribeTopic = ""
        )
    }

    /**
     * 只换 MAC，保留 Client-Id。
     *
     * 服务端不认 `02:` 开头的本地管理地址：既不给激活码，也不会把它登记成
     * 控制台里的设备（一直"离线"）。换成乐鑫 OUI 后就正常了，代价是需要重新绑定。
     */
    fun switchToVendorMac() = update {
        it.copy(
            deviceId = AppSettings.newDeviceId(),
            bound = false,
            wsUrl = "",
            token = "",
            mqttEndpoint = "",
            mqttClientId = "",
            mqttUsername = "",
            mqttPassword = "",
            mqttPublishTopic = "",
            mqttSubscribeTopic = ""
        )
    }

    private companion object {
        const val KEY_OTA_URL = "ota_url"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_WS_URL = "ws_url"
        const val KEY_TOKEN = "token"
        const val KEY_MQTT_ENDPOINT = "mqtt_endpoint"
        const val KEY_MQTT_CLIENT = "mqtt_client"
        const val KEY_MQTT_USER = "mqtt_user"
        const val KEY_MQTT_PASS = "mqtt_pass"
        const val KEY_MQTT_PUB = "mqtt_pub"
        const val KEY_MQTT_SUB = "mqtt_sub"
        const val KEY_BOUND = "bound"
        const val KEY_MANUAL_WS = "manual_ws"
        const val KEY_MANUAL_TOKEN = "manual_token"
        const val KEY_WAKE_MODE = "wake_mode"
        const val KEY_WAKE_KEYWORD = "wake_keyword"
        const val KEY_WAKE_PPN = "wake_ppn"
        const val KEY_PORCUPINE_KEY = "porcupine_key"
        const val KEY_MUTE = "mute_tts"
        const val KEY_AUTO_CONTINUE = "auto_continue"
        const val KEY_SAVE_HISTORY = "save_history"
        const val KEY_THEME = "theme"
        const val KEY_INPUT_MODE = "input_mode"
        const val KEY_BOARD = "board_type"
        const val KEY_VAD_SENS = "vad_sensitivity"
    }
}
