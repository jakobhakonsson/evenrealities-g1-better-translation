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
class ParakeetSpeech(folder: File, threads: Int) : SpeechToText, AutoCloseable {
    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(folder, "encoder.int8.onnx").path,
                    decoder = File(folder, "decoder.int8.onnx").path,
                    joiner = File(folder, "joiner.int8.onnx").path,
                ),
                tokens = File(folder, "tokens.txt").path,
                modelType = "nemo_transducer",
                numThreads = threads,
                // The model's own low-memory setting: about 330 MB in use instead of 2 GB.
                provider = "cpu:" + File(folder, "ort.config").path,
            ),
        ),
    )

    override fun transcribe(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, Segmenter.SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()

    companion object {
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
