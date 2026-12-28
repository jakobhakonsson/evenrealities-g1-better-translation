package app.g1translate

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.g1translate.databinding.ActivityLanguageBinding
import app.g1translate.databinding.ItemLanguageBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** The list behind both language buttons. The icon downloads or removes; the row itself chooses. */
class LanguageActivity : AppCompatActivity() {
    private lateinit var view: ActivityLanguageBinding
    private val settings by lazy { Settings(this) }
    private val from by lazy { intent.getBooleanExtra(EXTRA_FROM, true) }
    private val rows = Rows()

    /** A tapped language that is still on its way. It is chosen once it is there. */
    private var wanted: Language? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = ActivityLanguageBinding.inflate(layoutInflater)
        setContentView(view.root)
        ViewCompat.setOnApplyWindowInsetsListener(view.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        view.title.text = getString(if (from) R.string.translate_from else R.string.translate_to)
        view.note.text = getString(if (from) R.string.about_heard else R.string.about_shown)
        view.list.adapter = rows
        view.list.itemAnimator = null
        view.search.setOnClickListener { search(true) }
        view.back.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        onBackPressedDispatcher.addCallback(this) { if (searching) search(false) else finish() }
        view.query.doAfterTextChanged { render(Languages.state.value) }
        wanted = savedInstanceState?.getString("wanted")?.let(::Language)

        Languages.load(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { Languages.state.collect(::render) }
        }
        if (savedInstanceState == null) {
            Languages.state.value = Languages.state.value.copy(problem = null)
            val app = applicationContext
            Updates.background.launch { Languages.refresh(app) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("wanted", wanted?.code)
    }

    private val searching get() = view.query.visibility == View.VISIBLE

    private fun search(on: Boolean) {
        view.query.visibility = if (on) View.VISIBLE else View.GONE
        view.title.visibility = if (on) View.GONE else View.VISIBLE
        view.search.visibility = if (on) View.INVISIBLE else View.VISIBLE
        val keyboard = getSystemService(InputMethodManager::class.java)
        if (on) {
            view.query.requestFocus()
            keyboard.showSoftInput(view.query, 0)
        } else {
            keyboard.hideSoftInputFromWindow(view.query.windowToken, 0)
            view.query.setText("")
        }
    }

    private fun render(state: Languages.State) {
        wanted?.let {
            if (it in state.downloaded) return choose(it)
            if (it !in state.downloading && state.problem != null) wanted = null
        }
        val direction = settings.direction
        val chosen = if (from) direction.from else direction.to
        val found = (if (from) Languages.HEARD else Languages.SHOWN).filter { it.matches(view.query.text.toString()) }
        val (here, rest) = found.partition { it in state.downloaded }
        fun row(language: Language) = Row(
            language, language == chosen,
            when (language) {
                in state.downloading -> Action.BUSY
                !in state.downloaded -> Action.DOWNLOAD
                Languages.ENGLISH, direction.from, direction.to -> Action.NONE
                else -> Action.REMOVE
            },
        )
        rows.submitList(
            buildList {
                if (here.isNotEmpty()) add(Row(heading = getString(R.string.on_this_phone)))
                here.mapTo(this, ::row)
                if (rest.isNotEmpty()) add(Row(heading = getString(R.string.to_download)))
                rest.mapTo(this, ::row)
            },
        )
        view.nothing.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        view.problem.text = state.problem
        view.problem.visibility = if (state.problem == null) View.GONE else View.VISIBLE
    }

    private fun choose(language: Language) {
        wanted = null
        val old = settings.direction
        settings.direction = if (from) old.withFrom(language) else old.withTo(language)
        setResult(RESULT_OK)
        finish()
    }

    private fun download(language: Language) {
        val app = applicationContext
        Updates.background.launch { Languages.download(app, language) }
    }

    private fun onRow(row: Row) {
        val language = row.language ?: return
        if (language in Languages.state.value.downloaded) return choose(language)
        wanted = language
        download(language)
    }

    private fun onAction(row: Row) {
        val language = row.language ?: return
        if (row.action == Action.DOWNLOAD) download(language)
        if (row.action == Action.REMOVE) {
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.remove_language, language.name))
                .setMessage(R.string.remove_language_help)
                .setPositiveButton(R.string.remove) { _, _ ->
                    val app = applicationContext
                    Updates.background.launch { Languages.remove(app, language) }
                }
                .setNegativeButton(R.string.keep, null)
                .show()
        }
    }

    private enum class Action { NONE, DOWNLOAD, BUSY, REMOVE }

    private data class Row(
        val language: Language? = null, val chosen: Boolean = false, val action: Action = Action.NONE, val heading: String? = null,
    )

    private inner class Rows : ListAdapter<Row, Rows.Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(old: Row, new: Row) = old.language == new.language && old.heading == new.heading
        override fun areContentsTheSame(old: Row, new: Row) = old == new
    }) {
        inner class Holder(val item: ItemLanguageBinding) : RecyclerView.ViewHolder(item.root)

        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            Holder(ItemLanguageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            val item = holder.item
            item.heading.visibility = if (row.heading != null) View.VISIBLE else View.GONE
            item.heading.text = row.heading
            item.row.visibility = if (row.language != null) View.VISIBLE else View.GONE
            val language = row.language ?: return
            item.name.text = language.name
            item.row.isActivated = row.chosen
            item.row.isSelected = row.chosen
            item.check.visibility = if (row.chosen) View.VISIBLE else View.INVISIBLE
            item.row.setOnClickListener { onRow(row) }
            item.busy.visibility = if (row.action == Action.BUSY) View.VISIBLE else View.GONE
            item.busy.contentDescription = getString(R.string.downloading_language, language.name)
            val button = row.action == Action.DOWNLOAD || row.action == Action.REMOVE
            item.action.visibility = if (button) View.VISIBLE else View.GONE
            if (!button) return
            val download = row.action == Action.DOWNLOAD
            item.action.setImageResource(if (download) R.drawable.ic_download else R.drawable.ic_delete)
            item.action.contentDescription = getString(if (download) R.string.download_language else R.string.remove_language_short, language.name)
            item.action.setOnClickListener { onAction(row) }
        }
    }

    companion object {
        private const val EXTRA_FROM = "from"
        fun intent(context: Context, from: Boolean) = Intent(context, LanguageActivity::class.java).putExtra(EXTRA_FROM, from)
    }
}
