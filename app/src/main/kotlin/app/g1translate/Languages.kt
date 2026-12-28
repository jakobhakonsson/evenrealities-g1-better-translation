package app.g1translate

import android.content.Context
import android.net.ConnectivityManager
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.util.Locale

/** A language by its code in Google's translator, which is the ISO 639-1 one where that exists. */
data class Language(val code: String) {
    private val locale get() = Locale.forLanguageTag(code)
    val name: String get() = locale.getDisplayLanguage(Locale.ENGLISH)

    /** Whether someone who types [text] may be looking for this language, by its English or its own name. */
    fun matches(text: String) = listOf(name, locale.getDisplayLanguage(locale)).any { it.contains(text.trim(), ignoreCase = true) }
}

/**
 * Which languages there are, and which of them are on the phone. One download serves both
 * directions. The speech model is separate, and knows all of [HEARD] from the start.
 */
object Languages {
    val ENGLISH = Language("en")
    private val DUTCH = Language("nl")

    /** What the speech model understands. */
    val HEARD = languages("bg cs da de el en es et fi fr hr hu it lt lv mt nl pl pt ro ru sk sl sv uk")

    /**
     * What the glasses can show: the Latin and Cyrillic alphabets, sometimes with an accent less.
     * Vietnamese is left out, because it is hard to read without its accents.
     */
    val SHOWN = languages(
        "af be bg ca cs cy da de en eo es et fi fr ga gl hr ht hu id is it lt lv mk ms mt nl no pl pt ro ru sk sl sq sv sw tl tr uk",
    )

    private fun languages(codes: String) = codes.split(' ').map(::Language).sortedBy { it.name }

    data class State(
        val downloaded: Set<Language> = setOf(ENGLISH), val downloading: Set<Language> = emptySet(), val problem: String? = null,
    )

    val state = MutableStateFlow(State())

    private fun store(context: Context) = context.getSharedPreferences("languages", Context.MODE_PRIVATE)

    /** Reads what was on the phone last time. Quick enough for the main thread. */
    fun load(context: Context) {
        val saved = store(context).getStringSet("downloaded", null)?.map(::Language)
        // Versions before 0.8 only had Dutch, and marked it with a file.
        val old = if (File(context.filesDir, "translation-ready").exists()) listOf(DUTCH) else emptyList()
        state.update { it.copy(downloaded = (saved ?: old).toSet() + ENGLISH) }
    }

    /** Asks the translator what is really there. Blocking. */
    fun refresh(context: Context) {
        try {
            val found = Tasks.await(RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java))
            save(context) { found.map { Language(it.language) }.toSet() }
        } catch (e: Exception) {
            Report.add("could not list the languages", e)
        }
    }

    /** Blocking. Does nothing for a language that is there already or on its way. */
    fun download(context: Context, language: Language) {
        var mine = false
        state.update { s ->
            mine = language !in s.downloaded && language !in s.downloading
            if (mine) s.copy(downloading = s.downloading + language, problem = null) else s
        }
        if (!mine) return
        try {
            // Without this, the translator waits for a connection and never says so.
            if (context.getSystemService(ConnectivityManager::class.java).activeNetwork == null) throw IOException("there is no internet connection")
            Tasks.await(RemoteModelManager.getInstance().download(model(language), DownloadConditions.Builder().build()))
            save(context) { it + language }
        } catch (e: Exception) {
            Report.add("could not download ${language.code}", e)
            state.update { it.copy(problem = "Could not download ${language.name}: ${(e.cause ?: e).message}") }
        } finally {
            state.update { it.copy(downloading = it.downloading - language) }
        }
    }

    /** Blocking. */
    fun remove(context: Context, language: Language) {
        try {
            Tasks.await(RemoteModelManager.getInstance().deleteDownloadedModel(model(language)))
            save(context) { it - language }
        } catch (e: Exception) {
            Report.add("could not remove ${language.code}", e)
            state.update { it.copy(problem = "Could not remove ${language.name}: ${(e.cause ?: e).message}") }
        }
    }

    private fun model(language: Language) = TranslateRemoteModel.Builder(language.code).build()

    @Synchronized
    private fun save(context: Context, change: (Set<Language>) -> Set<Language>) {
        state.update { it.copy(downloaded = change(it.downloaded) + ENGLISH) }
        store(context).edit().putStringSet("downloaded", state.value.downloaded.map { it.code }.toSet()).apply()
    }
}

/** From what to what. The two are never the same. */
data class Direction(val from: Language, val to: Language) {
    /** The other way around, or null if the glasses can't show the one or the speech model can't hear the other. */
    fun swapped() = Direction(to, from).takeIf { to in Languages.HEARD && from in Languages.SHOWN }

    /** Choosing the language of the other side turns the two around, as people expect from a translator. */
    fun withFrom(language: Language) = if (language != to) copy(from = language) else swapped() ?: Direction(language, other(language))
    fun withTo(language: Language) = if (language != from) copy(to = language) else swapped() ?: Direction(other(language), language)

    private fun other(language: Language) = if (language != Languages.ENGLISH) Languages.ENGLISH else Language("nl")
}
