package app.g1translate.core

object Sentences {
    private val abbreviations = setOf(
        "dhr.", "mevr.", "mw.", "dr.", "drs.", "ir.", "ing.", "mr.", "prof.", "st.", "nr.",
        "bijv.", "bv.", "enz.", "o.a.", "d.w.z.", "m.b.t.", "t/m.", "ca.", "blz.", "tel.", "jl.",
        "fr.", "hr.", "hrn.", "z.b.", "bzw.", "mrs.", "ms.", "sr.", "sra.", "sig.", "sig.ra", "t.ex.", "f.eks.", "bl.a.",
        "np.", "tzv.", "т.е.",
    )

    /** Whether a sentence ends (";" is the Greek question mark) after [word], given the word after it. */
    fun endsAt(word: String, next: String?) = word.last() in ".?!;" && word.lowercase() !in abbreviations &&
        (next == null || !next.first().isLowerCase())

    /** Splits at sentence ends. A last sentence without end punctuation is included. */
    fun split(text: String): List<String> {
        val out = mutableListOf<String>()
        val current = mutableListOf<String>()
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        for ((i, word) in words.withIndex()) {
            current += word
            val next = words.getOrNull(i + 1)
            if (endsAt(word, next)) {
                out += current.joinToString(" ")
                current.clear()
            }
        }
        if (current.isNotEmpty()) out += current.joinToString(" ")
        return out
    }
}
