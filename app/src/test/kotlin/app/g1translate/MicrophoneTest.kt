package app.g1translate

import android.media.AudioRecord
import android.os.SystemClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MicrophoneTest {
    @After fun reset() = ShadowAudioRecord.clearSource()

    /** Delivers sound at first, then nothing, like a microphone that Android has cut off. */
    @Test fun `a microphone that goes quiet is reopened`() {
        val opened = source {
            object : ShadowAudioRecord.AudioRecordSource {
                var reads = 0
                override fun readInFloatArray(data: FloatArray, offset: Int, size: Int, blocking: Boolean): Int {
                    if (reads++ >= 3) return 0
                    data.fill(0.1f, offset, offset + size)
                    return size
                }
            }
        }
        val heard = AtomicInteger()
        listen({ opened.get() < 3 }) { heard.addAndGet(it.size) }
        val report = Report.text()
        assertTrue(report, "no sound for" in report)
        assertTrue("heard ${heard.get()}", heard.get() >= 2 * 3 * 1600)
    }

    @Test fun `a pause of the whole app is reported and does not reopen the microphone`() {
        val opened = source {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInFloatArray(data: FloatArray, offset: Int, size: Int, blocking: Boolean) = size
            }
        }
        val chunks = AtomicInteger()
        listen({ chunks.get() < 10 }) { if (chunks.incrementAndGet() == 5) SystemClock.sleep(8_700) }
        assertTrue(Report.text(), "app paused for 87" in Report.text())
        assertEquals("Android paused the app for 9 s. Catching up.", Live.headline())
        assertEquals(1, opened.get())
    }

    /** Gives every recorder its own source, and counts them. Robolectric asks again for every read. */
    private fun source(create: () -> ShadowAudioRecord.AudioRecordSource): AtomicInteger {
        val sources = IdentityHashMap<AudioRecord, ShadowAudioRecord.AudioRecordSource>()
        val opened = AtomicInteger()
        ShadowAudioRecord.setSourceProvider { recorder ->
            sources.getOrPut(recorder) { opened.incrementAndGet(); create() }
        }
        return opened
    }

    private fun listen(running: () -> Boolean, onAudio: (FloatArray) -> Unit) {
        val giveUp = AtomicBoolean()
        Live.startListening()
        val microphone = Microphone(RuntimeEnvironment.getApplication(), { running() && !giveUp.get() }, {}, onAudio = onAudio)
        thread { microphone.run() }.join(20_000)
        giveUp.set(true)
    }
}
