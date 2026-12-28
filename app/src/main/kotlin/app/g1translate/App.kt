package app.g1translate

import android.util.Log
import app.g1translate.core.Caption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.temporal.ChronoUnit

enum class Phase { IDLE, STARTING, LISTENING }

/** [FAILED] is a state to stay in: while listening, more attempts go on behind it. */
enum class Link { NONE, CONNECTING, CONNECTED, FAILED }

data class UiState(
    val phase: Phase = Phase.IDLE,
    val glasses: Link = Link.NONE,
    /** What to do about [Link.FAILED]. */
    val glassesHelp: String = "",
    val problem: String? = null,
    val captions: List<Caption> = emptyList(),
)

/** What the service shares with the screen. Transcripts stay in memory only. */
object Ui {
    private const val MAX_CAPTIONS = 200
    val state = MutableStateFlow(UiState())

    fun update(change: (UiState) -> UiState) = state.update(change)

    fun addCaption(caption: Caption) = update { s ->
        val at = s.captions.indexOfLast { it.id == caption.id }
        val list = when {
            at < 0 -> s.captions + caption
            else -> s.captions.toMutableList().also { it[at] = caption }
        }
        s.copy(captions = list.filter { it.translation.isNotBlank() }.takeLast(MAX_CAPTIONS))
    }
}

/** Recent technical events for a problem report. Never log what people say. */
object Report {
    private val lines = ArrayDeque<String>()

    /** Goes up with every line, so the screen knows when to read [text] again. */
    val count = MutableStateFlow(0)

    @Synchronized
    fun add(line: String, error: Throwable? = null) {
        Log.i("G1Translate", line, error)
        lines.addLast("${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} $line${error?.let { " ($it)" } ?: ""}")
        if (lines.size > 600) lines.removeFirst()
        count.value++
    }

    @Synchronized
    fun text(last: Int = Int.MAX_VALUE) = lines.takeLast(last).joinToString("\n")
}
