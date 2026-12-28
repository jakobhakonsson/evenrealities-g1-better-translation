package app.g1translate

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import app.g1translate.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var view: ActivityMainBinding
    private val models by lazy { Models(applicationContext) }
    private val settings by lazy { Settings(this) }
    private val transcript = Transcript()
    private var following = true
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

        view.main.setOnClickListener { onMainButton() }
        view.test.setOnClickListener {
            withPermissions(forListening = false) { start(TranslateService.ACTION_TEST) }
        }
        showLog(savedInstanceState?.getBoolean("log") ?: false)
        view.details.setOnClickListener { showLog(view.logScroll.visibility != View.VISIBLE) }
        view.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        view.transcript.adapter = transcript
        view.transcript.itemAnimator = null
        // Stays at the newest text, until someone scrolls up to read.
        view.transcript.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(list: RecyclerView, dx: Int, dy: Int) {
                if (!list.canScrollVertically(1)) follow(true) else if (dy < 0) follow(false)
            }
        })
        view.transcript.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            // Only for a new size: scrolling causes a layout as well, and would go round in circles.
            if (following && bottom - top != oldBottom - oldTop) toNewest()
        }
        view.clear.setOnClickListener { Ui.update { it.copy(captions = emptyList()) } }
        view.share.setOnClickListener { shareTranscript() }
        view.newest.setOnClickListener { follow(true); toNewest() }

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
            repeatOnLifecycle(Lifecycle.State.STARTED) { Updates.state.collect { view.updateDot.visibility = if (it is Updates.State.Available) View.VISIBLE else View.GONE } }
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

    private fun follow(on: Boolean) {
        following = on
        view.newest.visibility = if (on) View.GONE else View.VISIBLE
    }

    /** Posted, because a list cannot scroll while it is being laid out. */
    private fun toNewest() = view.transcript.post {
        // Far more than needed, because the last row can be taller than the list.
        if (transcript.itemCount > 0) {
            view.transcript.scrollToPosition(transcript.itemCount - 1)
            view.transcript.post { view.transcript.scrollBy(0, 100_000) }
        }
    }

    private fun shareTranscript() = startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, Ui.state.value.captions.joinToString("\n\n", transform = Transcript::text)),
            null,
        ),
    )

    override fun onStart() {
        super.onStart()
        follow(true)
        toNewest()
    }

    private fun renderLive() {
        val now = Live.now()
        view.headline.text = Live.headline(now)
        // From a quiet room, around -65 dB, to loud speech close by.
        view.level.progress = ((Microphone.decibels(Live.level) + 65) * 2).toInt().coerceIn(0, 100)
    }

    private fun showLog(show: Boolean) {
        view.logScroll.visibility = if (show) View.VISIBLE else View.GONE
        view.details.text = if (show) "Hide log" else "Show log"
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
            else -> withPermissions(forListening = true) {
                start(TranslateService.ACTION_LISTEN)
                // Once, at the moment it starts to matter. It is in the settings, too.
                if (!settings.askedAboutBattery && !SettingsActivity.mayAlwaysRun(this)) explainBattery()
            }
        }
    }

    private fun explainBattery() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Keep listening with the screen off?")
            .setMessage(
                "To save battery, Android can pause this app while you use another app or the screen is off. " +
                    "You would then miss parts of the conversation.\n\n" +
                    "Android will ask you to confirm. The app only listens after you tap Start listening.",
            )
            .setPositiveButton("Continue") { _, _ -> startActivity(SettingsActivity.batteryQuestion(this)) }
            .setNegativeButton("Not now", null)
            .show()
        settings.askedAboutBattery = true
    }

    private fun start(action: String) {
        Ui.update { it.copy(problem = null) }
        startForegroundService(
            TranslateService.intent(this, action).putExtra(TranslateService.EXTRA_LIVE, settings.live),
        )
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
        val keepOn = setup.running || listening && settings.keepScreenOn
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
        }
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view.main.isEnabled = !setup.running
        view.main.text = when {
            !ready -> "Download languages"
            ui.phase == Phase.IDLE -> "Start listening"
            else -> "Stop"
        }

        view.empty.visibility = if (ui.captions.isEmpty() && ready) View.VISIBLE else View.GONE
        view.after.visibility = if (ui.captions.isNotEmpty() && ui.phase == Phase.IDLE) View.VISIBLE else View.GONE
        view.test.isEnabled = ui.phase == Phase.IDLE
        if (ui.captions != transcript.currentList) transcript.submitList(ui.captions) { if (following) toNewest() }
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

    private data class Setup(val running: Boolean = false, val step: String = "", val percent: Int = -1)

    private companion object {
        /** Outlives the screen, so turning the phone doesn't restart the download. */
        val background = Updates.background
        val setup = MutableStateFlow(Setup())
    }
}
