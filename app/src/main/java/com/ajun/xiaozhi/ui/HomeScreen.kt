package com.ajun.xiaozhi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ajun.xiaozhi.BuildConfig
import com.ajun.xiaozhi.R
import com.ajun.xiaozhi.data.AppSettings
import com.ajun.xiaozhi.data.InputMode
import com.ajun.xiaozhi.data.WakeMode
import com.ajun.xiaozhi.ui.components.MessageBubble
import com.ajun.xiaozhi.ui.components.VoiceWaveform
import com.ajun.xiaozhi.ui.theme.SuccessGreen
import com.ajun.xiaozhi.ui.theme.WarnAmber
import com.ajun.xiaozhi.viewmodel.ChatUiState
import com.ajun.xiaozhi.viewmodel.Phase

@Composable
fun HomeScreen(
    ui: ChatUiState,
    settings: AppSettings,
    onOpenSettings: () -> Unit,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    onToggleTalk: () -> Unit,
    onInterrupt: () -> Unit,
    onSendText: (String) -> Unit,
    onToggleMute: () -> Unit,
    onDismissError: () -> Unit
) {
    var showInput by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current

    // 自动滚动到底部。
    // 不能只看 messages.size：回答是逐句往同一个气泡里追加的，条数不变，
    // 所以还要盯最后一条的文本长度。用 scrollToItem（无动画、立即定位）再逐段
    // scrollBy 到底，避免长气泡"顶部可见、正文还在屏幕外"。
    val lastMessage = ui.messages.lastOrNull()
    LaunchedEffect(ui.messages.size, lastMessage?.text?.length ?: 0) {
        if (ui.messages.isEmpty()) return@LaunchedEffect
        // 用户正在手动拖动时不要抢他的滚动位置
        if (listState.isScrollInProgress) return@LaunchedEffect
        withFrameNanos { }  // 等这一帧完成测量，否则滚不到真实底部
        runCatching {
            listState.scrollToItem(ui.messages.lastIndex)
            var guard = 0
            while (listState.canScrollForward && guard++ < 80) {
                listState.scrollBy(800f)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .imePadding()
    ) {
        Header(ui = ui, settings = settings, onOpenSettings = onOpenSettings)

        Box(modifier = Modifier.weight(1f)) {
            if (ui.messages.isEmpty()) {
                EmptyState(settings = settings, ui = ui)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(ui.messages, key = { it.id }) { msg ->
                        MessageBubble(msg)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = ui.phase == Phase.THINKING || ui.phase == Phase.CONNECTING
        ) {
            ThinkingRow(
                text = if (ui.phase == Phase.CONNECTING) "正在连接…" else "正在思考",
                emotion = ui.emotion
            )
        }

        AnimatedVisibility(visible = ui.error != null) {
            ErrorBanner(text = ui.error.orEmpty(), onDismiss = onDismissError)
        }

        VoiceWaveform(
            amplitude = ui.amplitude,
            active = ui.phase == Phase.LISTENING,
            talking = ui.phase == Phase.SPEAKING,
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .padding(horizontal = 28.dp)
        )

        AnimatedVisibility(visible = showInput) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("输入文字和小智聊天…") },
                    shape = RoundedCornerShape(22.dp),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        if (draft.isNotBlank()) {
                            onSendText(draft)
                            draft = ""
                        }
                    })
                )
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        if (draft.isNotBlank()) {
                            onSendText(draft)
                            draft = ""
                            focus.clearFocus()
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                ) {
                    Icon(
                        Icons.Filled.Send,
                        contentDescription = "发送",
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }

        ControlBar(
            ui = ui,
            settings = settings,
            showInput = showInput,
            onToggleInput = { showInput = !showInput },
            onPressStart = onPressStart,
            onPressEnd = onPressEnd,
            onToggleTalk = onToggleTalk,
            onInterrupt = onInterrupt,
            onToggleMute = onToggleMute
        )
    }
}

@Composable
private fun Header(ui: ChatUiState, settings: AppSettings, onOpenSettings: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "小智 AI",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(statusColor(ui), CircleShape)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = statusText(ui),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(6.dp))
                // 把版本号直接摆在首页：出问题时第一眼就能确认装的是哪个包
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                )
            }
        }
        IconButton(onClick = onOpenSettings) {
            Icon(
                Icons.Filled.Settings,
                contentDescription = "设置",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmptyState(settings: AppSettings, ui: ChatUiState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .background(
                    brush = Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.18f)
                        )
                    ),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mic),
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = if (settings.wakeMode == WakeMode.VAD) "直接开口说话就行" else "点下面的按钮开始对话",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = when (settings.wakeMode) {
                WakeMode.VAD -> "我已经在听了，检测到说话会自动回应"
                WakeMode.KEYWORD -> if (ui.wakeActive) {
                    "说出唤醒词「${settings.wakeKeyword.lowercase().replace('_', ' ')}」叫我"
                } else {
                    "唤醒词未启用，可以先按住按钮说话"
                }

                WakeMode.OFF -> "按住下方按钮说话，或者用键盘输入文字"
            },
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ErrorBanner(text: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "关闭",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun ControlBar(
    ui: ChatUiState,
    settings: AppSettings,
    showInput: Boolean,
    onToggleInput: () -> Unit,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    onToggleTalk: () -> Unit,
    onInterrupt: () -> Unit,
    onToggleMute: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 30.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onToggleInput) {
                Icon(
                    painter = painterResource(R.drawable.ic_keyboard),
                    contentDescription = "键盘输入",
                    tint = if (showInput) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            TalkButton(
                ui = ui,
                inputMode = settings.inputMode,
                onPressStart = onPressStart,
                onPressEnd = onPressEnd,
                onToggleTalk = onToggleTalk,
                onInterrupt = onInterrupt
            )

            IconButton(onClick = onToggleMute) {
                Icon(
                    painter = painterResource(
                        if (ui.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on
                    ),
                    contentDescription = if (ui.muted) "取消静音" else "静音",
                    tint = if (ui.muted) WarnAmber else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = talkHint(ui, settings),
            modifier = Modifier.fillMaxWidth(),
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TalkButton(
    ui: ChatUiState,
    inputMode: InputMode,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    onToggleTalk: () -> Unit,
    onInterrupt: () -> Unit
) {
    val listening = ui.phase == Phase.LISTENING
    val speaking = ui.phase == Phase.SPEAKING

    val phaseState = rememberUpdatedState(ui.phase)
    val startState = rememberUpdatedState(onPressStart)
    val endState = rememberUpdatedState(onPressEnd)
    val interruptState = rememberUpdatedState(onInterrupt)
    val toggleState = rememberUpdatedState(onToggleTalk)

    val transition = rememberInfiniteTransition(label = "pulse")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), repeatMode = RepeatMode.Restart),
        label = "pulseValue"
    )

    val gestureModifier = if (inputMode == InputMode.HOLD) {
        Modifier.pointerInput(Unit) {
            detectTapGestures(
                onPress = {
                    when (phaseState.value) {
                        Phase.SPEAKING -> interruptState.value()
                        Phase.IDLE -> startState.value()
                        else -> Unit
                    }
                    tryAwaitRelease()
                    if (phaseState.value == Phase.LISTENING) endState.value()
                }
            )
        }
    } else {
        Modifier.clickable {
            when (phaseState.value) {
                Phase.SPEAKING -> interruptState.value()
                Phase.LISTENING -> endState.value()
                Phase.IDLE -> toggleState.value()
                else -> Unit
            }
        }
    }

    Box(contentAlignment = Alignment.Center) {
        if (listening) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .scale(1f + pulse * 0.28f)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = (1f - pulse) * 0.22f),
                        CircleShape
                    )
            )
        }
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(
                    brush = Brush.linearGradient(
                        colors = if (speaking) {
                            listOf(
                                MaterialTheme.colorScheme.secondary,
                                MaterialTheme.colorScheme.primary
                            )
                        } else {
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary
                            )
                        }
                    )
                )
                .then(gestureModifier),
            contentAlignment = Alignment.Center
        ) {
            if (speaking) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "打断",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_mic),
                    contentDescription = "说话",
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
    }
}

