package app.g1translate.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The speech model knows 25 languages, guesses the language for every phrase, and has no setting for
 * it. Two things hold it to the chosen one: [steer] makes it prefer that language's word pieces, and [keep] drops
 * sentences that are still clearly in another language. See tools/languages.py for where the numbers come from.
 *
 * @param words lines with a word and how typical it is for the language: tenths, below zero for more common elsewhere.
 */
class OnlyLanguage(words: Sequence<String>) {
    private val scores = HashMap<String, Int>(80_000)

    init {
        for (line in words) scores[line.substringBefore(' ')] = line.substringAfter(' ').toInt()
    }

    /** Removes sentences in another language. Names, and words that the language has borrowed, don't count against one. */
    fun keep(text: String): String = Sentences.split(text).filterNot(::isForeign).joinToString(" ")

    private fun isForeign(sentence: String): Boolean {
        val found = WORD.findAll(sentence.lowercase()).map { scores[it.value] ?: 0 }.toList()
        return found.sum() <= -8 && found.average() <= -5
    }

    companion object {
        private val WORD = Regex("\\p{L}+")
        private const val JOINER_SIZE = 6_355_277
        private const val BIAS_AT = 8_859

        /**
         * Writes a copy of the model's joiner with [preference] taken off its bias: one byte for
         * every output, in twentieths. Returns false, and writes nothing, for an unknown joiner.
         */
        fun steer(joiner: File, preference: ByteArray, out: File): Boolean {
            if (joiner.length() != JOINER_SIZE.toLong()) return false
            val bytes = ByteArrayOutputStream(JOINER_SIZE).also { copy -> joiner.inputStream().use { it.copyTo(copy) } }.toByteArray()
            val bias = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in preference.indices) {
                val at = BIAS_AT + i * 4
                bias.putFloat(at, bias.getFloat(at) - (preference[i].toInt() and 0xFF) / 20f)
            }
            // Never leaves half a file behind under the real name.
            val temporary = File(out.path + ".part")
            temporary.writeBytes(bytes)
            return temporary.renameTo(out)
        }
    }
}
