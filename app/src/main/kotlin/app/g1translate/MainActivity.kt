package app.g1translate

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.g1translate.databinding.ActivityMainBinding
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var view: ActivityMainBinding
    private val models by lazy { Models(applicationContext) }
    private val settings by lazy { Settings(this) }
    private var afterPermission: (() -> Unit)? = null

    private val askPermission = registerForActivityResult(RequestMultiplePermissions()) {
        val action = afterPermission
        afterPermission = null
        if (missing(needed(forListening = true)).any { p -> it[p] == false }) {
            Ui.update { s -> s.copy(problem = "Allow the microphone and nearby devices in Android settings to continue.") }
        } else {
            action?.invoke()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = ActivityMainBinding.inflate(layoutInflater)
        setContentView(view.root)
        val padding = view.root.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(view.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(top = padding + bars.top, bottom = padding + bars.bottom)
            insets
        }

        view.live.isChecked = settings.live
        view.live.setOnCheckedChangeListener { _, on -> settings.live = on }
        view.main.setOnClickListener { onMainButton() }
        view.test.setOnClickListener {
            withPermissions(forListening = false) { start(TranslateService.ACTION_TEST) }
        }
        view.log.setOnClickListener { shareReport() }
        showLog(savedInstanceState?.getBoolean("log") ?: false)
        view.details.setOnClickListener { showLog(view.logScroll.visibility != View.VISIBLE) }
        view.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        view.update.setOnClickListener { onUpdateButton() }
        view.battery.setOnClickListener { askForNoPauses() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(Ui.state, setup) { ui, setup -> ui to setup }.collect { (ui, setup) -> render(ui, setup) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (Ui.state.value.phase == Phase.LISTENING) renderLive()
                    delay(100)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { Updates.state.collect(::renderUpdate) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { Report.count.collect { renderLog() } }
        }
        if (savedInstanceState == null) background.launch { Updates.check(applicationContext, quiet = true) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("log", view.logScroll.visibility == View.VISIBLE)
    }

    override fun onResume() {
        super.onResume()
        // Comes back here after the question about the battery, too.
        view.battery.visibility = if (models.ready && !mayAlwaysRun()) View.VISIBLE else View.GONE
    }

    private fun mayAlwaysRun() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /** The app needs this to keep hearing with the screen off, and is not in the Play Store, which limits it. */
    @SuppressLint("BatteryLife")
    private fun askForNoPauses() =
        startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null)))

    private fun renderLive() {
        val now = Live.now()
        view.headline.text = Live.headline(now)
        // From a quiet room, around -65 dB, to loud speech close by.
        view.level.progress = ((Microphone.decibels(Live.level) + 65) * 2).toInt().coerceIn(0, 100)
        stage(view.stageHear, Live.speaking)
        stage(view.stageRecognise, Live.recent(Live.recognising, now))
        stage(view.stageTranslate, Live.recent(Live.translating, now))
        view.stageGlasses.text = Live.glasses(now)
        stage(view.stageGlasses, Live.glassesConnected)
    }

    private fun stage(chip: TextView, on: Boolean) {
        if (chip.isActivated == on && chip.tag != null) return
        chip.tag = on
        chip.isActivated = on
        chip.setTextColor(
            MaterialColors.getColor(chip, if (on) MaterialR.attr.colorOnPrimary else MaterialR.attr.colorOnSurfaceVariant),
        )
    }

    private fun showLog(show: Boolean) {
        view.logScroll.visibility = if (show) View.VISIBLE else View.GONE
        view.details.text = if (show) "Hide connection log" else "Show connection log"
        renderLog()
    }

    private fun renderLog() {
        if (view.logScroll.visibility != View.VISIBLE) return
        view.logText.text = Report.text(last = 150).ifEmpty { "Nothing yet. Tap Test glasses to start." }
        view.logScroll.post { view.logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun onMainButton() {
        when {
            !models.ready -> startSetup()
            Ui.state.value.phase != Phase.IDLE -> stopService(TranslateService.intent(this, TranslateService.ACTION_STOP))
            else -> withPermissions(forListening = true) { start(TranslateService.ACTION_LISTEN) }
        }
    }

    private fun start(action: String) {
        Ui.update { it.copy(problem = null) }
        startForegroundService(
            TranslateService.intent(this, action).putExtra(TranslateService.EXTRA_LIVE, view.live.isChecked),
        )
    }

    private fun onUpdateButton() {
        val app = applicationContext
        val available = (Updates.state.value as? Updates.State.Available)?.update
        when {
            available == null -> background.launch { Updates.check(app, quiet = false) }
            Ui.state.value.phase != Phase.IDLE -> Ui.update { it.copy(problem = "Stop listening first, then update.") }
            else -> background.launch { Updates.install(app, available) }
        }
    }

    private fun renderUpdate(state: Updates.State) {
        view.update.isEnabled = !state.busy
        view.update.text = when (state) {
            is Updates.State.Idle -> state.message ?: "Check for updates"
            is Updates.State.Available -> "Update to ${state.update.versionName}"
            Updates.State.Checking -> "Checking for updates"
            is Updates.State.Downloading -> "Downloading update: ${state.percent}%"
            Updates.State.Installing -> "Installing update"
        }
    }

    private fun startSetup() {
        if (setup.value.running) return
        setup.value = Setup(running = true, step = "Starting download")
        val models = models
        background.launch {
            setup.value = try {
                models.download { step, percent -> setup.value = Setup(true, step, percent) }
                Setup()
            } catch (e: Exception) {
                Report.add("setup failed", e)
                Setup(step = "Setup did not finish: ${(e.cause ?: e).message}")
            }
        }
    }

    private fun render(ui: UiState, setup: Setup) {
        val ready = models.ready
        view.status.text = ui.problem ?: when {
            setup.running && setup.percent >= 0 -> "${setup.step}: ${setup.percent}%"
            setup.step.isNotEmpty() -> setup.step
            !ready -> "First, download the languages once (about 520 MB, use Wi-Fi). After that, no internet is needed."
            ui.phase == Phase.STARTING -> "Getting ready"
            ui.phase == Phase.LISTENING -> "Listening. You can turn the screen off."
            else -> "Ready"
        }
        val listening = ui.phase == Phase.LISTENING
        view.livePanel.visibility = if (listening) View.VISIBLE else View.GONE
        view.status.visibility = if (listening && ui.problem == null) View.GONE else View.VISIBLE
        view.glasses.text = ui.glasses
        view.progress.visibility = if (setup.running) View.VISIBLE else View.GONE
        if (setup.running) {
            if (setup.percent < 0) {
                if (!view.progress.isIndeterminate) {
                    view.progress.visibility = View.INVISIBLE
                    view.progress.isIndeterminate = true
                    view.progress.visibility = View.VISIBLE
                }
            } else {
                view.progress.setProgressCompat(setup.percent, false)
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        view.main.isEnabled = !setup.running
        view.main.text = when {
            !ready -> "Download languages"
            ui.phase == Phase.IDLE -> "Start listening"
            else -> "Stop"
        }
        view.live.isEnabled = ui.phase == Phase.IDLE

        val atBottom = !view.scroll.canScrollVertically(1)
        val transcript = ui.captions.joinToString("\n\n") { "${it.english}\n${it.source}" }
        if (view.transcript.text.toString() != transcript) {
            view.transcript.text = transcript
            if (atBottom) view.scroll.post { view.scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // Permissions

    private fun needed(forListening: Boolean) =
        listOf(BLUETOOTH_SCAN, BLUETOOTH_CONNECT) + if (forListening) listOf(RECORD_AUDIO) else emptyList()

    private fun missing(permissions: List<String>) = permissions.filter { checkSelfPermission(it) != PERMISSION_GRANTED }

    private fun withPermissions(forListening: Boolean, action: () -> Unit) {
        val missing = missing(needed(forListening))
        if (missing.isEmpty()) return action()
        afterPermission = action
        askPermission.launch((missing + POST_NOTIFICATIONS).toTypedArray())
    }

    private fun shareReport() {
        val report = "G1 Translate ${packageManager.getPackageInfo(packageName, 0).versionName}, " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, " +
            "battery limits ${if (mayAlwaysRun()) "off" else "on"}\n\n${Report.text()}"
        startActivity(
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null),
        )
    }

    private data class Setup(val running: Boolean = false, val step: String = "", val percent: Int = -1)

    private companion object {
        /** Outlives the screen, so turning the phone doesn't restart the download. */
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val setup = MutableStateFlow(Setup())
    }
}