private fun statusText(ui: ChatUiState): String = when (ui.phase) {
    Phase.CONNECTING -> "正在连接小智服务器…"
    Phase.LISTENING -> "正在聆听"
    Phase.THINKING -> "思考中…"
    Phase.SPEAKING -> if (ui.muted) "回答中（静音）" else "正在回答"
    Phase.ERROR -> "出错了"
    Phase.IDLE -> when {
        // 绿点 = 真的和服务器握手成功，而不是“麦克风开着”
        ui.connected && ui.wakeActive -> "已连接 · 在听你说"
        ui.connected -> "已连接 · 待命"
        else -> "待命 · 说话时自动连接"
    }
}

@Composable
private fun statusColor(ui: ChatUiState): Color = when (ui.phase) {
    Phase.CONNECTING -> WarnAmber
    Phase.LISTENING -> SuccessGreen
    Phase.THINKING -> WarnAmber
    Phase.SPEAKING -> MaterialTheme.colorScheme.primary
    Phase.ERROR -> MaterialTheme.colorScheme.error
    Phase.IDLE -> when {
        ui.connected -> SuccessGreen
        ui.wakeActive -> WarnAmber
        else -> MaterialTheme.colorScheme.outline
    }
}

private fun talkHint(ui: ChatUiState, settings: AppSettings): String = when (ui.phase) {
    Phase.LISTENING -> if (settings.inputMode == InputMode.HOLD) "松手结束说话" else "点一下结束"
    Phase.THINKING -> "小智正在想…"
    Phase.SPEAKING -> "点一下可以打断"
    Phase.CONNECTING -> "正在连接小智服务"
    else -> if (settings.inputMode == InputMode.HOLD) "按住说话" else "点一下开始说话"
}

/**
 * 思考/连接中的三点跳动。
 * 之前点完发送界面完全没动静，用户不知道到底发出去了没有——这个就是给那段空窗期的反馈。
 */
@Composable
private fun ThinkingRow(text: String, emotion: String) {
    val transition = rememberInfiniteTransition(label = "thinking")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(18.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (emotion.isNotBlank()) {
                    Text(text = emotion, fontSize = 15.sp)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = text,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                repeat(3) { i ->
                    val alpha by transition.animateFloat(
                        initialValue = 0.2f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(620, delayMillis = i * 160),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "dot$i"
                    )
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .size(5.dp)
                            .graphicsLayer { this.alpha = alpha }
                            .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                    )
                }
            }
        }
    }
}
