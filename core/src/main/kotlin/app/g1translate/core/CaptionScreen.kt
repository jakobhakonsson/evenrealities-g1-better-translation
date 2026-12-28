package app.g1translate.core

/** Keeps recent captions and lays out the last lines that fit on the glasses. */
class CaptionScreen(private val lines: () -> Int = { G1Text.LINES }) {
    private val captions = ArrayDeque<Caption>()

    fun update(caption: Caption) {
        val at = captions.indexOfFirst { it.id == caption.id }
        when {
            caption.english.isBlank() -> if (at >= 0) captions.removeAt(at)
            at >= 0 -> if (!captions[at].isFinal || caption.isFinal) captions[at] = caption
            else -> captions.addLast(caption)
        }
        while (captions.size > G1Text.LINES) captions.removeFirst()
    }

    fun clear() = captions.clear()

    fun render(): String = captions
        .flatMap { G1Text.wrap(it.english) }
        .takeLast(lines())
        .joinToString("\n")
}
