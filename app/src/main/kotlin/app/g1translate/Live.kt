package app.g1translate

import android.os.SystemClock

/**
 * What is happening right now, for the live status on the phone. Written by the threads that do the
 * work and read a few times per second by the screen. Times are [SystemClock.elapsedRealtime].
 */
object Live {
    @Volatile var level = 0f
    @Volatile var lastAudio = 0L
    @Volatile var silenced = false
    @Volatile var speaking = false
    @Volatile var lastSpeech = 0L
    /** The name of the language that it listens for. */
    @Volatile var language = ""
    /** When someone last spoke without any clear words of that language in it. */
    @Volatile var unclearAt = 0L
    @Volatile var recognising = 0L
    @Volatile var translating = 0L
    @Volatile var pausedAt = 0L
    @Volatile var pausedMs = 0L
    @Volatile var glassesConnected = false
    /** Since when text has been waiting to be confirmed by the glasses, or 0. */
    @Volatile var unsentSince = 0L

    fun now() = SystemClock.elapsedRealtime()

    fun startListening() {
        val now = now()
        level = 0f
        lastAudio = now
        lastSpeech = now
        speaking = false
        silenced = false
        recognising = 0
        unclearAt = 0
        translating = 0
        pausedAt = 0
    }

    /** Marks a stage as busy while [work] runs. The time stays set, so that short work is still visible. */
    inline fun <T> recognise(work: () -> T): T {
        recognising = Long.MAX_VALUE
        try { return work() } finally { recognising = now() }
    }

    inline fun <T> translate(work: () -> T): T {
        translating = Long.MAX_VALUE
        try { return work() } finally { translating = now() }
    }

    fun recent(time: Long, now: Long) = time == Long.MAX_VALUE || time != 0L && now - time < GLOW_MS

    /** One sentence on what is going on, with anything that explains missing text first. */
    fun headline(now: Long = now()): String = when {
        now - lastAudio > Microphone.STALL_MS -> "The microphone stopped. Restarting it."
        silenced -> "Another app is using the microphone."
        pausedAt != 0L && now - pausedAt < 8_000 -> "Android paused the app for ${(pausedMs + 500) / 1000} s. Catching up."
        unsentSince != 0L && glassesConnected && now - unsentSince > 3_000 -> "The glasses are not answering"
        speaking -> "Hearing speech"
        recent(recognising, now) || recent(translating, now) -> "Translating"
        unclearAt != 0L && now - unclearAt < 4_000 -> "Heard speech, but no clear $language"
        now - lastSpeech < 5_000 -> "Listening"
        else -> "Listening. No speech for ${(now - lastSpeech) / 1000} s."
    }

    private const val GLOW_MS = 400L
}
