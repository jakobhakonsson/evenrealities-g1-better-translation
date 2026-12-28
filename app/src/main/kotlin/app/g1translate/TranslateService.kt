package app.g1translate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import app.g1translate.core.Caption
import app.g1translate.core.CaptionScreen
import app.g1translate.core.CaptionSource
import app.g1translate.core.G1Text
import app.g1translate.core.LocalCaptionSource
import app.g1translate.core.ParakeetSpeech
import app.g1translate.core.Segmenter
import app.g1translate.core.SileroDetector
import kotlin.concurrent.thread

/** Keeps listening, translating and the glasses link going while the screen is off. */
class TranslateService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private var glasses: G1Glasses? = null
    private var listener: Thread? = null
    @Volatile private var listening = false
    private var destroyed = false
    private val settings by lazy { Settings(this) }
    private val screen = CaptionScreen { settings.lines }
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Translating", NotificationManager.IMPORTANCE_LOW),
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "g1translate:listening")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TEST -> {
                goForeground(listening || listener != null)
                connect()
                // Not blanked until a while after the glasses are connected, which can itself take a while.
                if (listener == null) glasses?.show(testScreen)
            }
            ACTION_LISTEN -> {
                goForeground(true)
                connect()
                if (listener == null) startListening(intent.getBooleanExtra(EXTRA_LIVE, true))
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        listening = false
        main.removeCallbacksAndMessages(null)
        val oldGlasses = glasses
        thread(name = "stop-glasses") { oldGlasses?.close() }
        if (wakeLock.isHeld) wakeLock.release()
        Ui.update { it.copy(phase = Phase.IDLE, glasses = "Glasses: not connected") }
    }

    private fun connect() {
        if (glasses == null) glasses = G1Glasses(this, settings) { status, connected ->
            Report.add(status)
            main.post {
                if (destroyed) return@post
                Ui.update { it.copy(glasses = status) }
                if (connected && listener == null) show(testScreen)
            }
        }
    }

    private fun show(text: String) {
        glasses?.show(text)
        main.removeCallbacks(blank)
        main.postDelayed(blank, settings.blankAfterSeconds * 1000L)
    }

    /** Clears the view once nobody has spoken for a while. After a test, disconnects too. */
    private val blank = Runnable {
        screen.clear()
        if (listener == null) stopSelf() else glasses?.show("")
    }

    private fun startListening(live: Boolean) {
        listening = true
        wakeLock.acquire(MAX_SESSION_MS)
        Ui.update { it.copy(phase = Phase.STARTING, problem = null, captions = emptyList()) }
        listener = thread(name = "microphone") {
            try {
                listen(live)
            } catch (e: Throwable) {
                Report.add("listening failed", e)
                Ui.update { it.copy(problem = "Listening stopped: ${e.message ?: e.javaClass.simpleName}") }
            }
            main.post { stopSelf() }
        }
    }

    private fun listen(live: Boolean) {
        busy.acquire()
        try {
            val models = Models(this)
            val begin = System.nanoTime()
            SileroDetector(models.detectorFile).use { detector ->
                val onlyDutch = if (settings.onlyDutch) models.onlyDutch() else null
                val speechModel =
                    if (onlyDutch == null) ParakeetSpeech(models.speechFolder, THREADS)
                    else ParakeetSpeech(models.speechFolder, THREADS, models.dutchJoiner())
                speechModel.use { speech ->
                    GoogleTranslator().use { translator ->
                        speech.transcribe(FloatArray(Segmenter.SAMPLE_RATE)) // The first run is slow.
                        translator.translate("Hallo.")
                        Report.add("engines ready in ${(System.nanoTime() - begin) / 1_000_000} ms, live=$live, only Dutch=${onlyDutch != null}")
                        if (!listening) return
                        val looks = Looks()
                        lateinit var captions: CaptionSource
                        val microphone = Microphone(this, { listening }, ::onMicrophone, looks::summary) { captions.feed(it) }
                        captions = LocalCaptionSource(
                            { window ->
                                detector.probability(window).also { microphone.speechChance = maxOf(microphone.speechChance, it) }
                            },
                            { samples -> Live.recognise { speech.transcribe(samples) } },
                            { text -> Live.translate { translator.translate(text) } },
                            live,
                            pauseMs = { settings.pauseMs },
                            onCaption = { caption -> main.post { onCaption(caption) } },
                            onError = { e ->
                                Report.add("engine error", e)
                                Ui.update { it.copy(problem = "Something went wrong: ${e.message}") }
                            },
                            onTiming = { audio, decode, _ -> looks.add(audio, decode) },
                            filter = { text -> onlyDutch?.keep(text)?.also { if (it.length < text.length) looks.leftOut() } ?: text },
                            onUnclear = {
                                Live.unclearAt = Live.now()
                                looks.unclear()
                            },
                            onSpeaking = { speaking ->
                                Live.speaking = speaking
                                Live.lastSpeech = Live.now()
                            },
                        )
                        captions.use { microphone.run() }
                    }
                }
            }
        } finally {
            busy.release()
        }
    }

    private fun onMicrophone() {
        Live.startListening()
        Ui.update { it.copy(phase = Phase.LISTENING) }
        main.post { if (listening) show("Listening...") }
    }

    private fun onCaption(caption: Caption) {
        Ui.addCaption(caption)
        if (!listening) return
        val before = screen.render()
        screen.update(caption)
        val after = screen.render()
        // An empty caption takes words back. It is no reason to keep old text in view for longer.
        if (caption.english.isNotBlank() || after != before) show(after)
    }

    /** How recognition kept up since the last line in the report. */
    private class Looks {
        private var count = 0
        private var audioMs = 0L
        private var tookMs = 0L
        private var longestMs = 0
        private var slowestMs = 0
        private var foreign = 0

        private var unclear = 0

        @Synchronized fun leftOut() { foreign++ }

        @Synchronized fun unclear() { unclear++ }

        @Synchronized fun add(audio: Int, took: Int) {
            count++
            audioMs += audio
            tookMs += took
            longestMs = maxOf(longestMs, audio)
            slowestMs = maxOf(slowestMs, took)
        }

        @Synchronized fun summary(): String {
            if (count == 0) return ", nothing to recognise"
            val text = ", recognised $count times, ${tookMs * 1000 / audioMs.coerceAtLeast(1)} ms per second of sound, " +
                "longest $longestMs ms, slowest $slowestMs ms, other language $foreign times, nothing to show $unclear times"
            count = 0; audioMs = 0; tookMs = 0; longestMs = 0; slowestMs = 0; foreign = 0; unclear = 0
            return text
        }
    }

    private fun goForeground(microphone: Boolean) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(if (microphone) "Listening for Dutch" else "Testing glasses")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (microphone) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(1, notification, type)
    }

    companion object {
        const val ACTION_LISTEN = "listen"
        const val ACTION_TEST = "test"
        const val ACTION_STOP = "stop"
        const val EXTRA_LIVE = "live"
        private val testScreen =
            G1Text.wrap("Hello from your phone! If you can read this, the glasses work.").joinToString("\n")
        private const val CHANNEL = "translating"
        private const val THREADS = 4
        private const val MAX_SESSION_MS = 4 * 60 * 60 * 1000L

        /** Only one copy of the speech model fits comfortably in memory. */
        private val busy = java.util.concurrent.Semaphore(1)

        fun intent(context: Context, action: String) =
            Intent(context, TranslateService::class.java).setAction(action)
    }
}
