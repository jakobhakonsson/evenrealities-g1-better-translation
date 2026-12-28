package app.g1translate.core

/**
 * Cuts a stream of audio windows into utterances at pauses.
 *
 * Long utterances are cut at shorter and shorter pauses, and at [maxSeconds] at the quietest
 * recent moment, so that recognition stays fast and nobody waits for a sentence that never ends.
 */
class Segmenter(
    private val startThreshold: Float = 0.5f,
    private val endThreshold: Float = 0.35f,
    private val pauseMs: () -> Int = { 600 },
    private val shortPauseMs: Int = 250,
    private val shortPauseAfterSeconds: Float = 7f,
    private val maxSeconds: Float = 14f,
) {
    class Utterance(val id: Long, val samples: FloatArray)

    private val windows = ArrayList<FloatArray>()
    private val probabilities = ArrayList<Float>()
    private val preRoll = ArrayDeque<FloatArray>()
    private var speechWindows = 0
    private var silentWindows = 0
    private var nextId = 0L

    var activeId: Long? = null
        private set

    /** Samples in the utterance in progress. */
    val activeSamples: Int get() = windows.size * WINDOW

    /** Adds one window and returns an utterance if this window completed it. */
    fun add(window: FloatArray, probability: Float): Utterance? {
        require(window.size == WINDOW)
        if (activeId == null) {
            preRoll.addLast(window)
            speechWindows = if (probability >= startThreshold) speechWindows + 1 else 0
            if (speechWindows >= START_WINDOWS) {
                activeId = nextId++
                windows += preRoll
                repeat(preRoll.size) { probabilities += 1f }
                preRoll.clear()
                silentWindows = 0
            } else if (preRoll.size > PRE_ROLL_WINDOWS) {
                preRoll.removeFirst()
            }
            return null
        }

        windows += window
        probabilities += probability
        if (probability >= startThreshold) speechWindows++
        silentWindows = if (probability < endThreshold) silentWindows + 1 else 0

        val seconds = activeSamples / SAMPLE_RATE.toFloat()
        val neededPause = if (seconds >= shortPauseAfterSeconds) minOf(shortPauseMs, pauseMs()) else pauseMs()
        return when {
            silentWindows * WINDOW_MS >= neededPause -> finish(windows.size)
            seconds >= maxSeconds -> finish(quietestRecentWindow() + 1)
            else -> null
        }
    }

    fun snapshot(): FloatArray = concat(windows, windows.size)

    /** Ends the utterance in progress, for example when listening stops. */
    fun flush(): Utterance? = if (activeId == null) null else finish(windows.size)

    private fun finish(end: Int): Utterance? {
        val id = activeId!!
        val tail = windows.subList(end, windows.size).toList()
        val tailProbabilities = probabilities.subList(end, probabilities.size).toList()
        val spoken = speechWindows
        val samples = concat(windows, end)
        windows.clear()
        probabilities.clear()
        silentWindows = 0
        if (tail.isEmpty()) {
            activeId = null
            speechWindows = 0
        } else {
            activeId = nextId++
            windows += tail
            probabilities += tailProbabilities
            speechWindows = tailProbabilities.count { it >= startThreshold }
        }
        return if (spoken < MIN_SPEECH_WINDOWS) null else Utterance(id, samples)
    }

    private fun quietestRecentWindow(): Int {
        val from = (probabilities.size - CUT_SEARCH_WINDOWS).coerceAtLeast(0)
        return (from until probabilities.size).minBy { probabilities[it] }
    }

    private fun concat(parts: List<FloatArray>, count: Int): FloatArray {
        val out = FloatArray(count * WINDOW)
        for (i in 0 until count) parts[i].copyInto(out, i * WINDOW)
        return out
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW = 512
        const val WINDOW_MS = 32
        private const val START_WINDOWS = 2
        private const val PRE_ROLL_WINDOWS = 12
        private const val MIN_SPEECH_WINDOWS = 5
        private const val CUT_SEARCH_WINDOWS = 95
    }
}
