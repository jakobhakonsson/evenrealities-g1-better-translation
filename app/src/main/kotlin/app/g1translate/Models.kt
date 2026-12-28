package app.g1translate

import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import android.content.Context
import app.g1translate.core.OnlyDutch
import app.g1translate.core.ParakeetSpeech
import app.g1translate.core.Translator
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The one-time download. After this the app works without internet. */
class Models(private val context: Context) {
    val speechFolder = File(context.filesDir, "parakeet-v3-int8")
    private val archive = File(context.filesDir, "parakeet.tar.bz2")
    private val translationMarker = File(context.filesDir, "translation-ready")

    /** The part of the speech model that picks the words, adjusted to prefer Dutch. */
    fun dutchJoiner(): File {
        // A new name for every new version of the preference.
        val out = File(speechFolder, "joiner.dutch2.onnx")
        File(speechFolder, "joiner.dutch1.onnx").delete()
        val original = File(speechFolder, "joiner.int8.onnx")
        val preference = context.assets.open("dutch_tokens.bin").use { it.readBytes() }
        return if (out.exists() || OnlyDutch.steer(original, preference, out)) out
        else original.also { Report.add("could not steer the speech model to Dutch") }
    }

    fun onlyDutch() = context.assets.open("dutch_words.txt").bufferedReader().useLines(::OnlyDutch)

    val ready: Boolean get() = speechFolder.isDirectory && translationMarker.exists()

    val detectorFile: File
        get() = File(context.filesDir, "silero_vad.onnx").also { file ->
            if (file.length() == 0L) context.assets.open("silero_vad.onnx").use { from ->
                file.outputStream().use { from.copyTo(it) }
            }
        }

    /** Blocking. Safe to call again after a failure: the download continues where it stopped. */
    fun download(progress: (step: String, percent: Int) -> Unit) {
        if (!speechFolder.isDirectory) {
            if (context.filesDir.usableSpace < 1_300_000_000L - archive.length()) {
                throw IOException("Not enough free space. About 1.3 GB is needed during setup, 700 MB after.")
            }
            fetchArchive { progress("Downloading speech recognition", it) }
            progress("Checking download", -1)
            if (sha256(archive) != ARCHIVE_SHA256) {
                archive.delete()
                throw IOException("The download was damaged. Please try again.")
            }
            unpack { progress("Unpacking speech recognition", it) }
        }
        if (!translationMarker.exists()) {
            progress("Downloading translation", -1)
            GoogleTranslator().use { it.download() }
            translationMarker.createNewFile()
        }
    }

    private fun fetchArchive(progress: (Int) -> Unit) {
        if (archive.length() == ARCHIVE_BYTES) return
        val connection = URL(ARCHIVE_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        val have = archive.length()
        if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
        try {
            val code = connection.responseCode
            if (code != 200 && code != 206) {
                if (code == 416) archive.delete()
                throw IOException("The download server answered with error $code.")
            }
            val resumed = code == 206
            var done = if (resumed) have else 0L
            connection.inputStream.use { input ->
                FileOutputStream(archive, resumed).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        progress((done * 100 / ARCHIVE_BYTES).toInt())
                    }
                }
            }
            if (done != ARCHIVE_BYTES) throw IOException("The download stopped early. Try again to continue it.")
        } finally {
            connection.disconnect()
        }
    }

    private fun unpack(progress: (Int) -> Unit) {
        val temporary = File(context.filesDir, "unpacking").apply { deleteRecursively(); mkdirs() }
        var written = 0L
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(1 shl 16))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || name !in ParakeetSpeech.FILES) continue
                File(temporary, name).outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = tar.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        written += n
                        progress((written * 100 / UNPACKED_BYTES).toInt().coerceAtMost(100))
                    }
                }
            }
        }
        val missing = ParakeetSpeech.FILES.filterNot { File(temporary, it).exists() }
        if (missing.isNotEmpty()) throw IOException("The download is missing $missing.")
        if (!temporary.renameTo(speechFolder)) throw IOException("Could not save the speech files.")
        archive.delete()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val ARCHIVE_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2"
        const val ARCHIVE_BYTES = 488_140_948L
        const val ARCHIVE_SHA256 = "45894326b0394a80b928be7f80dad937e94275acd0ebbd8de356c95f4d539f9d"
        const val UNPACKED_BYTES = 671_000_000L
    }
}

/** Google ML Kit's on-phone translation. Call from a background thread. */
class GoogleTranslator : Translator, AutoCloseable {
    private val client = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.DUTCH)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build(),
    )

    fun download() {
        Tasks.await(client.downloadModelIfNeeded(DownloadConditions.Builder().build()))
    }

    override fun translate(text: String): String = try {
        Tasks.await(client.translate(text), 10, TimeUnit.SECONDS)
    } catch (e: TimeoutException) {
        throw IllegalStateException("the translator took too long", e)
    }

    override fun close() = client.close()
}
