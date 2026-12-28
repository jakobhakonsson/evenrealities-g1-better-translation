package app.g1translate.core

import java.util.concurrent.LinkedBlockingQueue

/**
 * Captions made entirely on the phone. One thread listens and recognises speech, a second one
 * translates, so a slow translation never holds up listening.
 *
 * @param live show words while the person is still talking, instead of after each pause.
 * @param filter gets the recognised text and returns what is worth translating.
 * @param onUnclear someone spoke, but there is nothing to show for it.
 * @param pauseMs how long a silence ends an utterance. Read again for every window.
 */
class LocalCaptionSource(
    detector: VoiceDetector,
    private val speech: SpeechToText,
    private val translator: Translator,
    private val live: Boolean,
    pauseMs: () -> Int = { 600 },
    private val onCaption: (Caption) -> Unit,
    private val onError: (Throwable) -> Unit = {},
    private val onTiming: (audioMs: Int, decodeMs: Int, isFinal: Boolean) -> Unit = { _, _, _ -> },
    private val filter: (String) -> String = { it },
    private val onUnclear: () -> Unit = {},
    private val onSpeaking: (Boolean) -> Unit = {},
) : CaptionSource {

    private class Work(val id: Long, val text: String, val isFinal: Boolean, val continues: Boolean, val takenBack: Boolean)

    private val audio = LinkedBlockingQueue<FloatArray>()
    private val lock = Object()
    private val finals = ArrayDeque<Work>()
    private var latestLive: Work? = null
    private var listeningDone = false

    private val segmenter = Segmenter(pauseMs = pauseMs)
    private val detector = QuietSpeechDetector(detector)
    private var liveId: Long? = null
    private var stable = StableText()
    private var decodedSamples = 0
    private var lastDecodeMs = 0
    private var pending = FloatArray(0)

    /** How many captions in a row the speaker has gone on for without a pause. */
    private var chain = 0
    private val sentenceCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 100
    }

    private val listenThread = Thread({ guarded { listen() }; finishListening() }, "listen").apply { start() }
    private val translateThread = Thread({ translateLoop() }, "translate").apply { start() }

    override fun feed(samples: FloatArray) {
        if (samples.isNotEmpty()) audio.put(samples)
    }

    override fun close() {
        audio.put(END)
        listenThread.join()
        translateThread.join()
    }

    private fun listen() {
        while (true) {
            val chunk = audio.take()
            if (chunk === END) {
                if (segmenter.activeId != null) onSpeaking(false)
                segmenter.flush()?.let(::recogniseFinal)
                return
            }
            split(chunk) { window ->
                val before = segmenter.activeId
                val finished = segmenter.add(window, detector.probability(window))
                if ((before != null) != (segmenter.activeId != null)) onSpeaking(before == null)
                when {
                    finished != null -> recogniseFinal(finished)
                    // It turned out to be a cough or a click, so take back any live words.
                    before != null && segmenter.activeId != before -> submit(before, "", isFinal = true, takenBack = true)
                }
            }
            // Only spend time on unfinished speech when no newer audio is waiting.
            if (live && audio.isEmpty()) recogniseLive()
        }
    }

    private inline fun split(chunk: FloatArray, use: (FloatArray) -> Unit) {
        val all = pending + chunk
        var at = 0
        while (at + Segmenter.WINDOW <= all.size) {
            use(all.copyOfRange(at, at + Segmenter.WINDOW))
            at += Segmenter.WINDOW
        }
        pending = all.copyOfRange(at, all.size)
    }

    private fun recogniseLive() {
        val id = segmenter.activeId ?: return
        if (id != liveId) {
            liveId = id
            stable = StableText()
            decodedSamples = 0
        }
        // When someone falls silent, look once more straight away. If they stay silent, that was the
        // last word on it, and the text is ready the moment the pause is long enough.
        val pausing = segmenter.activeSamples - segmenter.activeSpeechEnd >= SETTLED_SAMPLES && !settled(segmenter.activeSpeechEnd)
        val newMs = (segmenter.activeSamples - decodedSamples) * 1000L / Segmenter.SAMPLE_RATE
        // Leaves the processor idle some of the time, to limit heat on slower phones.
        if (!pausing && newMs < maxOf(MIN_LIVE_STEP_MS, lastDecodeMs * 5 / 4)) return
        decodedSamples = segmenter.activeSamples
        val text = stable.update(
            recognise(segmenter.snapshot(), isFinal = false), segmenter.activeSamples / (Segmenter.SAMPLE_RATE / 1000),
        )
        if (text.isNotEmpty() && !finishStart(id)) submit(id, text, isFinal = false)
    }

    /**
     * Every look at unfinished speech starts from its beginning, so it gets slower and slower while
     * nobody pauses. This finishes the first sentences as soon as they are certain.
     */
    private fun finishStart(id: Long): Boolean {
        val ms = segmenter.activeSamples / (Segmenter.SAMPLE_RATE / 1000)
        if (ms < CUT_AFTER_MS) return false
        val count = stable.cut(anywhere = ms >= CUT_ANYWHERE_AFTER_MS)
        if (count == 0) return false
        val dropped = segmenter.dropStart(stable.latest[count - 1].endMs, stable.latest[count].startMs)
        submit(id, text(stable.drop(count, dropped)), isFinal = true)
        chain = (chain + 1) % MAX_CHAIN
        decodedSamples -= dropped * (Segmenter.SAMPLE_RATE / 1000)
        liveId = segmenter.activeId
        if (stable.text.isNotEmpty()) submit(liveId!!, stable.text, isFinal = false)
        return true
    }

    /** Whether the last look included all speech up to [speechEnd] and a bit of the silence after it. */
    private fun settled(speechEnd: Int) = decodedSamples >= speechEnd + SETTLED_SAMPLES

    private fun text(words: List<Word>) = words.joinToString(" ") { it.text }

    private fun recogniseFinal(utterance: Segmenter.Utterance) {
        val known = utterance.id == liveId && settled(utterance.speechEnd)
        val words = if (known) stable.latest else recognise(utterance.samples, isFinal = true)
        submit(utterance.id, text(words), isFinal = true)
        // Cut off in the middle of speech, or ended by a pause?
        chain = if (segmenter.activeId != null) (chain + 1) % MAX_CHAIN else 0
    }

    private fun recognise(samples: FloatArray, isFinal: Boolean): List<Word> {
        val start = System.nanoTime()
        val words = speech.transcribe(samples)
        lastDecodeMs = ((System.nanoTime() - start) / 1_000_000).toInt()
        onTiming(samples.size / (Segmenter.SAMPLE_RATE / 1000), lastDecodeMs, isFinal)
        return words
    }

    private fun submit(id: Long, text: String, isFinal: Boolean, takenBack: Boolean = false) = synchronized(lock) {
        val work = Work(id, text, isFinal, chain > 0, takenBack)
        if (work.isFinal) {
            finals.addLast(work)
            if ((latestLive?.id ?: Long.MAX_VALUE) <= work.id) latestLive = null
        } else {
            latestLive = work
        }
        lock.notifyAll()
    }

    private fun finishListening() = synchronized(lock) {
        listeningDone = true
        lock.notifyAll()
    }

    private fun translateLoop() {
        while (true) {
            val work = synchronized(lock) {
                while (finals.isEmpty() && latestLive == null && !listeningDone) lock.wait()
                finals.removeFirstOrNull() ?: latestLive.also { latestLive = null }
            } ?: return
            guarded {
                val text = filter(work.text)
                if (text.isBlank() && work.isFinal && !work.takenBack) onUnclear()
                onCaption(Caption(work.id, text, translate(text, work.isFinal), work.isFinal, work.continues))
            }
        }
    }

    /** Sentence by sentence, so finished sentences don't change while the next one is spoken. */
    private fun translate(text: String, isFinal: Boolean): String {
        val sentences = Sentences.split(text)
        return sentences.withIndex().joinToString(" ") { (i, sentence) ->
            val complete = isFinal || i < sentences.lastIndex
            sentenceCache[sentence]
                ?: translator.translate(sentence).trim().also { if (complete) sentenceCache[sentence] = it }
        }
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            onError(e)
        }
    }

    private companion object {
        val END = FloatArray(0)
        const val MIN_LIVE_STEP_MS = 600
        const val CUT_AFTER_MS = 3_000
        const val CUT_ANYWHERE_AFTER_MS = 7_000
        const val SETTLED_SAMPLES = 6 * Segmenter.WINDOW
        const val MAX_CHAIN = 6
    }
}
