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
    private var restart = false
    /** Caption numbers start here, so that those from before a change of language stay as they are. */
    private var firstCaption = 0L
    private val settings by lazy { Settings(this) }
    private val screen = CaptionScreen { settings.lines }
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Translating", NotificationManager.IMPORTANCE_LOW),
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "g1translate:listening").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                goForeground(listener != null)
                connect()
            }
            ACTION_LISTEN -> {
                goForeground(true)
                connect()
                Ui.update { it.copy(captions = emptyList()) }
                if (listener == null) startListening()
                else if (!listening) restart = true // Still finishing the last session.
            }
            ACTION_LANGUAGE -> if (listening) {
                // The engines are for one language, so they are closed first and then opened again.
                restart = true
                listening = false
                Ui.update { it.copy(phase = Phase.STARTING) }
            } else if (listener == null && glasses == null) stopSelf()
            ACTION_STOP -> {
                restart = false
                listening = false
                Ui.update { it.copy(phase = Phase.IDLE) }
                if (listener == null) onIdle()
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
        Ui.update { it.copy(phase = Phase.IDLE, glasses = if (it.glasses == Link.FAILED) Link.FAILED else Link.NONE) }
    }

    private fun connect() {
        val known = glasses
        if (known != null) {
            if (Ui.state.value.glasses == Link.FAILED) known.retry()
            return
        }
        Ui.update { it.copy(glasses = Link.CONNECTING) }
        glasses = G1Glasses(this, settings) { status, link ->
            Report.add(status)
            main.post { if (!destroyed) onLink(link, status) }
        }
    }

    private fun onLink(link: Link, status: String) {
        val before = Ui.state.value.glasses
        val help = if (status == G1Glasses.BLUETOOTH_OFF) "Turn on Bluetooth and try again." else CONNECT_HELP
        Ui.update { it.copy(glasses = link, glassesHelp = help) }
        if (listener != null) return
        when {
            link == Link.CONNECTED && before != Link.CONNECTED -> {
                show(testScreen)
                onIdle()
            }
            // Without anything to show there is no reason to keep trying.
            link == Link.FAILED -> stopSelf()
            link == Link.CONNECTING && before == Link.CONNECTED -> stopSelf()
        }
    }

    private fun show(text: String) {
        glasses?.show(text)
        main.removeCallbacks(blank)
        main.postDelayed(blank, settings.blankAfterSeconds * 1000L)
    }

    /** Clears the view once nobody has spoken for a while. */
    private val blank = Runnable {
        screen.clear()
        glasses?.show("")
    }

    /** Not listening: the glasses stay connected for the next time, but not forever. */
    private fun onIdle() {
        if (wakeLock.isHeld) wakeLock.release()
        Ui.update { it.copy(phase = Phase.IDLE) }
        if (Ui.state.value.glasses != Link.CONNECTED) return stopSelf()
        goForeground(false)
        main.removeCallbacks(disconnect)
        main.postDelayed(disconnect, IDLE_MS)
    }

    private val disconnect = Runnable { stopSelf() }

    private fun startListening() {
        listening = true
        main.removeCallbacks(disconnect)
        firstCaption = (Ui.state.value.captions.maxOfOrNull { it.id } ?: -1) + 1
        screen.clear()
        wakeLock.acquire(MAX_SESSION_MS)
        Ui.update { it.copy(phase = Phase.STARTING, problem = null) }
        listener = thread(name = "microphone") {
            try {
                listen(settings.live, settings.direction, firstCaption)
            } catch (e: Throwable) {
                Report.add("listening failed", e)
                Ui.update { it.copy(problem = "Listening stopped: ${e.message ?: e.javaClass.simpleName}") }
            }
            main.post {
                listener = null
                if (destroyed) return@post
                if (!restart) return@post onIdle()
                restart = false
                getSystemService(NotificationManager::class.java).notify(1, notification(true))
                startListening()
            }
        }
    }

    private fun listen(live: Boolean, direction: Direction, firstCaption: Long) {
        busy.acquire()
        try {
            if (!listening) return // Stopped or changed again while waiting.
            val models = Models(this)
            Live.language = direction.from.name
            val begin = System.nanoTime()
            SileroDetector(models.detectorFile).use { detector ->
                val only = if (settings.onlyChosen) models.only(direction.from) else null
                val speechModel =
                    if (only == null) ParakeetSpeech(models.speechFolder, THREADS)
                    else ParakeetSpeech(models.speechFolder, THREADS, models.joinerFor(direction.from))
                speechModel.use { speech ->
                    GoogleTranslator(direction).use { translator ->
                        speech.transcribe(FloatArray(Segmenter.SAMPLE_RATE)) // The first run is slow.
                        translator.translate("Hallo.")
                        Report.add("engines ready in ${(System.nanoTime() - begin) / 1_000_000} ms, live=$live, ${direction.from.code} to ${direction.to.code}, other languages ${if (only == null) "shown" else "left out"}")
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
                            onCaption = { caption -> main.post { onCaption(caption.copy(id = caption.id + firstCaption)) } },
                            onError = { e ->
                                Report.add("engine error", e)
                                Ui.update { it.copy(problem = "Something went wrong: ${e.message}") }
                            },
                            onTiming = { audio, decode, _ -> looks.add(audio, decode) },
                            filter = { text -> only?.keep(text)?.also { if (it.length < text.length) looks.leftOut() } ?: text },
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
        if (caption.translation.isNotBlank() || after != before) show(after)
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
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (microphone) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(1, notification(microphone), type)
    }

    private fun notification(microphone: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, if (microphone) 1 else 2, intent(this, if (microphone) ACTION_STOP else ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(if (microphone) "Listening for ${settings.direction.from.name}" else "Glasses linked")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (microphone) "Stop" else "Disconnect", stop).build())
            .build()
    }

    companion object {
        const val ACTION_LISTEN = "listen"
        const val ACTION_CONNECT = "connect"
        const val ACTION_DISCONNECT = "disconnect"
        const val ACTION_STOP = "stop"
        const val ACTION_LANGUAGE = "language"
        private val testScreen =
            G1Text.wrap("Hello from your phone! If you can read this, the glasses work.").joinToString("\n")
        private const val CHANNEL = "translating"
        private const val CONNECT_HELP =
            "Could not reach your glasses. Take them out of the case, force stop the Even app, and switch Bluetooth off and on."
        private const val IDLE_MS = 30 * 60 * 1000L
        private const val THREADS = 4
        private const val MAX_SESSION_MS = 4 * 60 * 60 * 1000L

        /** Only one copy of the speech model fits comfortably in memory. */
        private val busy = java.util.concurrent.Semaphore(1)

        fun intent(context: Context, action: String) =
            Intent(context, TranslateService::class.java).setAction(action)
    }
}
