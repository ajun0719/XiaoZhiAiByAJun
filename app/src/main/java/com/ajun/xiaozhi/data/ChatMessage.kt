package com.ajun.xiaozhi.data

enum class Role { USER, ASSISTANT, SYSTEM }

data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    /** 服务端下发的情绪名（happy / thinking …），没有就是 null */
    val emotion: String? = null,
    /** 该条回答对应的表情字符（或主题包里的图） */
    val emoji: String? = null
)
