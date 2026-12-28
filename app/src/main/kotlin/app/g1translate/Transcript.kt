package app.g1translate

import android.content.ClipData
import android.content.ClipboardManager
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.g1translate.core.Caption
import app.g1translate.databinding.ItemCaptionBinding

/** The conversation, one row per caption. Hold a row to copy it. Text that may still change is dimmed. */
class Transcript : ListAdapter<Caption, Transcript.Row>(Difference) {
    class Row(val view: ItemCaptionBinding) : RecyclerView.ViewHolder(view.root)

    override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
        Row(ItemCaptionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(row: Row, position: Int) {
        val caption = getItem(position)
        row.view.translation.text = caption.translation
        row.view.original.text = caption.source
        row.view.translation.alpha = if (caption.isFinal) 1f else 0.65f
        row.view.root.setOnLongClickListener { view ->
            // Android shows its own note that something was copied.
            view.context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Translation", text(caption)))
            true
        }
    }

    private object Difference : DiffUtil.ItemCallback<Caption>() {
        override fun areItemsTheSame(old: Caption, new: Caption) = old.id == new.id
        override fun areContentsTheSame(old: Caption, new: Caption) = old == new
        // Without this, a row that is still growing would flash with every change.
        override fun getChangePayload(old: Caption, new: Caption) = Unit
    }

    companion object {
        fun text(caption: Caption) = "${caption.source}\n${caption.translation}"
    }
}
