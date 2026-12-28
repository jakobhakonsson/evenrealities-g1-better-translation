package app.g1translate.core

import java.util.concurrent.LinkedBlockingQueue

/**
 * Captions made entirely on the phone. One thread listens and recognises speech, a second one
 * translates, so a slow translation never holds up listening.
 *
 * @param live show words while the person is still talking, instead of after each pause.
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
    private val onSpeaking: (Boolean) -> Unit = {},
) : CaptionSource {

    private class Work(val id: Long, val text: String, val isFinal: Boolean)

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
                    before != null && segmenter.activeId != before -> submit(Work(before, "", true))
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
        val newMs = (segmenter.activeSamples - decodedSamples) * 1000L / Segmenter.SAMPLE_RATE
        // Leaves the processor idle at least a third of the time, to limit heat on slower phones.
        if (newMs < maxOf(MIN_LIVE_STEP_MS, lastDecodeMs * 3 / 2)) return
        decodedSamples = segmenter.activeSamples
        val text = stable.update(recognise(segmenter.snapshot(), isFinal = false))
        if (text.isNotEmpty()) submit(Work(id, text, false))
    }

    private fun recogniseFinal(utterance: Segmenter.Utterance) {
        submit(Work(utterance.id, recognise(utterance.samples, isFinal = true), true))
    }

    private fun recognise(samples: FloatArray, isFinal: Boolean): String {
        val start = System.nanoTime()
        val text = speech.transcribe(samples).trim()
        lastDecodeMs = ((System.nanoTime() - start) / 1_000_000).toInt()
        onTiming(samples.size / (Segmenter.SAMPLE_RATE / 1000), lastDecodeMs, isFinal)
        return text
    }

    private fun submit(work: Work) = synchronized(lock) {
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
            guarded { onCaption(Caption(work.id, work.text, translate(work), work.isFinal)) }
        }
    }

    /** Sentence by sentence, so finished sentences don't change while the next one is spoken. */
    private fun translate(work: Work): String {
        val sentences = Sentences.split(work.text)
        return sentences.withIndex().joinToString(" ") { (i, sentence) ->
            val complete = work.isFinal || i < sentences.lastIndex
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
    }
}
