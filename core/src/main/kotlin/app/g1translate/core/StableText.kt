package app.g1translate.core

/**
 * Recognition of unfinished speech keeps changing its mind about the last words. This passes on
 * only the words that two recognitions in a row agree on, and never takes a word back.
 */
class StableText {
    private var previous: List<String> = emptyList()
    private var stable: List<String> = emptyList()

    fun update(text: String): String {
        val words = text.split(' ').filter { it.isNotBlank() }
        val agreed = words.zip(previous).takeWhile { (a, b) -> key(a) == key(b) }.size
        previous = words
        if (agreed > stable.size) stable = words.take(agreed)
        return stable.joinToString(" ")
    }

    private fun key(word: String) = word.lowercase().trim { !it.isLetterOrDigit() }
}
