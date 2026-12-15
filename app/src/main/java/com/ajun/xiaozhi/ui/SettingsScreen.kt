package com.ajun.xiaozhi.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ajun.xiaozhi.BuildConfig
import com.ajun.xiaozhi.audio.WakeWordDetector
import com.ajun.xiaozhi.data.AppSettings
import com.ajun.xiaozhi.data.DiagLog
import com.ajun.xiaozhi.data.InputMode
import com.ajun.xiaozhi.data.ThemeMode
import com.ajun.xiaozhi.data.WakeMode
import com.ajun.xiaozhi.viewmodel.AssistantViewModel
import com.ajun.xiaozhi.viewmodel.ChatUiState
import java.io.File

@Composable
fun SettingsScreen(
    vm: AssistantViewModel,
    settings: AppSettings,
    ui: ChatUiState,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var editOta by remember { mutableStateOf(false) }
    var editKey by remember { mutableStateOf(false) }
    var editKeyword by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmVendorMac by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var showDiag by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val ppnPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val target = File(context.filesDir, "wake_word.ppn")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                vm.setWakePpnPath(target.absolutePath)
                message = "唤醒词模型已导入"
            }.onFailure { message = "导入失败：${it.message}" }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Text(
                text = "设置",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // 设备身份有问题时，直接顶在页面最上面，别藏在二级页面里
            if (AppSettings.isLocalMac(settings.deviceId)) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.32f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = "设备身份没有被服务端识别",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "当前上报的 MAC 是 ${settings.deviceId}（本地管理地址）。" +
                                "小智控制台不会为这类地址登记设备，所以「主题设计」里一直显示设备离线。" +
                                "换成 ESP32 厂商地址并按提示重新绑定后就会正常。",
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            onClick = { confirmVendorMac = true },
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("立即修复设备身份 →", fontSize = 13.5.sp)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            // ---------------- 账号与服务器
            SectionTitle("账号与服务器")

            Card {
                ClickRow(
                    title = "OTA 配置地址",
                    subtitle = settings.otaUrl,
                    onClick = { editOta = true }
                )
                Divider()
                ClickRow(
                    title = "设备 ID",
                    subtitle = settings.deviceId,
                    onClick = {
                        clipboard.setText(AnnotatedString(settings.deviceId))
                        message = "设备 ID 已复制"
                    }
                )
                Divider()
                ClickRow(
                    title = "重新获取连接配置",
                    subtitle = "服务器拒绝连接 / 令牌失效时点这里",
                    onClick = {
                        vm.refreshConnection { ok ->
                            message = if (ok) {
                                "配置已更新，现在可以说话试试"
                            } else {
                                "服务器还没下发有效令牌。请确认这台设备已在小智控制台绑定，并稍等 10 秒再试"
                            }
                        }
                    }
                )
                Divider()
                ClickRow(
                    title = "重新绑定设备",
                    subtitle = "会生成新的设备 ID，需要去小智控制台重新输入激活码",
                    onClick = { confirmReset = true }
                )
            }

            // ---------------- 唤醒
            SectionTitle("语音唤醒")

            Card {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "唤醒方式",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.wakeMode == WakeMode.VAD,
                            onClick = { vm.setWakeMode(WakeMode.VAD) },
                            label = { Text("免唤醒", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = settings.wakeMode == WakeMode.KEYWORD,
                            onClick = { vm.setWakeMode(WakeMode.KEYWORD) },
                            label = { Text("唤醒词", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = settings.wakeMode == WakeMode.OFF,
                            onClick = { vm.setWakeMode(WakeMode.OFF) },
                            label = { Text("关闭", fontSize = 12.sp) }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = when (settings.wakeMode) {
                            WakeMode.VAD -> "检测到你开口说话就自动开始，不需要任何额外配置。"
                            WakeMode.KEYWORD -> "只有听到唤醒词才响应，误触发少。需要填写 Picovoice AccessKey。"
                            WakeMode.OFF -> "只能用按钮或键盘开始对话。"
                        },
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (settings.wakeMode == WakeMode.VAD) {
                    Divider()
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("灵敏度", fontSize = 14.sp)
                            Text(
                                text = "${(settings.vadSensitivity * 100).toInt()}%",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Slider(
                            value = settings.vadSensitivity,
                            onValueChange = { vm.setVadSensitivity(it) },
                            valueRange = 0f..1f
                        )
                        Text(
                            text = "环境嘈杂、说话声小时调高；经常被杂音误触发就调低。",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (settings.wakeMode == WakeMode.KEYWORD) {
                    Divider()
                    ClickRow(
                        title = "唤醒词",
                        subtitle = settings.wakeKeyword.lowercase().replace('_', ' '),
                        onClick = { editKeyword = true }
                    )
                    Divider()
                    ClickRow(
                        title = "Picovoice AccessKey",
                        subtitle = if (settings.porcupineKey.isBlank()) "未填写（必填）" else "已填写",
                        onClick = { editKey = true }
                    )
                    Divider()
                    ClickRow(
                        title = "自定义唤醒词模型（.ppn）",
                        subtitle = if (settings.wakePpnPath.isBlank()) "未导入，使用内置英文唤醒词"
                        else File(settings.wakePpnPath).name,
                        onClick = { ppnPicker.launch(arrayOf("*/*")) }
                    )
                    Divider()
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = when {
                                ui.wakeError != null -> "⚠️ ${ui.wakeError}"
                                ui.wakeActive -> "✅ 唤醒词引擎已在后台待命"
                                else -> "唤醒词引擎未启动"
                            },
                            fontSize = 12.sp,
                            color = if (ui.wakeError != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "内置唤醒词是英文的（如 jarvis）。想要「你好小智」这种中文唤醒词，需要去 Picovoice 控制台免费训练一个 .ppn 模型再导入。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // ---------------- 语音与交互
            SectionTitle("语音与交互")

            Card {
                SwitchRow(
                    title = "静音模式",
                    subtitle = "只显示文字，不播放语音",
                    checked = settings.muteTts,
                    onChange = { vm.setMute(it) }
                )
                Divider()
                SwitchRow(
                    title = "自动续聊",
                    subtitle = "回答结束后自动继续听你说话，像打电话一样",
                    checked = settings.autoContinue,
                    onChange = { vm.setAutoContinue(it) }
                )
                Divider()
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("说话按钮", fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.inputMode == InputMode.HOLD,
                            onClick = { vm.setInputMode(InputMode.HOLD) },
                            label = { Text("按住说话", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = settings.inputMode == InputMode.TAP,
                            onClick = { vm.setInputMode(InputMode.TAP) },
                            label = { Text("点一下开始/结束", fontSize = 12.sp) }
                        )
                    }
                }
            }

            // ---------------- 外观
            SectionTitle("外观")

            Card {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("主题", fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.theme == ThemeMode.SYSTEM,
                            onClick = { vm.setTheme(ThemeMode.SYSTEM) },
                            label = { Text("跟随系统", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = settings.theme == ThemeMode.LIGHT,
                            onClick = { vm.setTheme(ThemeMode.LIGHT) },
                            label = { Text("浅色", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = settings.theme == ThemeMode.DARK,
                            onClick = { vm.setTheme(ThemeMode.DARK) },
                            label = { Text("深色", fontSize = 12.sp) }
                        )
                    }
                }
            }

            // ---------------- 设备形象
            SectionTitle("设备形象")

            Card {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("上报的板型", fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "控制台是按「板型」判断设备有没有屏幕的：选带屏的板型，控制台才会出现" +
                            "「主题配置 → 自定义」，可以配表情集合、字体、聊天背景。改完记得回上一层" +
                            "「重新获取连接配置」刷新一次。",
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    AppSettings.BOARDS.forEach { b ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = settings.boardType == b.type,
                                onClick = { vm.setBoardType(b.type) },
                                label = { Text(b.name, fontSize = 12.sp) }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = b.type,
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }

            // ---------------- 设备身份
            SectionTitle("设备身份")

            Card {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("上报的 MAC 地址", fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        settings.deviceId.ifBlank { "（未生成）" },
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(Modifier.height(6.dp))
                    val localMac = AppSettings.isLocalMac(settings.deviceId)
                    Text(
                        if (localMac) {
                            "当前是随机生成的本地管理地址（02 开头）。小智服务端不把它当真实设备：" +
                                "控制台设备列表里看不到它、一直显示离线，所以也没法自定义主题。" +
                                "换成 ESP32 厂商地址后就能正常识别，但需要重新绑定一次。"
                        } else {
                            "已是 ESP32 厂商地址，控制台可以正常识别这台设备（能显示在线、能自定义主题）。"
                        },
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = if (localMac) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (localMac) {
                        TextButton(onClick = { confirmVendorMac = true }) {
                            Text("换成 ESP32 厂商地址（需重新绑定）")
                        }
                    }
                }
            }

            // ---------------- 数据
            SectionTitle("对话数据")

            Card {
                SwitchRow(
                    title = "保存对话历史",
                    subtitle = "只存在手机本地，不上传",
                    checked = settings.saveHistory,
                    onChange = { vm.setSaveHistory(it) }
                )
                Divider()
                ClickRow(
                    title = "导出对话",
                    subtitle = "复制全部对话到剪贴板",
                    onClick = {
                        val text = vm.exportHistory()
                        if (text.isBlank()) message = "还没有对话可以导出" else {
                            clipboard.setText(AnnotatedString(text))
                            message = "对话已复制到剪贴板"
                        }
                    }
                )
                Divider()
                ClickRow(
                    title = "清空对话",
                    subtitle = "删除本机保存的全部记录",
                    onClick = { confirmClear = true }
                )
            }

            // ---------------- 诊断
            SectionTitle("连接诊断")

            Card {
                ClickRow(
                    title = "服务器连接",
                    subtitle = if (ui.connected) "已连接" else "未连接（说话时会自动连接）",
                    onClick = {}
                )
                Divider()
                ClickRow(
                    title = "网络自检",
                    subtitle = "依次检查 DNS / HTTPS / OTA 接口",
                    onClick = { vm.runSelfCheck() }
                )
                Divider()
                ClickRow(
                    title = "查看诊断日志",
                    subtitle = "连接失败时把这里的内容发我就能定位问题",
                    onClick = { showDiag = true }
                )
                Divider()
                ClickRow(
                    title = "断开当前连接",
                    subtitle = "下次说话时重新建立连接",
                    onClick = {
                        vm.disconnect()
                        message = "已断开，下次说话会重新连接"
                    }
                )
            }

            // ---------------- 关于
            SectionTitle("关于")

            Card {
                ClickRow(
                    title = "版本",
                    subtitle = "v${BuildConfig.VERSION_NAME}",
                    onClick = {}
                )
                Divider()
                ClickRow(
                    title = "项目地址",
                    subtitle = "github.com/ajun0719/XiaoZhiAiByAJun",
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://github.com/ajun0719/XiaoZhiAiByAJun")
                                )
                            )
                        }
                    }
                )
                Divider()
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "隐私说明",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "所有配置（设备 ID、令牌、唤醒词 Key）都保存在本机，App 不含任何硬编码密钥。语音只发给你配置的小智服务端，没有其他第三方统计。",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(30.dp))
        }
    }

    if (editOta) {
        EditDialog(
            title = "OTA 配置地址",
            initial = settings.otaUrl,
            hint = "https://api.tenclass.net/xiaozhi/ota/",
            onDismiss = { editOta = false },
            onConfirm = {
                vm.setOtaUrl(it)
                editOta = false
            }
        )
    }

    if (editKey) {
        EditDialog(
            title = "Picovoice AccessKey",
            initial = settings.porcupineKey,
            hint = "在 console.picovoice.ai 免费申请",
            onDismiss = { editKey = false },
            onConfirm = {
                vm.setPorcupineKey(it)
                editKey = false
            }
        )
    }

    if (editKeyword) {
        KeywordPickerDialog(
            current = settings.wakeKeyword,
            onDismiss = { editKeyword = false },
            onPick = {
                vm.setWakeKeyword(it)
                editKeyword = false
            }
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("重新绑定设备？") },
            text = { Text("会生成新的设备 ID 和客户端标识，你需要重新获取激活码并在小智控制台绑定。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.resetIdentity()
                    confirmReset = false
                    onBack()
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } }
        )
    }

    if (confirmVendorMac) {
        AlertDialog(
            onDismissRequest = { confirmVendorMac = false },
            title = { Text("换成 ESP32 厂商地址？") },
            text = {
                Text(
                    "会生成一个新的 ESP32 风格 MAC 地址，设备身份随之改变，" +
                        "需要在小智控制台重新绑定一次（输入新的 6 位激活码）。" +
                        "本机对话记录不受影响。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmVendorMac = false
                    vm.useVendorMac()
                    onBack()
                }) { Text("确认更换") }
            },
            dismissButton = { TextButton(onClick = { confirmVendorMac = false }) { Text("取消") } }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空对话记录？") },
            text = { Text("本机保存的对话会被删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearHistory()
                    confirmClear = false
                    message = "已清空"
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } }
        )
    }

    val netCheck by vm.selfCheck.collectAsState()
    if (netCheck != null) {
        AlertDialog(
            onDismissRequest = { vm.clearSelfCheck() },
            title = { Text("网络自检") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = netCheck.orEmpty().joinToString("\n\n"),
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(netCheck.orEmpty().joinToString("\n\n")))
                    message = "自检结果已复制"
                }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = { vm.clearSelfCheck() }) { Text("关闭") }
            }
        )
    }

    if (showDiag) {
        val log by DiagLog.text.collectAsState()
        AlertDialog(
            onDismissRequest = { showDiag = false },
            title = { Text("诊断日志") },
            text = {
                Column {
                    Text(
                        text = "不含音频与对话正文，可放心发送。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = log.ifBlank { vm.diagText() },
                            fontSize = 10.5.sp,
                            lineHeight = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(vm.diagText()))
                    message = "诊断日志已复制"
                }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = {
                    vm.clearDiag()
                    showDiag = false
                }) { Text("清空并关闭") }
            }
        )
    }

    if (message != null) {
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text("好") } },
            text = { Text(message.orEmpty()) }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp)
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column { content() }
    }
}

@Composable
private fun Divider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp)
            .height(0.6.dp)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
    )
}

@Composable
private fun ClickRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun EditDialog(
    title: String,
    initial: String,
    hint: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                placeholder = { Text(hint, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.trim()) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun KeywordPickerDialog(
    current: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择内置唤醒词") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "这些是 Picovoice 免费提供的英文唤醒词，不需要训练。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                WakeWordDetector.BUILTIN_KEYWORDS.forEach { kw ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(kw) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .background(
                                    if (kw == current) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                                    RoundedCornerShape(8.dp)
                                )
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = kw.lowercase().replace('_', ' '),
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
