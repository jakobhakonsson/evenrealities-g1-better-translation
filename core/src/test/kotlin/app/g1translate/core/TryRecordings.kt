package app.g1translate.core

import java.io.File
import javax.sound.sampled.AudioSystem

/**
 * Args: model folder, detector file, threads, "live" or "fast", then WAV files (16 kHz mono).
 * "live" plays the files at normal speed. -DpauseMs=600 sets the pause length, and -Dslow=3 imitates a
 * device on which recognition takes 3 times as long. Prints Dutch only: Google's translator needs Android.
 */
fun main(args: Array<String>) {
    val (folder, detectorFile, threads, mode) = args
    // -Djoiner=<file> tries another joiner.
    val joiner = System.getProperty("joiner")?.let(::File) ?: File(folder, "joiner.int8.onnx")
    val model = ParakeetSpeech(File(folder), threads.toInt(), joiner)
    // -Dwords=<dutch_words.txt> drops other languages, as the app does.
    val filter: (String) -> String = System.getProperty("words")?.let { path -> File(path).useLines { OnlyDutch(it) }::keep } ?: { it }
    val slow = System.getProperty("slow", "1").toDouble()
    val speech = SpeechToText { samples ->
        val start = System.nanoTime()
        model.transcribe(samples).also { Thread.sleep(((System.nanoTime() - start) * (slow - 1) / 1e6).toLong()) }
    }
    val detector = SileroDetector(File(detectorFile))
    for (path in args.drop(4)) {
        val samples = read(File(path))
        val silence = FloatArray(Segmenter.SAMPLE_RATE)
        val started = System.nanoTime()
        fun ms() = (System.nanoTime() - started) / 1_000_000
        val source = LocalCaptionSource(
            detector, speech, { it }, live = mode == "live", filter = filter,
            pauseMs = { System.getProperty("pauseMs", "600").toInt() },
            onCaption = { println("${if (it.isFinal) "FINAL" else "live "} ${ms()} #${it.id} ${it.source}") },
            onError = { throw it },
            onTiming = { audio, decode, final -> if (mode == "live") println("time  audio=$audio decode=$decode final=$final") },
        )
        println("FILE ${File(path).name} ${samples.size * 1000L / Segmenter.SAMPLE_RATE}")
        for (chunk in (samples + silence).toList().chunked(1600)) {
            source.feed(chunk.toFloatArray())
            if (mode == "live") Thread.sleep(100)
        }
        source.close()
    }
    detector.close()
    model.close()
}

private fun read(file: File): FloatArray = AudioSystem.getAudioInputStream(file).use { input ->
    val format = input.format
    require(format.sampleRate == 16_000f && format.channels == 1) { "$file: $format" }
    val bytes = java.nio.ByteBuffer.wrap(input.readAllBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    if (format.sampleSizeInBits == 32) FloatArray(bytes.remaining() / 4) { bytes.float }
    else FloatArray(bytes.remaining() / 2) { bytes.short / 32768f }
}
