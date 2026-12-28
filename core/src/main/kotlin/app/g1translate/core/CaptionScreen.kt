package app.g1translate.core

/** Keeps recent captions and lays out the last lines that fit on the glasses. */
class CaptionScreen(private val lines: () -> Int = { G1Text.LINES }) {
    private val captions = ArrayDeque<Caption>()

    fun update(caption: Caption) {
        val at = captions.indexOfFirst { it.id == caption.id }
        when {
            caption.translation.isBlank() -> if (at >= 0) captions.removeAt(at)
            at >= 0 -> if (!captions[at].isFinal || caption.isFinal) captions[at] = caption
            else -> captions.addLast(caption)
        }
        while (captions.size > KEEP) captions.removeFirst()
    }

    fun clear() = captions.clear()

    /** Speech without a pause runs on as one paragraph. After a pause, a new line starts. */
    fun render(): String {
        val paragraphs = mutableListOf<String>()
        for (caption in captions) {
            if (caption.continues && paragraphs.isNotEmpty()) paragraphs[paragraphs.lastIndex] += " " + caption.translation
            else paragraphs += caption.translation
        }
        return paragraphs.flatMap(G1Text::wrap).takeLast(lines()).joinToString("\n")
    }

    private companion object {
        /** Well over a full screen, so that dropping the oldest never moves the lines in view. */
        const val KEEP = 30
    }
}
