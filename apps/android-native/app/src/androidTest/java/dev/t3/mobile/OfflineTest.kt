package dev.t3.mobile

import androidx.test.platform.app.InstrumentationRegistry
import dev.t3.mobile.voice.TinyAsr
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineTest {
    // Synthetic Piper fixtures (it_IT-paola-medium, en_US-lessac-medium), mono PCM16 at 16 kHz. No
    // network or microphone needed.
    @Test
    fun italianAndEnglish() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        TinyAsr(instrumentation.targetContext.assets).use { asr ->
            for ((language, keyword) in listOf("it" to "giornata", "en" to "morning")) {
                val bytes =
                    instrumentation.context.assets.open("$language.pcm").use { it.readBytes() }
                val samples = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                val result = asr.transcribe(language, samples, samples.size) {}
                android.util.Log.i("OfflineTest", "$language $result")
                assertTrue(result, result.contains(keyword, ignoreCase = true))

                // The streaming preview has words before the recording ends.
                asr.live(language).use { live ->
                    var early = ""
                    var at = 0
                    while (at < samples.size / 2) {
                        val count = minOf(TinyAsr.LIVE_SAMPLES, samples.size - at)
                        early = live.push(samples, at, count)
                        at += count
                    }
                    android.util.Log.i("OfflineTest", "$language preview $early")
                    assertTrue(language, early.isNotBlank())
                }
            }
        }
    }
}
