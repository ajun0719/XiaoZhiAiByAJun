package com.ajun.xiaozhi.viewmodel

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ajun.xiaozhi.audio.AudioIO
import com.ajun.xiaozhi.audio.OpusCodec
import com.ajun.xiaozhi.audio.VadDetector
import com.ajun.xiaozhi.audio.WakeWordDetector
import com.ajun.xiaozhi.data.ChatHistoryStore
import com.ajun.xiaozhi.data.ChatMessage
import com.ajun.xiaozhi.data.DiagLog
import com.ajun.xiaozhi.data.Emotion
import com.ajun.xiaozhi.data.Role
import com.ajun.xiaozhi.data.SettingsStore
import com.ajun.xiaozhi.data.WakeMode
import com.ajun.xiaozhi.net.ActivateResult
import com.ajun.xiaozhi.net.OtaClient
import com.ajun.xiaozhi.net.OtaConfig
import com.ajun.xiaozhi.net.LinkProbe
import com.ajun.xiaozhi.net.MqttChannel
import com.ajun.xiaozhi.net.VoiceChannel
import com.ajun.xiaozhi.net.XiaoZhiSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Phase { IDLE, CONNECTING, LISTENING, THINKING, SPEAKING, ERROR }

data class ChatUiState(
    val phase: Phase = Phase.IDLE,
    val messages: List<ChatMessage> = emptyList(),
    val amplitude: Float = 0f,
    val muted: Boolean = false,
    val connected: Boolean = false,
    val wakeActive: Boolean = false,
    val wakeError: String? = null,
    val error: String? = null,
    /** 当前表情（服务端 llm.emotion 换算出来的字符），用于顶部"脸"和气泡头像 */
    val emotion: String = "",
    val emotionName: String = ""
)

data class BindUiState(
    val loading: Boolean = false,
    val code: String? = null,
    val message: String? = null,
    val status: String = "",
    val error: String? = null,
    val bound: Boolean = false
)

/**
 * 对话总控：把「OTA 绑定 → WebSocket → 录音 → Opus → 播放」串成一条状态机。
 */
class AssistantViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsStore = SettingsStore(app)
    private val historyStore = ChatHistoryStore(app)
    private val ota = OtaClient()
    private val audio = AudioIO(app)
    private val opus = OpusCodec()
    private val vad = VadDetector()
    private val wake = WakeWordDetector(app)

    val settings = settingsStore.state

    private val _ui = MutableStateFlow(ChatUiState())
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    private val _bind = MutableStateFlow(BindUiState())
    val bind: StateFlow<BindUiState> = _bind.asStateFlow()

    private var channel: VoiceChannel? = null
    private var pendingConnect: (() -> Unit)? = null

    /** 最近一次用户想做的事，连接失败重试时复用 */
    private var lastAction: (() -> Unit)? = null

    /** 是否已经因为“疑似鉴权失败”重试过一次，避免无限重连 */
    @Volatile
    private var authRetried = false

    private var connectJob: Job? = null
    private var handshakeJob: Job? = null


    @Volatile
    private var connecting = false

    @Volatile
    private var foreground = false

    private var sessionMode = "manual"
    private var playbackRate = VoiceChannel.SAMPLE_RATE
    private var assistantId: Long? = null
    private var lastUserText = ""
    private var nextId = System.currentTimeMillis()
    private var pollJob: Job? = null
    private var thinkJob: Job? = null

    /**
     * 发出去之后「超时没回应」时要重放的动作。
     *
     * MQTT 的 username 里带着服务端记录的出口 IP，换网络 / 时间久了就作废：
     * 现象是连接还在、发什么都没人理（必须手动点「重新获取连接配置」才好）。
     * 有了这个动作，App 可以自己刷配置 + 重连 + 重发一次。
     */
    private var pendingRetry: (() -> Unit)? = null

    /** 上次成功拿到 OTA 配置的时间，用来判断凭证是不是该换了 */
    @Volatile
    private var lastConfigAt = 0L

    /** 多久之后建连前主动刷一次配置（凭证带出口 IP，容易过期） */
    private val configTtlMs = 15_000L

    /** 发出请求后等多久还没回应就判定"凭证可能失效"，自动刷新重试 */
    private val replyTimeoutMs = 12_000L

    /** 本轮 TTS 收到的音频帧数 / 解码失败次数（诊断用） */
    @Volatile
    private var ttsFrames = 0
    @Volatile
    private var decodeFails = 0

    /** 当前情绪（服务端 llm.emotion 下发），给下一条回答配上表情 */
    private var pendingEmotion = ""
    private var pendingEmoji = ""
    private var lastEmotionLogged = ""

    init {
        val s = settingsStore.current
        audio.muted = s.muteTts
        _ui.update {
            it.copy(
                messages = if (s.saveHistory) historyStore.load() else emptyList(),
                muted = s.muteTts
            )
        }
        viewModelScope.launch {
            settingsStore.state.collect { st ->
                audio.muted = st.muteTts
                _ui.update { it.copy(muted = st.muteTts) }
            }
        }
    }

    // ---------------------------------------------------------------- 权限 / 生命周期

    fun hasMicPermission(): Boolean = ContextCompat.checkSelfPermission(
        getApplication(), Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    fun onEnterForeground() {
        foreground = true
        if (settingsStore.current.bound && _ui.value.phase == Phase.IDLE) {
            startIdleWake()
        }
    }

    fun onLeaveForeground() {
        foreground = false
        stopIdleWake()
        stopMic()
        audio.stopPlayback()
        if (_ui.value.phase != Phase.IDLE) setPhase(Phase.IDLE)
    }

    // ---------------------------------------------------------------- 绑定 / 激活

    fun startActivation() {
        pollJob?.cancel()
        _bind.update {
            it.copy(loading = true, error = null, status = "正在向小智服务器申请激活码…", bound = false)
        }
        viewModelScope.launch {
            val st = settingsStore.current
            ota.fetchConfig(st)
                .onSuccess { cfg ->
                    when {
                        cfg.needsActivation -> {
                            _bind.update {
                                it.copy(
                                    loading = false,
                                    code = cfg.activationCode,
                                    message = cfg.activationMessage,
                                    status = "请在小智控制台输入下面的 6 位激活码"
                                )
                            }
                            pollActivation()
                        }

                        cfg.usable -> {
                            saveConfig(cfg)
                            authRetried = false
                            _bind.update {
                                it.copy(
                                    loading = false,
                                    bound = true,
                                    status = "这台设备已经绑定过了"
                                )
                            }
                        }

                        else -> _bind.update {
                            it.copy(loading = false, error = "服务器没有返回激活信息，请检查 OTA 地址是否正确")
                        }
                    }
                }
                .onFailure {
                    _bind.update {
                        it.copy(loading = false, error = it.message ?: "无法连接 OTA 服务器")
                    }
                }
        }
    }

    private fun pollActivation() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            repeat(100) {
                delay(3000)
                when (ota.activate(settingsStore.current)) {
                    ActivateResult.Bound -> {
                        _bind.update { it.copy(status = "绑定成功，正在获取连接配置…") }
                        val cfg = awaitUsableConfig()
                        if (cfg?.usable == true) {
                            saveConfig(cfg)
                            authRetried = false
                            _bind.update {
                                it.copy(bound = true, status = "绑定成功，可以开始对话了")
                            }
                            DiagLog.add("BIND", "绑定完成，语音地址=${cfg.wsUrl}")
                        } else if (cfg?.needsActivation == true) {
                            // 服务器还在要激活码，说明控制台里填的可能不是这台设备的码
                            _bind.update {
                                it.copy(
                                    bound = false,
                                    code = cfg.activationCode,
                                    status = "服务器仍在等激活码（${cfg.activationCode}），说明这台设备还没绑定成功，请重新输入"
                                )
                            }
                        } else {
                            _bind.update {
                                it.copy(
                                    bound = true,
                                    status = "已确认绑定，但没取到语音地址，请点「重新获取」再试"
                                )
                            }
                        }
                        return@launch
                    }

                    ActivateResult.Pending -> _bind.update {
                        it.copy(status = "等待你在小智控制台完成绑定…")
                    }

                    ActivateResult.Expired -> {
                        _bind.update {
                            it.copy(
                                loading = false,
                                code = null,
                                status = "激活码已过期，请点「重新获取激活码」"
                            )
                        }
                        return@launch
                    }

                    is ActivateResult.Failed -> Unit
                }
            }
            _bind.update { it.copy(status = "激活码已超时，请重新获取") }
        }
    }

    /** 重新拉一次 OTA 配置（令牌过期 / 换了服务器时用） */
    fun refreshConnection(onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            closeSocket()
            authRetried = false
            val cfg = awaitUsableConfig(attempts = 4, gapMs = 1200)
            if (cfg?.usable == true) {
                saveConfig(cfg)
                DiagLog.add("BIND", "手动刷新配置成功，地址=${cfg.wsUrl}")
                onDone(true)
            } else {
                DiagLog.add("BIND", "手动刷新配置失败：服务器没给可用配置")
                onDone(false)
            }
        }
    }

    fun resetIdentity() {
        closeSocket()
        settingsStore.resetIdentity()
        _bind.update { BindUiState() }
        _ui.update { it.copy(connected = false) }
    }

    fun dismissBindError() = _bind.update { it.copy(error = null) }

    /**
     * 把随机本地 MAC（02:xx:…）换成乐鑫厂商 MAC。
     *
     * 实测服务端对本地管理地址不做设备登记：不给激活码、控制台设备列表里也没有
     * 这台设备（永远显示离线、无法自定义主题）。换成厂商 OUI 后 OTA 立刻下发
     * 激活码，控制台就能识别 → 绑定 → 在线 → 开放「主题配置」。
     * 代价是身份变了，必须重新绑定一次。
     */
    fun useVendorMac() {
        closeSocket()
        settingsStore.switchToVendorMac()
        _ui.update { it.copy(connected = false) }
        DiagLog.add("BIND", "设备 MAC 已换为厂商地址 ${settingsStore.current.deviceId}，等待重新绑定")
        startActivation()
    }

    // ---------------------------------------------------------------- 对话

    fun startVoice(mode: String = "manual") {
        if (!hasMicPermission()) {
            _ui.update { it.copy(error = "需要麦克风权限才能说话") }
            return
        }
        val s = settingsStore.current
        if (!s.bound && !s.hasMqtt && s.manualWsUrl.isBlank()) {
            _ui.update { it.copy(error = "还没有绑定设备，请先完成激活") }
            return
        }
        sessionMode = mode
        vad.reset()
        // 语音模式没法"重发"（声音已经过去了），超时后只提示再说一次
        pendingRetry = null
        ensureConnected {
            channel?.startListening(mode)
            beginSessionCapture()
            setPhase(Phase.LISTENING)
        }
    }

    fun stopVoice() {
        if (_ui.value.phase != Phase.LISTENING) return
        channel?.stopListening()
        stopMic()
        setPhase(Phase.THINKING)
    }

    fun sendText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        lastUserText = text
        appendMessage(Role.USER, text)
        sessionMode = "manual"
        val fire = {
            channel?.sendText(text)
            setPhase(Phase.THINKING)
        }
        // 超时后可以原样再发一次（不会重复上屏）
        pendingRetry = fire
        ensureConnected(fire)
    }

    /** 打断当前回答 */
    fun interrupt() {
        channel?.abort()
        audio.stopPlayback()
        assistantId = null
        val s = settingsStore.current
        if (s.autoContinue && sessionMode == "auto") {
            resumeListening()
        } else {
            finishSession()
        }
    }

    fun toggleMute() {
        val next = !settingsStore.current.muteTts
        settingsStore.setMuteTts(next)
        audio.muted = next
        if (next) audio.stopPlayback()
        _ui.update { it.copy(muted = next) }
    }

    fun setMute(muted: Boolean) {
        settingsStore.setMuteTts(muted)
        audio.muted = muted
        if (muted) audio.stopPlayback()
        _ui.update { it.copy(muted = muted) }
    }

    fun clearError() = _ui.update { it.copy(error = null) }

    fun diagText(): String = DiagLog.dump()

    fun clearDiag() = DiagLog.clear()

    // ---------------------------------------------------------------- 网络自检

    private val _selfCheck = MutableStateFlow<List<String>?>(null)
    val selfCheck: StateFlow<List<String>?> = _selfCheck.asStateFlow()

    fun runSelfCheck() {
        _selfCheck.value = listOf("正在检查…")
        viewModelScope.launch {
            val lines = runCatching { ota.selfCheck(settingsStore.current) }
                .getOrElse { listOf("检查失败：" + (it.message ?: it.toString())) }
                .toMutableList()

            // 第 5 步：先刷一次配置（MQTT 凭证和请求 IP 绑定，旧的可能已失效），再真的建一次链路
            val st = settingsStore.current
            val transport0 = transportName(st)
            if (transport0 != null) {
                val fresh = ota.fetchConfig(st).getOrNull()
                if (fresh != null && fresh.usable) saveConfig(fresh)
            }

            val st2 = settingsStore.current
            val transport = transportName(st2)
            if (transport == null) {
                lines += "⑤ 语音链路：还没有可用配置，请先完成绑定"
            } else {
                lines += "⑤ 正在测试 $transport 链路…"
                _selfCheck.value = lines
                val r = LinkProbe.run(transport) { l -> buildChannel(st2, l)!! }
                lines.removeAt(lines.lastIndex)
                lines += "⑤ 语音链路（$transport）\n" +
                    r.describe().lines().joinToString("\n") { "   $it" }
                DiagLog.add("PROBE", r.describe().replace("\n", " "))
            }
            _selfCheck.value = lines
        }
    }

    fun clearSelfCheck() {
        _selfCheck.value = null
    }

    /** 主动断开，下次说话时重连 */
    fun disconnect() {
        closeSocket()
        if (_ui.value.phase != Phase.IDLE) setPhase(Phase.IDLE)
        _ui.update { it.copy(error = null) }
    }

    fun clearHistory() {
        historyStore.clear()
        _ui.update { it.copy(messages = emptyList()) }
    }

    fun exportHistory(): String = historyStore.exportText(_ui.value.messages)

    fun refreshWake() {
        if (!foreground) return
        stopIdleWake()
        if (_ui.value.phase == Phase.IDLE) startIdleWake()
    }

    // ---------------------------------------------------------------- 设置项

    fun setOtaUrl(url: String) {
        settingsStore.setOtaUrl(url)
        closeSocket()
    }

    fun setManualWs(url: String, token: String) {
        settingsStore.setManualWs(url, token)
        if (url.isNotBlank()) settingsStore.setBound(true)
        closeSocket()
    }

    fun setWakeMode(mode: WakeMode) {
        settingsStore.setWakeMode(mode)
        if (_ui.value.phase == Phase.IDLE) {
            stopIdleWake()
            if (foreground) startIdleWake()
        }
    }

    fun setWakeKeyword(keyword: String) {
        settingsStore.setWakeKeyword(keyword)
        if (settingsStore.current.wakeMode == WakeMode.KEYWORD) refreshWake()
    }

    fun setWakePpnPath(path: String) {
        settingsStore.setWakePpnPath(path)
        if (settingsStore.current.wakeMode == WakeMode.KEYWORD) refreshWake()
    }

    fun setPorcupineKey(key: String) {
        settingsStore.setPorcupineKey(key)
        if (settingsStore.current.wakeMode == WakeMode.KEYWORD) refreshWake()
    }

    fun setAutoContinue(v: Boolean) = settingsStore.setAutoContinue(v)

    fun setSaveHistory(v: Boolean) = settingsStore.setSaveHistory(v)

    fun setTheme(mode: com.ajun.xiaozhi.data.ThemeMode) = settingsStore.setTheme(mode)

    fun setInputMode(mode: com.ajun.xiaozhi.data.InputMode) = settingsStore.setInputMode(mode)

    fun setVadSensitivity(v: Float) = settingsStore.setVadSensitivity(v)

    /** 换板型：要重新走一次 OTA，让控制台看到新的设备信息 */
    fun setBoardType(type: String) {
        settingsStore.setBoardType(type)
        closeSocket()
    }

    // ---------------------------------------------------------------- 连接

    /**
     * 按当前配置挑一条链路：
     *  - 有 MQTT 凭证 → MqttChannel（官方现行链路）
     *  - 否则回退 WebSocket（自建服务器 / 手动配置）
     */
    private fun transportName(st: com.ajun.xiaozhi.data.AppSettings): String? = when {
        st.hasMqtt -> "MQTT"
        st.manualWsUrl.isNotBlank() || st.wsUrl.isNotBlank() -> "WebSocket"
        else -> null
    }

    private fun buildChannel(
        st: com.ajun.xiaozhi.data.AppSettings,
        listener: VoiceChannel.Listener
    ): VoiceChannel? {
        if (st.hasMqtt) {
            return MqttChannel(
                endpoint = st.mqttEndpoint,
                clientId = st.mqttClientId,
                username = st.mqttUsername,
                password = st.mqttPassword,
                publishTopic = st.mqttPublishTopic,
                subscribeTopic = st.mqttSubscribeTopic,
                deviceId = st.deviceId,
                listener = listener
            )
        }
        val url = st.manualWsUrl.ifBlank { st.wsUrl }
        if (url.isBlank()) return null
        val token = if (st.manualWsUrl.isNotBlank()) st.manualToken else st.token
        return XiaoZhiSocket(st.deviceId, st.clientId, url, token, listener)
    }

    private fun ensureConnected(then: () -> Unit) {
        val s = channel
        // 只有「握手完成 + 最近真的收到过服务端报文」才算可复用。
        // 只看 isOpen 是不够的：服务端回收连接后本地状态还是 open，消息发出去没人理，
        // 表现就是「不点刷新配置就没反应」。
        if (s != null && s.isOpen && s.isAlive) {
            then()
            return
        }
        if (s != null && s.isOpen && !s.isAlive) {
            DiagLog.add("CONN", "连接看似正常但其实已失效（长时间没收到服务端报文），重连")
            runCatching { s.close() }
            channel = null
        }
        lastAction = then
        if (connecting) {
            pendingConnect = then
            return
        }

        // MQTT 长连接还在：只重新开一条音频通道，省掉 TLS + MQTT 重连的两秒
        if (s != null && s.reusable) {
            connecting = true
            setPhase(Phase.CONNECTING)
            channel = s
            pendingConnect = then
            DiagLog.add("CONN", "复用长连接，重新握手")
            s.connect()
            startHandshakeWatchdog()
            return
        }

        connecting = true
        setPhase(Phase.CONNECTING)
        runCatching { channel?.close() }
        channel = null
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            // 本地什么都没有 → 必须先要配置；本地有但已经放了很久 → 也刷一次。
            // 原因：MQTT 的 username 是 base64({"ip": 出口IP, "c": 0})，换网络/放久了就废，
            // 表现就是"连着但没人理"，只有手动刷配置才恢复。
            val st0 = settingsStore.current
            val nothing = !st0.hasMqtt && st0.manualWsUrl.isBlank() && st0.wsUrl.isBlank()
            val stale = System.currentTimeMillis() - lastConfigAt > configTtlMs
            if (nothing || (stale && st0.manualWsUrl.isBlank())) {
                DiagLog.add("CONN", if (nothing) "本地没有配置，先取一次" else "配置可能过期，建连前刷新")
                val cfg = awaitUsableConfig(attempts = if (nothing) 3 else 1, gapMs = 1000)
                if (cfg != null && cfg.usable) saveConfig(cfg)
            }

            val st = settingsStore.current
            val name = transportName(st)
            val ch = buildChannel(st, socketListener)
            if (name == null || ch == null) {
                connecting = false
                pendingConnect = null
                DiagLog.add("CONN", "没有可用凭证，放弃连接")
                _ui.update {
                    it.copy(
                        phase = Phase.IDLE,
                        connected = false,
                        error = "还没拿到连接配置。请到「设置 → 重新获取连接配置」重试；" +
                            "若仍失败，请点「网络自检」把结果发我。"
                    )
                }
                if (foreground) startIdleWake()
                return@launch
            }
            DiagLog.add("CONN", "使用 $name 链路")
            channel = ch
            pendingConnect = then
            ch.connect()
            startHandshakeWatchdog()
        }
    }

    /** 把 OTA 返回的一整套配置存下来（WebSocket + MQTT） */
    private fun saveConfig(cfg: OtaConfig) {
        lastConfigAt = System.currentTimeMillis()
        settingsStore.setServerConfig(
            wsUrl = cfg.wsUrl.orEmpty(),
            token = cfg.effectiveToken.orEmpty(),
            mqttEndpoint = cfg.mqttEndpoint.orEmpty(),
            mqttClientId = cfg.mqttClientId.orEmpty(),
            mqttUsername = cfg.mqttUsername.orEmpty(),
            mqttPassword = cfg.mqttPassword.orEmpty(),
            mqttPublishTopic = cfg.mqttPublishTopic.orEmpty(),
            mqttSubscribeTopic = cfg.mqttSubscribeTopic.orEmpty(),
            bound = true
        )
    }

    /** 反复向 OTA 要配置，直到服务器不再要求激活（刚绑定时有延迟） */
    private suspend fun awaitUsableConfig(attempts: Int = 6, gapMs: Long = 1500): OtaConfig? {
        var last: OtaConfig? = null
        repeat(attempts) { i ->
            val cfg = ota.fetchConfig(settingsStore.current).getOrNull()
            if (cfg != null) {
                last = cfg
                if (cfg.usable) return cfg
            } else {
                DiagLog.add("OTA", "第 ${i + 1} 次取配置失败")
            }
            if (i < attempts - 1) delay(gapMs)
        }
        if (last != null) {
            DiagLog.add(
                "OTA",
                "配置不可用：url=${last.wsUrl ?: "-"} token=${OtaClient.mask(last.token ?: "")} " +
                    "activation=${last.activationCode ?: "-"}"
            )
        }
        return last
    }

    /** 连上后 8 秒内没等到服务端 hello 就判定失败，避免界面一直卡在“连接中” */
    private fun startHandshakeWatchdog() {
        handshakeJob?.cancel()
        handshakeJob = viewModelScope.launch {
            delay(8000)
            val s = channel
            if (s != null && !s.isOpen) {
                DiagLog.add("CONN", "握手超时（8s 内没有收到服务端 hello）")
                runCatching { s.close() }
                channel = null
                connecting = false
                pendingConnect = null
                _ui.update {
                    it.copy(
                        phase = Phase.IDLE,
                        connected = false,
                        error = "服务器没有回应握手。请检查网络，或到设置里重新获取连接配置。"
                    )
                }
                if (foreground) startIdleWake()
            }
        }
    }

    private fun closeSocket() {
        handshakeJob?.cancel()
        connectJob?.cancel()
        channel?.close()
        channel = null
        connecting = false
        pendingConnect = null
        lastAction = null
        _ui.update { it.copy(connected = false) }
    }

    private val socketListener = object : VoiceChannel.Listener {

        override fun onOpen() = Unit

        override fun onHello(sessionId: String, sampleRate: Int, frameDurationMs: Int) {
            handshakeJob?.cancel()
            playbackRate = sampleRate
            connecting = false
            authRetried = false
            _ui.update { it.copy(connected = true, error = null) }
            val action = pendingConnect
            pendingConnect = null
            action?.invoke()
        }

        override fun onStt(text: String) {
            if (text == lastUserText) return
            lastUserText = text
            appendMessage(Role.USER, text)
            setPhase(Phase.THINKING)
        }

        override fun onAssistantSentence(text: String) {
            appendAssistant(text)
        }

        override fun onTtsStart(sampleRate: Int) {
            assistantId = null
            pendingRetry = null
            stopMic()
            if (sampleRate > 0) playbackRate = sampleRate
            ttsFrames = 0
            if (!settingsStore.current.muteTts) audio.startPlayback(playbackRate)
            setPhase(Phase.SPEAKING)
        }

        override fun onTtsStop() {
            assistantId = null
            pendingRetry = null
            val s = settingsStore.current
            if (!s.muteTts) {
                val stats = channel?.audioStats().orEmpty().ifBlank { "UDP 未建立" }
                if (ttsFrames == 0) {
                    DiagLog.add("AUD", "TTS 结束但一帧音频都没收到（$stats）")
                } else {
                    DiagLog.add("AUD", "本轮共播放 $ttsFrames 帧（$stats）")
                }
            }
            if (s.muteTts) audio.stopPlayback()
            if (s.autoContinue && sessionMode == "auto") {
                viewModelScope.launch {
                    delay(if (s.muteTts) 80L else 320L)
                    if (_ui.value.phase == Phase.SPEAKING) resumeListening()
                }
            } else {
                finishSession()
            }
        }

        override fun onAudioFrame(data: ByteArray) {
            if (settingsStore.current.muteTts) return
            // 万一错过了 tts/start，收到音频就自动把播放器拉起来，别丢帧
            if (!audio.isPlaying) {
                audio.startPlayback(playbackRate)
                viewModelScope.launch(Dispatchers.Main) {
                    if (_ui.value.phase != Phase.SPEAKING) setPhase(Phase.SPEAKING)
                }
            }
            val pcm = opus.decode(data, playbackRate)
            if (pcm.isEmpty()) {
                decodeFails++
                if (decodeFails <= 3) {
                    DiagLog.add("AUD", "解码失败第 $decodeFails 帧（${data.size} 字节）")
                }
                return
            }
            ttsFrames++
            audio.enqueue(pcm)
        }

        override fun onAlert(message: String) {
            // 服务端提示（例如「文字太长」），只做提示，别塞进对话里
            _ui.update { it.copy(error = "服务端提示：$message") }
        }

        override fun onSessionEnded() {
            // 只断音频通道，链路仍在；下次说话直接重新握手
            val wasWaiting = _ui.value.phase == Phase.THINKING
            stopMic()
            if (_ui.value.phase != Phase.IDLE) setPhase(Phase.IDLE)
            if (wasWaiting) {
                _ui.update { it.copy(error = "这轮会话被服务端结束了（长时间没说话会这样），再问一次就好") }
            }
            if (foreground) startIdleWake()
        }

        override fun onEmotion(emotion: String, emoji: String) {
            val face = Emotion.emoji(emotion, emoji)
            pendingEmotion = emotion
            pendingEmoji = face
            if (emotion != lastEmotionLogged) {
                lastEmotionLogged = emotion
                DiagLog.add("EMO", "情绪=$emotion 表情=$face")
            }
            _ui.update { it.copy(emotion = face, emotionName = emotion) }
        }

        override fun onClosed(code: Int, reason: String, handshakeDone: Boolean, elapsedMs: Long) {
            handshakeJob?.cancel()
            connecting = false
            pendingConnect = null
            channel = null
            stopMic()
            _ui.update { it.copy(connected = false) }

            // 握手都没完成就被关闭，说明服务端不认这套凭证
            val rejected = !handshakeDone
            if (rejected) {
                val retryAction = lastAction
                if (!authRetried && retryAction != null) {
                    authRetried = true
                    DiagLog.add("CONN", "握手被拒（code=$code），刷新配置后自动重试一次")
                    viewModelScope.launch {
                        val cfg = awaitUsableConfig(attempts = 2, gapMs = 800)
                        if (cfg != null && cfg.usable) saveConfig(cfg)
                        delay(400)
                        if (_ui.value.phase == Phase.IDLE || _ui.value.phase == Phase.CONNECTING) {
                            ensureConnected(retryAction)
                        }
                    }
                    return
                }
                _ui.update {
                    it.copy(
                        phase = Phase.IDLE,
                        error = "服务器握手阶段就断开了（code $code，存活 ${elapsedMs}ms）。" +
                            "已自动重试一次；请到「设置 → 网络自检」查看第⑤项结果。"
                    )
                }
            } else {
                if (_ui.value.phase != Phase.IDLE) setPhase(Phase.IDLE)
            }
            if (foreground) startIdleWake()
        }

        override fun onFailure(message: String) {
            handshakeJob?.cancel()
            connecting = false
            pendingConnect = null
            channel = null
            stopMic()
            audio.stopPlayback()
            _ui.update { it.copy(connected = false) }

            // 凭证可能因为换了网络/IP 过期，刷一次配置再重试一次
            val retryAction = lastAction
            if (!authRetried && retryAction != null) {
                authRetried = true
                DiagLog.add("CONN", "连接失败（$message），刷新配置后自动重试一次")
                viewModelScope.launch {
                    val cfg = awaitUsableConfig(attempts = 2, gapMs = 800)
                    if (cfg != null && cfg.usable) saveConfig(cfg)
                    delay(300)
                    if (_ui.value.phase == Phase.IDLE || _ui.value.phase == Phase.CONNECTING) {
                        ensureConnected(retryAction)
                    }
                }
                return
            }

            _ui.update { it.copy(phase = Phase.IDLE, error = message) }
            if (foreground) startIdleWake()
        }
    }

    // ---------------------------------------------------------------- 麦克风 / 唤醒

    private val captureListener = object : AudioIO.CaptureListener {
        override fun onFrame(pcm: ShortArray) {
            if (_ui.value.phase != Phase.LISTENING) return
            val data = opus.encode(pcm)
            if (data.isNotEmpty()) channel?.sendAudio(data)
        }

        override fun onLevel(rms: Float) {
            _ui.update { it.copy(amplitude = rms.coerceIn(0f, 1f)) }
            if (_ui.value.phase != Phase.IDLE) return
            val s = settingsStore.current
            if (s.wakeMode != WakeMode.VAD) return
            if (vad.feed(rms, 20, s.vadSensitivity)) {
                vad.reset()
                viewModelScope.launch(Dispatchers.Main) { onWakeTriggered() }
            }
        }
    }

    private fun onWakeTriggered() {
        if (_ui.value.phase != Phase.IDLE) return
        startVoice("auto")
    }

    private fun beginSessionCapture() {
        if (settingsStore.current.wakeMode == WakeMode.KEYWORD) wake.stop()
        if (!audio.isCapturing) audio.startCapture(captureListener)
    }

    private fun stopMic() {
        if (audio.isCapturing) audio.stopCapture()
        _ui.update { it.copy(amplitude = 0f) }
    }

    private fun startIdleWake() {
        if (!hasMicPermission()) return
        val st = settingsStore.current
        if (!st.bound && !st.hasMqtt && st.manualWsUrl.isBlank()) return
        when (settingsStore.current.wakeMode) {
            WakeMode.VAD -> {
                if (!audio.isCapturing) audio.startCapture(captureListener)
                _ui.update { it.copy(wakeActive = true, wakeError = null) }
            }

            WakeMode.KEYWORD -> {
                val s = settingsStore.current
                val ok = wake.start(s.porcupineKey, s.wakeKeyword, s.wakePpnPath, 0.6f) {
                    viewModelScope.launch(Dispatchers.Main) { onWakeTriggered() }
                }
                _ui.update {
                    it.copy(wakeActive = ok, wakeError = if (ok) null else wake.lastError)
                }
            }

            WakeMode.OFF -> _ui.update { it.copy(wakeActive = false, wakeError = null) }
        }
    }

    private fun stopIdleWake() {
        wake.stop()
        if (_ui.value.phase == Phase.IDLE) stopMic()
        _ui.update { it.copy(wakeActive = false) }
    }

    private fun resumeListening() {
        sessionMode = "auto"
        // 关键：必须真的告诉服务端「我开始听了」。
        // 以前这里只在本机开麦、把 phase 改成 LISTENING，服务端根本不知道客户端又进入监听，
        // 表现就是「AI 答完就停了，必须重新按一次」。
        ensureConnected {
            channel?.startListening("auto")
            beginSessionCapture()
            vad.reset()
            setPhase(Phase.LISTENING)
        }
    }

    private fun finishSession() {
        stopMic()
        setPhase(Phase.IDLE)
        if (foreground) startIdleWake()
    }

    // ---------------------------------------------------------------- 状态与消息

    private fun setPhase(p: Phase) {
        _ui.update { it.copy(phase = p) }
        thinkJob?.cancel()
        thinkJob = null
        if (p != Phase.THINKING) return
        thinkJob = viewModelScope.launch {
            delay(replyTimeoutMs)
            if (_ui.value.phase != Phase.THINKING) return@launch
            val retry = pendingRetry
            if (retry != null) {
                // 典型场景：MQTT 凭证里的出口 IP 变了，连得上但服务端不理。
                // 自动刷一次配置、重连、把刚才那句话再发一遍，用户不用手动点刷新。
                pendingRetry = null
                DiagLog.add("CONN", "${replyTimeoutMs / 1000} 秒没有回应，自动刷新配置后重发一次")
                closeSocket()
                val cfg = awaitUsableConfig(attempts = 2, gapMs = 600)
                if (cfg != null && cfg.usable) saveConfig(cfg)
                delay(150)
                // closeSocket() 只改 connected，不改 phase，这里仍然是 THINKING。
                // 之前拿 IDLE/CONNECTING 判断，条件永远不成立 → 自动重发从来没执行过，
                // 表现就是「不手动点刷新配置就一直是超时」。
                ensureConnected(retry)
                return@launch
            }
            _ui.update {
                it.copy(phase = Phase.IDLE, error = "这次没等到回应，再说一次试试")
            }
            if (foreground) startIdleWake()
        }
    }

    private fun appendMessage(role: Role, text: String) {
        val msg = ChatMessage(id = ++nextId, role = role, text = text)
        _ui.update { it.copy(messages = it.messages + msg) }
        persist()
    }

    private fun appendAssistant(text: String) {
        val id = assistantId
        if (id == null) {
            val msg = ChatMessage(
                id = ++nextId,
                role = Role.ASSISTANT,
                text = text,
                emotion = pendingEmotion.takeIf { it.isNotBlank() },
                emoji = pendingEmoji.takeIf { it.isNotBlank() }
            )
            assistantId = msg.id
            _ui.update { it.copy(messages = it.messages + msg) }
        } else {
            _ui.update { st ->
                st.copy(
                    messages = st.messages.map {
                        if (it.id == id) it.copy(text = it.text + "\n" + text) else it
                    }
                )
            }
        }
        persist()
    }

    private fun persist() {
        if (!settingsStore.current.saveHistory) return
        historyStore.save(_ui.value.messages)
    }

    override fun onCleared() {
        super.onCleared()
        pollJob?.cancel()
        connectJob?.cancel()
        handshakeJob?.cancel()
        runCatching { channel?.close() }
        wake.stop()
        audio.release()
    }
}
