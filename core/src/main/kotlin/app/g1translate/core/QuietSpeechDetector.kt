package app.g1translate.core

import kotlin.math.sqrt

/**
 * Lets a [VoiceDetector] hear a quiet speaker, such as with the phone lying on a table. It gets a
 * louder copy of the audio, turned up by how loud the last few seconds were. Loud audio is unchanged.
 */
class QuietSpeechDetector(private val detector: VoiceDetector) : VoiceDetector {
    private var recentLoudness = QUIETEST

    override fun probability(window: FloatArray): Float {
        val loudness = sqrt(window.sumOf { (it * it).toDouble() } / window.size).toFloat()
        recentLoudness = maxOf(loudness, recentLoudness * FADE, QUIETEST)
        val gain = (TARGET / recentLoudness).coerceAtLeast(1f)
        return detector.probability(FloatArray(window.size) { (window[it] * gain).coerceIn(-1f, 1f) })
    }

    private companion object {
        const val TARGET = 0.05f
        const val QUIETEST = 0.0025f // So at most 20 times louder.
        const val FADE = 0.995f // Halves in about 4 seconds.
    }
}
