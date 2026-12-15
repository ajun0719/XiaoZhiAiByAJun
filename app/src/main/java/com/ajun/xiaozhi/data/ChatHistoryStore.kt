package com.ajun.xiaozhi.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 对话历史保存成本地 JSON 文件，只留在手机上。
 */
class ChatHistoryStore(context: Context) {

    private val file = File(context.filesDir, "chat_history.json")
    private val maxItems = 300

    fun load(): List<ChatMessage> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        ChatMessage(
                            id = o.optLong("id"),
                            role = runCatching { Role.valueOf(o.optString("role")) }.getOrDefault(Role.ASSISTANT),
                            text = o.optString("text"),
                            time = o.optLong("time"),
                            emotion = o.optString("emotion").takeIf { it.isNotBlank() },
                            emoji = o.optString("emoji").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(messages: List<ChatMessage>) {
        runCatching {
            val arr = JSONArray()
            messages.takeLast(maxItems).forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.id)
                        .put("role", it.role.name)
                        .put("text", it.text)
                        .put("time", it.time)
                        .put("emotion", it.emotion.orEmpty())
                        .put("emoji", it.emoji.orEmpty())
                )
            }
            file.writeText(arr.toString())
        }
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
    }

    fun exportText(messages: List<ChatMessage>): String = buildString {
        messages.forEach {
            val who = when (it.role) {
                Role.USER -> "我"
                Role.ASSISTANT -> "小智"
                Role.SYSTEM -> "系统"
            }
            appendLine("$who：${it.text}")
        }
    }
}
