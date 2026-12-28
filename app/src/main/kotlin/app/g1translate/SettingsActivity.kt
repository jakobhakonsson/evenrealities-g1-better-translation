package app.g1translate

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.g1translate.core.G1Protocol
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
        addGlassesChoice(settings, list)
        val scroll = ScrollView(this).apply { addView(list); clipToPadding = false }
        setContentView(scroll)
        val padding = (20 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(padding, padding + bars.top, padding, padding + bars.bottom)
            insets
        }
    }

    /** Only shown when the phone knows more than one pair of G1 glasses. */
    private fun addGlassesChoice(settings: Settings, list: LinearLayout) {
        if (checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) return
        val known = getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
            .mapNotNull { G1Protocol.parseName(it.name)?.pair }.distinct().sorted()
        if (known.size < 2 && settings.pair == null) return
        list.addView(TextView(this).apply {
            text = getString(R.string.which_glasses)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        })
        val group = RadioGroup(this)
        for (pair in listOf(null) + (known + listOfNotNull(settings.pair)).distinct()) {
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = if (pair == null) getString(R.string.any_glasses) else getString(R.string.glasses_number, pair)
                minHeight = (48 * resources.displayMetrics.density).toInt()
                isChecked = settings.pair == pair
                setOnCheckedChangeListener { _, on -> if (on) settings.pair = pair }
            })
        }
        list.addView(group)
    }
}
