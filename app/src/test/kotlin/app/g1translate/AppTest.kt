package app.g1translate

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.robolectric.RuntimeEnvironment
import androidx.recyclerview.widget.RecyclerView
import app.g1translate.core.Caption
import app.g1translate.core.ParakeetSpeech
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import com.google.android.material.slider.Slider
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @After fun reset() { Ui.state.value = UiState(); Languages.state.value = Languages.State() }

    private fun pretendInstalled() {
        Models(app).speechFolder.mkdirs()
        File(app.filesDir, "translation-ready").createNewFile() // As version 0.7 left it.
    }

    private fun open() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        .also { shadowOf(Looper.getMainLooper()).idle() }

    @Test fun `first start offers the download`() {
        val activity = open()
        assertEquals("Download languages", activity.findViewById<Button>(R.id.main).text)
        assertTrue(activity.findViewById<TextView>(R.id.status).text.contains("550 MB"))
    }

    @Test fun `start asks for permissions first, then starts listening`() {
        pretendInstalled()
        val activity = open()
        val button = activity.findViewById<Button>(R.id.main)
        assertEquals("Start listening", button.text)
        button.performClick()
        assertNull(shadowOf(app).nextStartedService)

        shadowOf(app).grantPermissions(BLUETOOTH_SCAN, BLUETOOTH_CONNECT, RECORD_AUDIO, POST_NOTIFICATIONS)
        button.performClick()
        assertEquals(TranslateService.ACTION_LISTEN, shadowOf(app).nextStartedService.action)

        // The first time, it explains why Android should not pause the app, and then lets Android ask.
        val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        assertTrue(dialog.isShowing)
        System.getenv("SHOT")?.let { shadowOf(Looper.getMainLooper()).idle(); shot(dialog.window!!.decorView, "$it/dialog.png") }
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            shadowOf(activity).nextStartedActivityForResult.intent.action,
        )
        assertTrue(Settings(app).askedAboutBattery)
    }

    @Test fun `the glasses box is one button, with a log only after a failure`() {
        val activity = open()
        fun shown(id: Int) = activity.findViewById<View>(id).isShown
        fun become(link: Link) { Ui.update { it.copy(glasses = link, glassesHelp = "Could not reach your glasses.") }; shadowOf(Looper.getMainLooper()).idle() }
        val connect = activity.findViewById<Button>(R.id.connect)
        assertEquals("Connect glasses", connect.text)
        assertTrue(connect.isEnabled && !shown(R.id.details))
        become(Link.CONNECTING)
        assertTrue(!connect.isEnabled && !shown(R.id.details))
        become(Link.FAILED)
        assertTrue(connect.isEnabled && shown(R.id.details) && !shown(R.id.copyLog))
        activity.findViewById<Button>(R.id.details).performClick()
        Report.add("LEFT linking")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shown(R.id.logText) && activity.findViewById<TextView>(R.id.logText).text.endsWith("LEFT linking"))
        System.getenv("SHOT")?.let { shot(activity, "$it/failed.png") }
        activity.findViewById<Button>(R.id.copyLog).performClick()
        val copied = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
        assertTrue(copied.endsWith("LEFT linking"))
        become(Link.CONNECTED)
        assertTrue(!shown(R.id.connect) && !shown(R.id.details) && !shown(R.id.logScroll))
        assertTrue(shown(R.id.connected) && !activity.findViewById<View>(R.id.connected).isClickable)
    }

    @Test fun `the live status explains why nothing appears`() {
        Live.startListening()
        val now = Live.now()
        assertEquals("Listening", Live.headline(now))
        assertEquals("Listening. No speech for 12 s.", Live.also { it.lastAudio = now + 12_000 }.headline(now + 12_000))
        Live.speaking = true
        assertEquals("Hearing speech", Live.headline(now))
        Live.pausedAt = now
        Live.pausedMs = 8_700
        assertEquals("Android paused the app for 9 s. Catching up.", Live.headline(now + 100))
        Live.lastAudio = now
        assertEquals("The microphone stopped. Restarting it.", Live.headline(now + 2_000))
    }

    @Test fun `the live status shows while listening`() {
        pretendInstalled()
        val activity = open()
        val loading = activity.findViewById<View>(R.id.loading)
        assertEquals(View.GONE, loading.visibility)
        Ui.update { it.copy(phase = Phase.STARTING) }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        assertEquals(View.VISIBLE, loading.visibility)
        System.getenv("SHOT")?.let { shot(activity, "$it/loading.png") }
        val panel = activity.findViewById<View>(R.id.livePanel)
        assertEquals(View.GONE, panel.visibility)
        Live.startListening()
        Live.speaking = true
        Live.level = 0.05f
        Ui.update { it.copy(phase = Phase.LISTENING) }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        assertEquals(View.VISIBLE, panel.visibility)
        assertEquals(View.GONE, loading.visibility)
        assertEquals("Hearing speech", activity.findViewById<TextView>(R.id.headline).text)
        System.getenv("SHOT")?.let { folder ->
            Ui.update { it.copy(glasses = Link.CONNECTED) }
            Ui.addCaption(Caption(0, "Heb je het makkelijk gevonden?", "Did you find it easily?", true))
            Ui.addCaption(Caption(1, "Wil je iets drinken? Ik heb net koffie gezet.", "Would you like something to drink? I just made", false))
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            shot(activity, "$folder/main.png")
            shot(Robolectric.buildActivity(SettingsActivity::class.java).setup().get(), "$folder/settings.png")
            org.robolectric.RuntimeEnvironment.setQualifiers("+night")
            Ui.update { it.copy(phase = Phase.IDLE, glasses = Link.NONE) }
            val dark = open()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            shot(dark, "$folder/dark.png")
        }
    }

    private fun shot(activity: android.app.Activity, path: String) = shot(activity.window.decorView, path)

    private fun shot(root: View, path: String) {
        val picture = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(picture))
        File(path).outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `captions appear on the phone`() {
        pretendInstalled()
        val activity = open()
        Ui.addCaption(Caption(0, "Hallo", "Hel", false))
        Ui.addCaption(Caption(0, "Hallo.", "Hello.", true))
        Ui.addCaption(Caption(1, "", "", true))
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        assertEquals(1, activity.findViewById<RecyclerView>(R.id.transcript).childCount)
        assertEquals("Hello.", activity.findViewById<TextView>(R.id.translation).text.toString())
        assertEquals("Hallo.", activity.findViewById<TextView>(R.id.original).text.toString())
        assertEquals("sharing is for afterwards", View.VISIBLE, activity.findViewById<View>(R.id.after).visibility)
    }

    @Test fun `the transcript stays at the newest text unless scrolled up`() {
        pretendInstalled()
        fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        for (i in 0L..60L) Ui.addCaption(Caption(i, "Zin $i.", "Sentence $i.", true))
        val activity = open()
        idle()
        val list = activity.findViewById<RecyclerView>(R.id.transcript)
        val newest = activity.findViewById<View>(R.id.newest)
        fun atEnd() = list.childCount > 0 && !list.canScrollVertically(1)
        fun firstRow() = list.getChildAdapterPosition(list.getChildAt(0)) to list.getChildAt(0).top
        assertTrue("opens at the end", list.canScrollVertically(-1) && atEnd())
        Ui.addCaption(Caption(61, "Nog een.", "Another.", true)); idle()
        assertTrue("follows new text", atEnd())
        Ui.addCaption(Caption(61, "Nog een. ".repeat(60), "Another. ".repeat(60), true)); idle()
        assertTrue("follows text that grows", atEnd())
        list.scrollBy(0, -3000); idle()
        val reading = firstRow()
        Ui.addCaption(Caption(62, "Nog een.", "Another.", true)); idle()
        assertEquals("leaves a reader alone", reading, firstRow())
        assertEquals(View.VISIBLE, newest.visibility)
        newest.performClick(); idle()
        assertTrue("goes back", atEnd())
        assertEquals(View.GONE, newest.visibility)
    }

    /** Set SPEECH_FOLDER to the unpacked speech model to run this. */
    @Test fun `the real speech model is steered to one language at a time`() {
        val real = System.getenv("SPEECH_FOLDER")
        assumeTrue(real != null)
        val models = Models(app)
        models.speechFolder.mkdirs()
        val original = File(models.speechFolder, "joiner.int8.onnx")
        File(real!!, original.name).copyTo(original)
        val steered = models.joinerFor(Language("nl"))
        assertEquals("joiner.nl3.onnx", steered.name)
        assertEquals(original.length(), steered.length())
        assertEquals(steered, models.joinerFor(Language("nl")))
        assertEquals("joiner.sv3.onnx", models.joinerFor(Language("sv")).name)
        assertEquals("Estonian has no preference", original, models.joinerFor(Language("et")))
        assertEquals(setOf(original.name, "joiner.sv3.onnx"), models.speechFolder.list()?.toSet())
        System.getenv("SHOT")?.let { models.joinerFor(Language("nl")).copyTo(File(it, "steered.onnx"), overwrite = true) }
    }

    @Test fun `every language has a name, and only two that are heard have no word list`() {
        for (language in Languages.HEARD + Languages.SHOWN) assertTrue(language.code, language.name.length > 3)
        val without = Languages.HEARD.filter { Models(app).only(it) == null }.map { it.name }
        assertEquals(listOf("Estonian", "Maltese"), without)
        val known = com.google.mlkit.nl.translate.TranslateLanguage.getAllLanguages()
        assertEquals(emptyList<Language>(), (Languages.HEARD + Languages.SHOWN).filter { it.code !in known })
    }

    @Test fun `choosing the language of the other side turns them around`() {
        val (nl, en, no, el) = listOf("nl", "en", "no", "el").map(::Language)
        assertEquals(Direction(en, nl), Direction(nl, en).withFrom(en))
        assertEquals(Direction(en, nl), Direction(nl, en).withTo(nl))
        assertEquals(Direction(nl, no), Direction(nl, en).withTo(no))
        assertNull("Norwegian is not heard", Direction(nl, no).swapped())
        assertEquals(Direction(en, nl), Direction(nl, no).withTo(nl))
        assertNull("Greek is not shown", Direction(el, en).swapped())
        assertEquals(Direction(en, nl), Direction(el, en).withFrom(en))
    }

    @Test fun `the language list searches, chooses, and keeps what is there apart`() {
        pretendInstalled()
        Languages.load(app)
        fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        val controller = Robolectric.buildActivity(LanguageActivity::class.java, LanguageActivity.intent(app, from = true)).setup()
        val activity = controller.get()
        idle()
        val list = activity.findViewById<RecyclerView>(R.id.list)
        fun names() = (0 until list.childCount).map { list.getChildAt(it) }.map { row ->
            row.findViewById<TextView>(if (row.findViewById<View>(R.id.row).visibility == View.VISIBLE) R.id.name else R.id.heading).text.toString()
        }
        assertEquals(listOf("On this phone", "Dutch", "English", "Available to download", "Bulgarian"), names().take(5))
        Languages.state.value = Languages.state.value.let { it.copy(downloaded = it.downloaded + Language("de"), downloading = setOf(Language("fr"))) }
        idle()
        System.getenv("SHOT")?.let { shot(activity, "$it/languages.png") }
        activity.findViewById<View>(R.id.search).performClick()
        activity.findViewById<android.widget.EditText>(R.id.query).setText("deutsch")
        idle()
        assertEquals(listOf("On this phone", "German"), names())
        list.getChildAt(1).findViewById<View>(R.id.row).performClick()
        assertTrue(activity.isFinishing)
        assertEquals(Direction(Language("de"), Language("en")), Settings(app).direction)
    }

    @Test fun `the main screen follows the chosen languages`() {
        pretendInstalled()
        val activity = open()
        val button = activity.findViewById<Button>(R.id.main)
        assertEquals("Dutch", activity.findViewById<Button>(R.id.from).text)
        assertEquals("Start listening", button.text)
        activity.findViewById<View>(R.id.swap).performClick()
        assertEquals("English", activity.findViewById<Button>(R.id.from).text)
        assertEquals("Dutch", activity.findViewById<Button>(R.id.to).text)
        Settings(app).direction = Direction(Language("sv"), Language("fr"))
        assertEquals("Download Swedish and French", open().findViewById<Button>(R.id.main).text)
    }

    @Test fun `the service connects the glasses and stops cleanly`() {
        shadowOf(app).grantPermissions(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        val service = Robolectric.buildService(TranslateService::class.java, TranslateService.intent(app, TranslateService.ACTION_CONNECT))
        service.create().startCommand(0, 1)
        assertEquals("Glasses linked", shadowOf(shadowOf(service.get()).lastForegroundNotification).contentTitle)
        service.destroy()
        assertEquals(Phase.IDLE, Ui.state.value.phase)
    }

    @Test fun `settings start at their defaults and keep changes`() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val settings = Settings(app)
        assertEquals(listOf(600, 5, 200, 15), Settings.OPTIONS.map { settings[it] })
        val slider = activity.findViewById<Slider>(R.id.slider) // The first one: pause length.
        slider.value = 900f
        assertEquals(900, settings.pauseMs)
        assertEquals("Pause that ends a sentence: 0.9 s", activity.findViewById<TextView>(R.id.title).text.toString())
    }

    private fun serve(files: Map<String, ByteArray>, test: (String) -> Unit) {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val worker = thread {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val path = reader.readLine().split(' ')[1].removePrefix("/")
                    while (reader.readLine().isNotEmpty()) { /* skip headers */ }
                    val body = files[path]
                    val head = "HTTP/1.1 ${if (body == null) "404 No" else "200 OK"}\r\n" +
                        "Content-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply { write(head.toByteArray()); body?.let(::write); flush() }
                }
            }
        }
        try {
            test("http://127.0.0.1:${server.localPort}")
        } finally {
            server.close()
            worker.join()
            Updates.state.value = Updates.State.Idle()
        }
    }

    private fun manifest(code: Int, sha: String) =
        """{"versionCode":$code,"versionName":"9.9","file":"new.apk","sha256":"$sha","bytes":3}""".toByteArray()

    @Test fun `a newer version is offered and an equal one is not`() {
        val current = BuildConfig.VERSION_CODE
        serve(mapOf("update.json" to manifest(current + 1, ""))) { url ->
            Updates.check(app, quiet = true, baseUrl = url)
            assertEquals("9.9", (Updates.state.value as Updates.State.Available).update.versionName)
        }
        serve(mapOf("update.json" to manifest(current, ""))) { url ->
            Updates.check(app, quiet = false, baseUrl = url)
            assertEquals(Updates.State.Idle("You have the newest version"), Updates.state.value)
        }
        serve(emptyMap()) { url ->
            Updates.check(app, quiet = true, baseUrl = url)
            assertEquals(Updates.State.Idle(), Updates.state.value)
        }
    }

    @Test fun `only an undamaged update is handed to Android`() {
        val apk = byteArrayOf(1, 2, 3)
        val sha = "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"
        val sessions = { app.packageManager.packageInstaller.mySessions.size }
        serve(mapOf("new.apk" to apk)) { url ->
            Updates.install(app, Updates.Update(99, "9.9", "new.apk", "wrong", 3), url)
            assertTrue(Ui.state.value.problem!!.contains("damaged"))
            assertEquals(0, sessions())
        }
        serve(mapOf("new.apk" to apk)) { url ->
            Updates.install(app, Updates.Update(99, "9.9", "new.apk", sha, 3), url)
            assertEquals(Updates.State.Installing, Updates.state.value)
        }
    }

    /** Set SPEECH_ARCHIVE to the real download to run this. Only the later translation download may fail. */
    @Test fun `the real speech download is checked and unpacked`() {
        val archive = System.getenv("SPEECH_ARCHIVE")
        assumeTrue(archive != null)
        File(archive!!).copyTo(File(app.filesDir, "parakeet.tar.bz2"))
        val models = Models(app)
        runCatching { models.download(Settings(app).direction) { _, _ -> } }
        assertEquals(ParakeetSpeech.FILES.toSet(), models.speechFolder.list()?.toSet())
        assertTrue(File(models.speechFolder, "encoder.int8.weights").length() > 529_000_000L)
    }
}
