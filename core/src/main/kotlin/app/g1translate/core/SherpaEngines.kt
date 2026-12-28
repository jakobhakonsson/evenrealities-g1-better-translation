package app.g1translate.core

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/** NVIDIA Parakeet TDT 0.6B v3 (CC-BY-4.0): 25 European languages, including Dutch. */
class ParakeetSpeech(
    folder: File, threads: Int, joiner: File = File(folder, "joiner.int8.onnx"),
) : SpeechToText, AutoCloseable {
    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(folder, "encoder.int8.onnx").path,
                    decoder = File(folder, "decoder.int8.onnx").path,
                    joiner = joiner.path,
                ),
                tokens = File(folder, "tokens.txt").path,
                modelType = "nemo_transducer",
                numThreads = threads,
                // The model's own low-memory setting: about 330 MB in use instead of 2 GB.
                provider = "cpu:" + File(folder, "ort.config").path,
            ),
        ),
    )

    override fun transcribe(samples: FloatArray): List<Word> {
        val stream = recognizer.createStream()
        try {
            // The model often hears nothing at all in a phrase of a second or two. With silence around
            // it, far more of the words come out.
            val silence = if (samples.size < SHORT_SAMPLES) Segmenter.SAMPLE_RATE else 0
            val padded = FloatArray(samples.size + 2 * silence)
            samples.copyInto(padded, silence)
            stream.acceptWaveform(padded, Segmenter.SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            val shift = silence / (Segmenter.SAMPLE_RATE / 1000)
            val end = samples.size / (Segmenter.SAMPLE_RATE / 1000)
            return words(result.tokens, result.timestamps, result.durations).map {
                it.copy(startMs = (it.startMs - shift).coerceIn(0, end), endMs = (it.endMs - shift).coerceIn(0, end))
            }
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()

    companion object {
        private const val SHORT_SAMPLES = 5 * Segmenter.SAMPLE_RATE

        /** Joins word pieces. A piece that starts a word starts with a space. */
        internal fun words(tokens: Array<String>, starts: FloatArray, durations: FloatArray): List<Word> {
            val out = mutableListOf<Word>()
            for ((i, token) in tokens.withIndex()) {
                val text = token.replace('\u2581', ' ')
                val start = (starts[i] * 1000).toInt()
                val end = start + ((durations.getOrNull(i) ?: 0.08f) * 1000).toInt()
                val last = out.lastOrNull()
                if (last == null || text.startsWith(' ')) out += Word(text.trim(), start, end)
                else out[out.lastIndex] = last.copy(text = last.text + text, endMs = end)
            }
            return out.filter { it.text.isNotEmpty() }
        }

        val FILES = listOf(
            "encoder.int8.onnx", "encoder.int8.weights", "decoder.int8.onnx", "joiner.int8.onnx",
            "tokens.txt", "ort.config",
        )
    }
}

class SileroDetector(model: File) : VoiceDetector, AutoCloseable {
    private val vad = Vad(
        config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = model.path)),
    )

    override fun probability(window: FloatArray): Float = vad.compute(window)

    override fun close() = vad.release()
}
