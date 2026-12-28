package app.g1translate

import android.content.Context
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Values that can be tuned while listening. Everything is read again each time it is used. */
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var live: Boolean
        get() = store.getBoolean("live", true)
        set(value) = store.edit().putBoolean("live", value).apply()

    var direction: Direction
        get() = Direction(Language(store.getString("from", null) ?: "nl"), Language(store.getString("to", null) ?: "en"))
        set(value) = store.edit().putString("from", value.from.code).putString("to", value.to.code).apply()

    /** Leave out what is said in other languages. Saved under its name from when there was only Dutch. */
    var onlyChosen: Boolean
        get() = store.getBoolean("onlyDutch", true)
        set(value) = store.edit().putBoolean("onlyDutch", value).apply()

    var askedAboutBattery: Boolean
        get() = store.getBoolean("askedAboutBattery", false)
        set(value) = store.edit().putBoolean("askedAboutBattery", value).apply()

    /** Recognition ran at about half speed with the screen off on the one phone measured so far. */
    var keepScreenOn: Boolean
        get() = store.getBoolean("keepScreenOn", true)
        set(value) = store.edit().putBoolean("keepScreenOn", value).apply()

    /** The number of the glasses to use, such as 55 in "Even G1_55_L_1A2B3C", or null for any. */
    var pair: String?
        get() = store.getString("pair", null)
        set(value) = store.edit().putString("pair", value).apply()

    /** The glasses that connected last. */
    var lastPair: String?
        get() = store.getString("lastPair", null)
        set(value) = store.edit().putString("lastPair", value).apply()

    var pauseMs by int(PAUSE)
    var lines by int(LINES)
    var updateGapMs by int(UPDATE_GAP)
    var blankAfterSeconds by int(BLANK_AFTER)

    operator fun get(option: Option) = store.getInt(option.key, option.default).coerceIn(option.min, option.max)
    operator fun set(option: Option, value: Int) = store.edit().putInt(option.key, value).apply()

    private fun int(option: Option) = object : ReadWriteProperty<Settings, Int> {
        override fun getValue(thisRef: Settings, property: KProperty<*>) = thisRef[option]
        override fun setValue(thisRef: Settings, property: KProperty<*>, value: Int) { thisRef[option] = value }
    }

    class Option(
        val key: String, val title: String, val help: String,
        val min: Int, val max: Int, val step: Int, val default: Int, val show: (Int) -> String,
    )

    companion object {
        private fun seconds(ms: Int) = "${ms / 1000}.${ms % 1000 / 100}".removeSuffix(".0") + " s"

        val PAUSE = Option(
            "pauseMs", "Pause that ends a sentence",
            "Shorter is faster. Longer keeps slow speakers' sentences whole, which translates better.",
            300, 1500, 100, 600, ::seconds,
        )
        val LINES = Option("lines", "Lines on the glasses", "Fewer lines block less of your view.", 1, 5, 1, 5) { "$it" }
        val UPDATE_GAP = Option(
            "updateGapMs", "Time between text changes",
            "Raise this if the text on the glasses changes too quickly to read.",
            200, 2000, 200, 200, ::seconds,
        )
        val BLANK_AFTER = Option(
            "blankAfterSeconds", "Clear the glasses after silence", "How long the last text stays.",
            5, 60, 5, 15,
        ) { "$it s" }

        val OPTIONS = listOf(PAUSE, LINES, UPDATE_GAP, BLANK_AFTER)
    }
}
