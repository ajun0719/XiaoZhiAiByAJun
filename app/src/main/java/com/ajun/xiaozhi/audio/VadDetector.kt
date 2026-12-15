package com.ajun.xiaozhi.audio

import kotlin.math.max

/**
 * 极简本地 VAD：自适应噪声底 + 连续语音时长判定。
 * 用于"免唤醒"模式——检测到你在说话就自动开始一轮对话。
 */
class VadDetector {

    private var noiseFloor = 0.0035f
    private var speechMs = 0f

    fun reset() {
        speechMs = 0f
    }

    /**
     * @param rms 当前帧的能量（0~1）
     * @param frameMs 帧时长
     * @param sensitivity 0~1，越大越灵敏
     * @return 是否已经检测到一段有效语音
     */
    fun feed(rms: Float, frameMs: Int, sensitivity: Float): Boolean {
        // 安静时缓慢跟随底噪
        if (rms < noiseFloor * 1.8f) {
            noiseFloor = noiseFloor * 0.97f + rms * 0.03f
        }
        val factor = 2.8f - 1.6f * sensitivity.coerceIn(0f, 1f)
        val threshold = max(noiseFloor * max(factor, 1.5f), 0.0055f)

        if (rms > threshold) {
            speechMs += frameMs
        } else {
            speechMs = max(0f, speechMs - frameMs * 1.6f)
        }
        return speechMs >= 200f
    }
}
