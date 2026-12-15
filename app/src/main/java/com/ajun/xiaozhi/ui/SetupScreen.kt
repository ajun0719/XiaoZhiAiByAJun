package com.ajun.xiaozhi.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ajun.xiaozhi.data.AppSettings
import com.ajun.xiaozhi.viewmodel.BindUiState

private const val CONSOLE_URL = "https://xiaozhi.me/"

@Composable
fun SetupScreen(
    bind: BindUiState,
    settings: AppSettings,
    selfCheck: List<String>?,
    onRunSelfCheck: () -> Unit,
    onDismissSelfCheck: () -> Unit,
    onStartActivation: () -> Unit,
    onEnterApp: () -> Unit,
    onSaveOta: (String) -> Unit,
    onSaveManual: (String, String) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showAdvanced by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp)
    ) {
        Spacer(Modifier.height(38.dp))

        Box(
            modifier = Modifier
                .size(72.dp)
                .background(
                    brush = Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.tertiary
                        )
                    ),
                    shape = RoundedCornerShape(22.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Text("智", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "先绑定你的小智账号",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "小智是按「设备」接入的，需要先把这台手机绑定到你的小智账号下，绑定一次就好。",
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(26.dp))

        StepCard(
            index = "1",
            title = "注册并登录小智控制台",
            subtitle = "用浏览器打开 xiaozhi.me，微信或手机号登录即可"
        ) {
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CONSOLE_URL)))
                    }
                },
                shape = RoundedCornerShape(12.dp)
            ) { Text("打开 xiaozhi.me") }
        }

        Spacer(Modifier.height(12.dp))

        StepCard(
            index = "2",
            title = "获取 6 位激活码",
            subtitle = "点下面的按钮，App 会向小智服务器申请一个激活码"
        ) {
            Column {
                Button(
                    onClick = onStartActivation,
                    enabled = !bind.loading,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    if (bind.loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (bind.code == null) "获取激活码" else "重新获取")
                }

                val code = bind.code
                if (code != null) {
                    Spacer(Modifier.height(14.dp))
                    CodeDisplay(
                        code = code,
                        onClick = {
                            clipboard.setText(AnnotatedString(code))
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "点一下可以复制",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        StepCard(
            index = "3",
            title = "在控制台输入激活码",
            subtitle = "登录 xiaozhi.me → 进入控制台 → 添加设备 → 输入上面的 6 位数字"
        ) {
            Column {
                if (bind.status.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (bind.bound) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(6.dp))
                        } else if (!bind.loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = bind.status,
                            fontSize = 13.sp,
                            color = if (bind.bound) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                val err = bind.error
                if (err != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = err,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (bind.bound) {
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onEnterApp,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("开始聊天") }
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        TextButton(
            onClick = { showAdvanced = true },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text(
                text = "高级：使用自建服务器 / 手动填地址",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = "当前 OTA 地址：${settings.otaUrl}",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onRunSelfCheck,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text(
                text = "网络自检（连不上时先点这里）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(Modifier.height(20.dp))
    }

    if (selfCheck != null) {
        AlertDialog(
            onDismissRequest = onDismissSelfCheck,
            title = { Text("网络自检") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = selfCheck.joinToString("\n\n"),
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(selfCheck.joinToString("\n\n")))
                }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = onDismissSelfCheck) { Text("关闭") }
            }
        )
    }

    if (showAdvanced) {
        AdvancedDialog(
            settings = settings,
            onDismiss = { showAdvanced = false },
            onSaveOta = {
                onSaveOta(it)
                showAdvanced = false
            },
            onSaveManual = { url, token ->
                onSaveManual(url, token)
                showAdvanced = false
            }
        )
    }
}

@Composable
private fun StepCard(
    index: String,
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = index,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 34.dp)
            )
            Spacer(Modifier.height(12.dp))
            Box(modifier = Modifier.padding(start = 34.dp)) { content() }
        }
    }
}

@Composable
private fun CodeDisplay(code: String, onClick: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        code.forEach { c ->
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 52.dp)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        RoundedCornerShape(10.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = c.toString(),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun AdvancedDialog(
    settings: AppSettings,
    onDismiss: () -> Unit,
    onSaveOta: (String) -> Unit,
    onSaveManual: (String, String) -> Unit
) {
    var ota by remember { mutableStateOf(settings.otaUrl) }
    var ws by remember { mutableStateOf(settings.manualWsUrl) }
    var token by remember { mutableStateOf(settings.manualToken) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自建服务器") },
        text = {
            Column {
                Text(
                    text = "如果你自己部署了 xiaozhi-server，把它的 OTA 地址填到下面即可。也可以直接填 WebSocket 地址 + Token，跳过激活流程。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = ota,
                    onValueChange = { ota = it },
                    label = { Text("OTA 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = ws,
                    onValueChange = { ws = it },
                    label = { Text("WebSocket 地址（可选）") },
                    placeholder = { Text("wss://example.com/xiaozhi/v1/") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Token（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (ws.isNotBlank()) onSaveManual(ws, token) else onSaveOta(ota)
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
