package com.ajun.xiaozhi.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.ajun.xiaozhi.data.DiagLog
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.sqrt

/**
 * 录音（16k 单声道 + 系统回声消除）与播放（PCM 流式）。
 */
class AudioIO(context: Context) {

    interface CaptureListener {
        fun onFrame(pcm: ShortArray)
        fun onLevel(rms: Float)
    }

    private val appContext = context.applicationContext

    @Volatile
    private var capturing = false
    private var record: AudioRecord? = null
    private var captureThread: Thread? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    private var track: AudioTrack? = null
    private var playThread: Thread? = null
    private var focusRequest: AudioFocusRequest? = null
    @Volatile
    private var playing = false
    private var playRate = 0
    private val playQueue = LinkedBlockingQueue<ShortArray>(256)

    @Volatile
    var muted: Boolean = false

    val isCapturing: Boolean get() = capturing
    val isPlaying: Boolean get() = playing

    @SuppressLint("MissingPermission")
    fun startCapture(listener: CaptureListener): Boolean {
        if (capturing) return true
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        val bufferSize = maxOf(minBuf, FRAME_SAMPLES * 2 * 6)

        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (t: Throwable) {
            return false
        }

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }

        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
            }
        }

        record = rec
        capturing = true
        try {
            rec.startRecording()
        } catch (t: Throwable) {
            capturing = false
            runCatching { rec.release() }
            record = null
            return false
        }

        captureThread = Thread({
            val frame = ShortArray(FRAME_SAMPLES)
            var filled = 0
            val chunk = ShortArray(READ_CHUNK)
            while (capturing) {
                val read = try {
                    rec.read(chunk, 0, chunk.size)
                } catch (t: Throwable) {
                    -1
                }
                if (read <= 0) continue

                listener.onLevel(rms(chunk, read))

                var offset = 0
                while (offset < read) {
                    val need = FRAME_SAMPLES - filled
                    val take = minOf(need, read - offset)
                    System.arraycopy(chunk, offset, frame, filled, take)
                    filled += take
                    offset += take
                    if (filled == FRAME_SAMPLES) {
                        listener.onFrame(frame.copyOf())
                        filled = 0
                    }
                }
            }
        }, "xiaozhi-capture").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }

    fun stopCapture() {
        capturing = false
        val rec = record
        // 先 stop，让阻塞中的 read() 立刻返回，避免主线程长时间等待
        runCatching { rec?.stop() }
        captureThread?.let { runCatching { it.join(250) } }
        captureThread = null
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        aec = null
        ns = null
        runCatching { rec?.release() }
        record = null
    }

    fun startPlayback(sampleRate: Int) {
        if (playing && playRate == sampleRate) return
        stopPlayback()
        playRate = sampleRate
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, sampleRate / 10 * 2 * 4)

        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (t: Throwable) {
            DiagLog.add("PLAY", "创建播放器失败：${t.javaClass.simpleName} ${t.message.orEmpty()}")
            return
        }

        if (t.state != AudioTrack.STATE_INITIALIZED) {
            DiagLog.add("PLAY", "播放器初始化失败（state=${t.state}），${sampleRate}Hz 可能不被支持")
            runCatching { t.release() }
            return
        }

        track = t
        playing = true
        // 注意：这里**不**立刻 play()。
        // AudioTrack.play() 一调用就会抢音频焦点，把用户正在听的歌顶掉。
        // 之前的表现就是"别的 App 音乐被暂停了，但小智一点声音都没有"——因为一帧音频都没收到。
        // 改成等真正收到第一帧再启动，这样"有没有声音"和"音乐有没有被暂停"就一致了。

        playThread = Thread({
            while (playing) {
                val pcm = try {
                    playQueue.take()
                } catch (e: InterruptedException) {
                    break
                }
                if (muted) continue
                ensureStarted()
                try {
                    t.write(pcm, 0, pcm.size)
                } catch (th: Throwable) {
                    DiagLog.add("PLAY", "写入音频失败：${th.javaClass.simpleName}")
                    break
                }
            }
        }, "xiaozhi-play").apply { start() }
        DiagLog.add("PLAY", "播放器已就绪 ${sampleRate}Hz（音量=${mediaVolume()}），等第一帧音频再启动")
    }

    /** 收到第一帧音频时才真正启动播放器：抢焦点 + play，顺带打一条可核对的日志 */
    private var started = false

    private fun ensureStarted() {
        if (started) return
        started = true
        requestFocus()
        runCatching { track?.play() }
        DiagLog.add("PLAY", "第一帧到达，开始出声 ${playRate}Hz（音量=${mediaVolume()}）")
    }

    /** 抢一次媒体焦点，戴耳机/连着蓝牙时也能正常出声 */
    private fun requestFocus() {
        runCatching {
            val manager = audioManager(appContext)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            focusRequest = req
            manager.requestAudioFocus(req)
        }
    }

    private fun abandonFocus() {
        runCatching {
            focusRequest?.let { audioManager(appContext).abandonAudioFocusRequest(it) }
        }
        focusRequest = null
    }

    private fun mediaVolume(): String {
        val manager = audioManager(appContext)
        val cur = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return "$cur/$max"
    }

    fun enqueue(pcm: ShortArray) {
        if (pcm.isEmpty() || muted) return
        if (!playing) return
        if (playQueue.size > 200) return
        playQueue.offer(pcm)
    }

    /** 立即停止播放并清空缓冲区（打断用） */
    fun stopPlayback() {
        playing = false
        playThread?.interrupt()
        playThread = null
        playQueue.clear()
        track?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        track = null
        playRate = 0
        started = false
        abandonFocus()
    }

    fun release() {
        stopCapture()
        stopPlayback()
    }

    private fun rms(data: ShortArray, len: Int): Float {
        if (len <= 0) return 0f
        var sum = 0.0
        for (i in 0 until len) {
            val v = data[i] / 32768.0
            sum += v * v
        }
        return sqrt(sum / len).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val FRAME_SAMPLES = 960
        private const val READ_CHUNK = 320

        fun audioManager(context: Context): AudioManager =
            context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
}
