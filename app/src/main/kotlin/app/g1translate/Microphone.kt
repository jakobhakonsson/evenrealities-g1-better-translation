package app.g1translate

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import app.g1translate.core.Segmenter
import java.io.File
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Reads the microphone until told to stop.
 *
 * Phones interrupt this in two ways. Android can pause the whole app, so Android gets a long buffer
 * to keep recording into meanwhile. Or the microphone itself stops delivering, and is then reopened.
 * Both are written to the problem report.
 */
class Microphone(
    private val context: Context,
    private val running: () -> Boolean,
    private val onReady: () -> Unit,
    private val summary: () -> String = { "" },
    private val onAudio: (FloatArray) -> Unit,
) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val health = Health()

    /** Blocks. */
    fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var failures = 0
        var ready = false
        while (running()) {
            var got = false
            var session = 0
            val watcher = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    val silenced = configs.any { it.clientAudioSessionId == session && it.isClientSilenced }
                    if (silenced != Live.silenced) Report.add("microphone silenced by Android: $silenced")
                    Live.silenced = silenced
                }
            }
            val problem = try {
                val recorder = open()
                try {
                    session = recorder.audioSessionId
                    audio.registerAudioRecordingCallback(watcher, Handler(Looper.getMainLooper()))
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "another app is using the microphone" }
                    if (!ready) onReady()
                    ready = true
                    read(recorder) { got = true }
                } finally {
                    audio.unregisterAudioRecordingCallback(watcher)
                    recorder.release()
                }
            } catch (e: RuntimeException) {
                // Without a single success there is something to tell the person, such as a missing permission.
                if (!ready) throw e
                e.message ?: e.javaClass.simpleName
            } ?: return
            failures = if (got) 1 else failures + 1
            Report.add("microphone: $problem, reopening (${state()})")
            SystemClock.sleep((200L * failures).coerceAtMost(3_000))
        }
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord {
        fun build(seconds: Int) = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(Segmenter.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(seconds * Segmenter.SAMPLE_RATE * Float.SIZE_BYTES)
            .build()
        val recorder = try {
            build(BUFFER_SECONDS)
        } catch (e: UnsupportedOperationException) {
            Report.add("long microphone buffer refused", e)
            build(1)
        }
        Report.add("microphone buffer ${recorder.bufferSizeInFrames * 1000L / Segmenter.SAMPLE_RATE} ms")
        return recorder
    }

    /** Returns what went wrong, or null when told to stop. */
    private fun read(recorder: AudioRecord, onSound: () -> Unit): String? {
        val buffer = FloatArray(Segmenter.SAMPLE_RATE / 10)
        var lastTurn = SystemClock.elapsedRealtime()
        var lastAwake = SystemClock.uptimeMillis()
        var lastData = lastTurn
        while (running()) {
            val now = SystemClock.elapsedRealtime()
            val awake = SystemClock.uptimeMillis()
            val away = now - lastTurn
            if (away > PAUSED_MS) {
                // This loop never waits long by itself, so the whole app stood still.
                val asleep = away - (awake - lastAwake)
                Report.add("app paused for $away ms, of which phone asleep $asleep ms (${state()})")
                Live.pausedMs = away
                Live.pausedAt = now
                lastData = now
            }
            lastTurn = now
            lastAwake = awake

            val n = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            when {
                n < 0 -> return "error $n"
                n > 0 -> {
                    onSound()
                    lastData = now
                    Live.lastAudio = now
                    val samples = buffer.copyOf(n)
                    health.add(samples, now)
                    onAudio(samples)
                }
                now - lastData > STALL_MS -> return "no sound for ${now - lastData} ms"
                else -> SystemClock.sleep(20)
            }
        }
        return null
    }

    private fun state() = "screen ${if (power.isInteractive) "on" else "off"}, " +
        "battery saver ${if (power.isPowerSaveMode) "on" else "off"}, " +
        "battery limits ${if (power.isIgnoringBatteryOptimizations(context.packageName)) "off" else "on"}, " +
        "heat ${power.currentThermalStatus}, cores ${cores()}"

    /** Which processor cores Android lets the app use. It may take the fast ones away. */
    private fun cores() = runCatching {
        File("/proc/self/status").useLines { lines ->
            lines.first { it.startsWith("Cpus_allowed_list") }.substringAfter(':').trim()
        }
    }.getOrDefault("unknown")

    /** A line in the report every half minute, to tell silence, missed speech and missing sound apart. */
    private inner class Health {
        private var since = 0L
        private var samples = 0L
        private var loudest = 0f

        fun add(audio: FloatArray, now: Long) {
            if (since == 0L) since = now
            val loudness = sqrt(audio.sumOf { (it * it).toDouble() } / audio.size).toFloat()
            Live.level = loudness
            loudest = maxOf(loudest, loudness)
            samples += audio.size
            if (now - since < HEALTH_MS) return
            Report.add(
                "in ${now - since} ms: sound ${samples * 1000 / Segmenter.SAMPLE_RATE} ms, " +
                    "loudest ${decibels(loudest).toInt()} dB, speech chance ${(speechChance * 100).toInt()}%${summary()}, ${state()}",
            )
            since = now
            samples = 0
            loudest = 0f
            speechChance = 0f
        }
    }

    /** The highest speech probability since the last line in the report. */
    @Volatile var speechChance = 0f

    companion object {
        const val STALL_MS = 1_500L
        private const val PAUSED_MS = 700L
        private const val BUFFER_SECONDS = 12
        private const val HEALTH_MS = 30_000L

        fun decibels(level: Float) = 20 * log10(level.coerceAtLeast(1e-5f))
    }
}
