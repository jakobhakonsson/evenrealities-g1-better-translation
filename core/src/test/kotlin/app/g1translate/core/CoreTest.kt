package app.g1translate.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTest {
    private fun window(value: Float = 0f) = FloatArray(Segmenter.WINDOW) { value }

    private fun words(text: String) =
        text.split(' ').filter { it.isNotEmpty() }.mapIndexed { i, w -> Word(w, i * 300, i * 300 + 250) }

    // Protocol

    @Test fun `text packet matches the documented layout`() {
        val packet = G1Protocol.text("Hi", 7).single()
        assertEquals(listOf<Byte>(0x4E, 7, 1, 0, 0x71, 0, 0, 1, 1), packet.take(9))
        assertEquals("Hi\n", packet.drop(9).toByteArray().decodeToString())
    }

    @Test fun `long text is split without breaking characters and fits the link`() {
        val text = "é".repeat(400)
        val packets = G1Protocol.text(text, 300)
        assertTrue(packets.all { it.size <= G1Protocol.MTU - 3 })
        assertEquals(packets.indices.toList(), packets.map { it[3].toInt() })
        assertTrue(packets.all { it[2].toInt() == packets.size })
        assertEquals(text + "\n", packets.joinToString("") { it.drop(9).toByteArray().decodeToString() })
    }

    @Test fun `empty text blanks the screen`() =
        assertEquals(" \n", G1Protocol.text("", 0).single().drop(9).toByteArray().decodeToString())

    @Test fun `arm names are recognised`() {
        assertEquals(G1Protocol.ArmName("45", G1Protocol.Side.LEFT), G1Protocol.parseName("G1_45_L_92333"))
        assertEquals(G1Protocol.ArmName("7", G1Protocol.Side.RIGHT), G1Protocol.parseName("Even G1_7_R_1A2B3C"))
        assertNull(G1Protocol.parseName("Galaxy Buds"))
        assertNull(G1Protocol.parseName(null))
    }

    @Test fun `replies are understood`() {
        assertTrue(G1Protocol.isSuccess(byteArrayOf(0x4E, 0xC9.toByte())))
        assertTrue(!G1Protocol.isSuccess(byteArrayOf(0x4E, 0xCA.toByte())))
        assertTrue(!G1Protocol.isSuccess(byteArrayOf()))
    }

    // Layout

    @Test fun `wrapped lines fit and keep every word`() {
        val text = "The quick brown fox jumps over the lazy dog while Willem mumbles something about windmills. ".repeat(4).trim()
        val lines = G1Text.wrap(text)
        assertTrue(lines.size > 1 && lines.all { G1Text.width(it) <= G1Text.WIDTH })
        assertEquals(text, lines.joinToString(" "))
    }

    @Test fun `preview page wraps like the app`() {
        val cases = groovy.json.JsonSlurper().parse(java.io.File("../preview/cases.json")) as List<*>
        assertTrue(cases.size > 50)
        for (case in cases.map { it as Map<*, *> }) assertEquals(case["lines"], G1Text.wrap(case["text"] as String))
    }

    @Test fun `an endless word is broken up`() {
        val lines = G1Text.wrap("m".repeat(200))
        assertTrue(lines.all { G1Text.width(it) <= G1Text.WIDTH })
        assertEquals(200, lines.sumOf { it.length })
    }

    @Test fun `unsupported characters are replaced`() =
        assertEquals("\"It's\" - EUR 5... cafe\u0301 S".let { "\"It's\" - EUR 5... café Ş" },
            G1Text.sanitize("“It’s” – €5… cafe\u0301 Ş"))

    @Test fun `screen shows the newest lines and ignores late live text`() {
        val screen = CaptionScreen()
        for (i in 1L..8L) screen.update(Caption(i, "", "Line $i", true))
        assertEquals((4..8).joinToString("\n") { "Line $it" }, screen.render())
        screen.update(Caption(8, "", "late", false))
        assertTrue(screen.render().endsWith("Line 8"))
        screen.clear()
        assertEquals("", screen.render())
    }

    // Text handling

    @Test fun `words count once they are repeated or have enough sound after them`() {
        val stable = StableText()
        assertEquals("", stable.update(words("Ik heb"), 600))
        assertEquals("Ik heb", stable.update(words("Ik heb gisteren"), 900))
        assertEquals("Ik heb gisteren,", stable.update(words("Ik heb gisteren, met"), 1200))
        assertEquals("Ik had", stable.update(words("Ik had toen met Jan"), 1600))
    }

    @Test fun `a certain sentence can be cut off and the rest stays known`() {
        val stable = StableText()
        stable.update(words("Dat is goed. En dan"), 1500)
        stable.update(words("Dat is goed. En dan gaan we"), 2100)
        assertEquals(3, stable.cut(anywhere = false))
        assertEquals("Dat is goed.", stable.drop(3, 800).joinToString(" ") { it.text })
        assertEquals("En dan", stable.text)
        assertEquals(100, stable.latest.first().startMs)
        assertEquals(0, stable.cut(anywhere = true))
        assertEquals("En dan gaan we", stable.update(words("En dan gaan we naar"), 1500))
    }

    @Test fun `word pieces become words with times`() = assertEquals(
        listOf(Word("Er", 80, 160), Word("waren.", 240, 560)),
        ParakeetSpeech.words(arrayOf(" Er", " war", "en", "."), floatArrayOf(.08f, .24f, .4f, .48f), floatArrayOf(.08f, .16f, .08f, .08f)),
    )

    @Test fun `speech without a pause runs on in one paragraph`() {
        val screen = CaptionScreen()
        screen.update(Caption(0, "", "One.", true))
        screen.update(Caption(1, "", "Two.", true, continues = true))
        screen.update(Caption(2, "", "Three.", true))
        assertEquals("One. Two.\nThree.", screen.render())
    }

    @Test fun `only sentences in another language are dropped`() {
        val filter = java.io.File("../app/src/main/assets/languages/nl.words").useLines { OnlyLanguage(it) }
        for (foreign in listOf(
            "Can you know?", "I've been lucky.", "Yeah, well.", "Why the year they feel down?", "It understood that.",
            "O\u00f9 appiez-tu un chat?", "So yeah.", "Yeah.", "No is good.",
        )) assertEquals("", filter.keep(foreign), foreign)
        for (dutch in listOf(
            "Ja.", "Nee.", "Sorry.", "Super!", "Was die man daar?", "Ik ben in de war.", "Wauw dit is so bad!", "De app is down.",
            "Ik heb een meeting.", "Waarom is het opeens Frans?", "Heb je John gezien?", "Dank je.", "Cool.",
        )) assertEquals(dutch, filter.keep(dutch))
        assertEquals("Hoe heb je dat gedaan?", filter.keep("Yeah, they feel down. Hoe heb je dat gedaan?"))
    }

    @Test fun `other chosen languages keep their own sentences`() {
        val own = mapOf(
            "de" to "Wie geht es dir heute?", "sv" to "Vad vill du ha att dricka?", "da" to "Hvad vil du have at drikke?",
            "es" to "\u00bfC\u00f3mo est\u00e1s hoy?", "fr" to "Comment \u00e7a va ?", "pl" to "Jak si\u0119 masz?", "en" to "Can you know?",
            "uk" to "\u042f\u043a \u0442\u0438 \u0441\u044c\u043e\u0433\u043e\u0434\u043d\u0456?",
        )
        for ((language, sentence) in own) {
            val filter = java.io.File("../app/src/main/assets/languages/$language.words").useLines { OnlyLanguage(it) }
            assertEquals(sentence, filter.keep(sentence), language)
            val foreign = if (language == "fr") "How did you do that?" else "Pourquoi pas maintenant avec nous ?"
            assertEquals("", filter.keep(foreign), language)
        }
    }

    @Test fun `letters the glasses lack become plain ones`() {
        assertEquals("\u00c5ngstr\u00f6m \u017c\u00f3\u0142\u0107 daktari cels", G1Text.sanitize("\u00c5ngstr\u00f6m \u017c\u00f3\u0142\u0107 daktar\u012b ce\u013cs"))
        assertEquals("\u0422\u0430\u043a, \u0457\u0436\u0430\u043a", G1Text.sanitize("\u0422\u0430\u043a, \u0457\u0436\u0430\u043a"))
    }

    @Test fun `an unknown speech model is left alone`() {
        val file = java.io.File.createTempFile("joiner", ".onnx").apply { writeText("something else"); deleteOnExit() }
        val out = java.io.File(file.path + ".dutch")
        assertTrue(!OnlyLanguage.steer(file, ByteArray(8), out) && !out.exists())
    }

    @Test fun `sentences split around abbreviations and decimals`() = assertEquals(
        listOf("Dat is dhr. Jansen.", "Hij is er o.a. voor jou!", "Kost 3.50 euro?", "En dan"),
        Sentences.split("Dat is dhr. Jansen. Hij is er o.a. voor jou! Kost 3.50 euro? En dan"),
    )

    // Segmenting

    @Test fun `a pause ends an utterance and the start is not clipped`() {
        val segmenter = Segmenter()
        repeat(30) { assertNull(segmenter.add(window(0.1f), 0f)) }
        repeat(40) { assertNull(segmenter.add(window(1f), 0.9f)) }
        val done = (1..40).firstNotNullOf { segmenter.add(window(0.1f), 0f) }
        assertEquals(40, done.samples.count { it == 1f } / Segmenter.WINDOW)
        assertEquals(0.1f, done.samples.first())
        assertNull(segmenter.activeId)
    }

    @Test fun `nonstop speech is cut at the quietest moment without losing audio`() {
        val segmenter = Segmenter()
        val out = mutableListOf<Segmenter.Utterance>()
        for (i in 0 until 1000) segmenter.add(window(i.toFloat()), if (i == 400) 0.4f else 0.9f)?.let { out += it }
        segmenter.flush()?.let { out += it }
        assertTrue(out.size >= 3)
        assertTrue(out.all { it.samples.size <= 14.1 * Segmenter.SAMPLE_RATE })
        assertEquals(400f, out[0].samples.last())
        assertEquals((0 until 1000).map { it.toFloat() }, out.flatMap { u -> u.samples.toList().chunked(Segmenter.WINDOW).map { it[0] } })
        assertEquals(out.map { it.id }.distinct(), out.map { it.id })
    }

    @Test fun `settings can change while listening`() {
        var pause = 900
        val segmenter = Segmenter(pauseMs = { pause })
        repeat(20) { segmenter.add(window(), 0.9f) }
        repeat(20) { assertNull(segmenter.add(window(), 0f)) }
        pause = 300
        assertNotNull(segmenter.add(window(), 0f))

        var lines = 5
        val screen = CaptionScreen { lines }
        for (i in 1L..3L) screen.update(Caption(i, "", "Line $i", true))
        lines = 1
        assertEquals("Line 3", screen.render())
    }

    @Test fun `a click is not an utterance`() {
        val segmenter = Segmenter()
        repeat(3) { segmenter.add(window(), 0.9f) }
        repeat(40) { assertNull(segmenter.add(window(), 0f)) }
        assertNull(segmenter.activeId)
    }

    // Whole pipeline, with stand-in engines

    @Test fun `every utterance gets one final caption in order`() {
        val captions = java.util.Collections.synchronizedList(mutableListOf<Caption>())
        val source = LocalCaptionSource(
            detector = { it[0] },
            speech = { words("Zin van ${it.size}.") },
            translator = { Thread.sleep(20); "EN $it" },
            live = true,
            onCaption = { captions += it },
        )
        repeat(5) {
            repeat(40) { source.feed(window(1f)) }
            repeat(30) { source.feed(window(0f)) }
        }
        source.feed(FloatArray(0))
        source.close()
        assertEquals(listOf(0L, 1, 2, 3, 4), captions.filter { it.isFinal }.map { it.id })
        val lastSeen = mutableSetOf<Long>()
        for (c in captions) { assertTrue(c.id !in lastSeen); if (c.isFinal) lastSeen += c.id }
        assertTrue(captions.all { it.translation == "EN ${it.source}" })
    }

    @Test fun `nonstop speech is finished sentence by sentence`() {
        val captions = java.util.Collections.synchronizedList(mutableListOf<Caption>())
        val decoded = java.util.Collections.synchronizedList(mutableListOf<Int>())
        var at = 0
        val source = LocalCaptionSource(
            detector = { 0.9f },
            // Every sample carries its own time, and a new word starts every 400 ms, five to a sentence.
            speech = { audio ->
                val from = audio.first().toInt()
                val to = audio.last().toInt()
                (0..to / 400).filter { it * 400 >= from && it * 400 + 300 <= to }.map {
                    Word(if (it % 5 == 0) "W$it" else if (it % 5 == 4) "w$it." else "w$it", it * 400 - from, it * 400 + 300 - from)
                }
            },
            translator = { it }, live = true, onCaption = { captions += it },
            onTiming = { audio, _, _ -> decoded += audio },
        )
        repeat(900) { // 29 seconds
            source.feed(FloatArray(Segmenter.WINDOW) { _ -> (at++ / 16).toFloat() })
            Thread.sleep(3)
        }
        source.close()
        val finals = captions.filter { it.isFinal }
        assertEquals((0..71).map { "w$it" }, finals.joinToString(" ") { it.source }.lowercase().split(' ').map { it.trim('.') }.take(72))
        assertTrue(decoded.max() < 7_000, "longest look: ${decoded.max()} ms")
        assertEquals(finals.map { it.id }.sorted(), finals.map { it.id })
        assertTrue(finals.drop(1).any { it.continues })
    }

    @Test fun `speech without any clear words is reported, a cough is not`() {
        var unclear = 0
        val source = LocalCaptionSource(
            detector = { it[1] }, speech = { emptyList() }, translator = { it }, live = false,
            onCaption = {}, onUnclear = { unclear++ },
        )
        repeat(3) { source.feed(window(0.9f)) }
        repeat(30) { source.feed(window(0f)) }
        repeat(20) { source.feed(window(0.9f)) }
        repeat(30) { source.feed(window(0f)) }
        source.close()
        assertEquals(1, unclear)
    }

    @Test fun `live words of a rejected sound are taken back`() {
        val captions = java.util.Collections.synchronizedList(mutableListOf<Caption>())
        val source = LocalCaptionSource(
            detector = { it[1] }, // The second sample carries the probability.
            speech = { words("Een kuch") }, translator = { it }, live = true, onCaption = { captions += it },
            pauseMs = { 1500 },
        )
        fun sound(probability: Float) = window(0.9f).also { it[1] = probability }
        repeat(2) { source.feed(sound(0.9f)) }
        repeat(60) { source.feed(sound(0.4f)); Thread.sleep(2) }
        repeat(60) { source.feed(window(0f)) }
        source.close()
        assertTrue(captions.any { !it.isFinal && it.source == "Een kuch" })
        assertEquals(Caption(0, "", "", true), captions.last())
    }

    @Test fun `quiet speech is turned up for the detector and loud speech is not`() {
        var heard = 0f
        val detector = QuietSpeechDetector { heard = it.max(); 0f }
        detector.probability(window(0.5f))
        assertEquals(0.5f, heard)
        repeat(2000) { detector.probability(window(0.003f)) }
        assertTrue(heard in 0.04f..0.06f)
    }

    @Test fun `a failing translation is reported and does not stop later ones`() {
        var error: Throwable? = null
        var calls = 0
        val captions = mutableListOf<Caption>()
        val source = LocalCaptionSource(
            detector = { it[0] },
            speech = { words("Hallo ${it.size + calls++}.") },
            translator = { if (error == null) error("offline") else it },
            live = false,
            onCaption = { captions += it },
            onError = { error = it },
        )
        repeat(2) {
            repeat(20) { source.feed(window(1f)) }
            repeat(30) { source.feed(window(0f)) }
        }
        source.close()
        assertNotNull(error)
        assertEquals(1, captions.size)
    }
}
