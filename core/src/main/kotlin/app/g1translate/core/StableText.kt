package app.g1translate.core

/**
 * Recognition of unfinished speech keeps changing its mind about the last words, because it has not
 * heard what comes after them. This passes on only the words that are followed by enough sound, or
 * that two recognitions in a row agree on.
 */
class StableText {
    /** The latest recognition. */
    var latest: List<Word> = emptyList()
        private set
    private var sure = 0

    val text: String get() = latest.take(sure).joinToString(" ") { it.text }

    /** [audioMs] is the length of the sound that [words] were recognised in. */
    fun update(words: List<Word>, audioMs: Int): String {
        val agreed = words.zip(latest).takeWhile { (a, b) -> key(a) == key(b) }.size
        latest = words
        sure = maxOf(agreed, words.count { it.endMs <= audioMs - SURE_AFTER_MS })
        return text
    }

    /**
     * Where the text so far can be cut, as a number of words to finish, or 0. Prefers the end of a
     * sentence. When [anywhere] is set, a comma or the longest gap between words will do.
     */
    fun cut(anywhere: Boolean): Int {
        val places = MIN_WORDS until minOf(sure + 1, latest.size)
        places.lastOrNull { Sentences.endsAt(latest[it - 1].text, latest[it].text) }?.let { return it }
        if (!anywhere) return 0
        places.lastOrNull { latest[it - 1].text.last() in ",;:" }?.let { return it }
        return places.filter { it >= sure / 2 }.maxByOrNull { latest[it].startMs - latest[it - 1].endMs } ?: 0
    }

    /** Forgets the first [count] words, whose audio of [ms] is gone, and returns them. */
    fun drop(count: Int, ms: Int): List<Word> {
        val done = latest.take(count)
        latest = latest.drop(count).map { it.copy(startMs = it.startMs - ms, endMs = it.endMs - ms) }
        sure = (sure - count).coerceAtLeast(0)
        return done
    }

    private fun key(word: Word) = word.text.lowercase().trim { !it.isLetterOrDigit() }

    private companion object {
        const val MIN_WORDS = 3
        const val SURE_AFTER_MS = 1_000
    }
}
