package app.g1translate.core

/**
 * One utterance. The same [id] is sent repeatedly while the person is still talking;
 * the last one has [isFinal] set. With [continues], the speaker went straight on from the caption before.
 */
data class Caption(
    val id: Long, val source: String, val translation: String, val isFinal: Boolean, val continues: Boolean = false,
)

/**
 * Turns microphone audio into translated captions. This is the seam for swapping engines:
 * [LocalCaptionSource] runs on the phone, and an online service would be another implementation.
 */
interface CaptionSource : AutoCloseable {
    /** Adds 16 kHz mono audio in the range -1..1. Never blocks. */
    fun feed(samples: FloatArray)

    /** Finishes any utterance in progress, then stops. */
    override fun close()
}

/** A recognised word and where it is in the audio. */
data class Word(val text: String, val startMs: Int, val endMs: Int)

fun interface SpeechToText {
    fun transcribe(samples: FloatArray): List<Word>
}

fun interface VoiceDetector {
    /** Speech probability, 0..1, for one window of [Segmenter.WINDOW] samples. */
    fun probability(window: FloatArray): Float
}

fun interface Translator {
    /** Blocking translation of one sentence or fragment. */
    fun translate(text: String): String
}
