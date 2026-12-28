package app.g1translate

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.g1translate.databinding.ItemOptionBinding

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (option in Settings.OPTIONS) {
            val row = ItemOptionBinding.inflate(layoutInflater, list, true)
            fun label() { row.title.text = getString(R.string.option_value, option.title, option.show(settings[option])) }
            row.help.text = option.help
            row.slider.contentDescription = option.title
            row.slider.valueFrom = option.min.toFloat()
            row.slider.valueTo = option.max.toFloat()
            row.slider.stepSize = option.step.toFloat()
            row.slider.setLabelFormatter { option.show(it.toInt()) }
            row.slider.value = settings[option].toFloat()
            row.slider.addOnChangeListener { _, value, _ -> settings[option] = value.toInt(); label() }
            label()
        }
        val scroll = ScrollView(this).apply { addView(list); clipToPadding = false }
        setContentView(scroll)
        val padding = (20 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(padding, padding + bars.top, padding, padding + bars.bottom)
            insets
        }
    }
}
