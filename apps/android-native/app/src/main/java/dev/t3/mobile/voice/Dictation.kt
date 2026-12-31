package dev.t3.mobile.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.t3.mobile.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/** Offline speech to text. Audio never leaves the device and is never written to storage. */
class Dictation(context: Context) {
    private val assets = context.applicationContext.assets
    private val active = AtomicReference<Job?>()
    @Volatile private var stopped = false

    /**
     * Records until [stop] or five minutes, then returns the transcript ("" if nobody spoke).
     * [language] is "it" or "en". The caller must already hold RECORD_AUDIO.
     * Throws CancellationException after [cancel], IllegalStateException if the microphone or model fails.
     */
    suspend fun record(language: String): String {
        require(language == "it" || language == "en") { "Unsupported language: $language" }
        return withContext(Dispatchers.IO) {
            coroutineScope {
                check(active.compareAndSet(null, coroutineContext.job)) { "Already recording" }
                stopped = false
                try {
                    // Load while the user speaks, so stopping goes straight to transcription.
                    var asr: TinyAsr? = null
                    val loading = launch { asr = TinyAsr(assets) }
                    try {
                        val pcm = ShortArray(MAX_SECONDS * SAMPLE_RATE)
                        val count = capture(pcm) { ensureActive() }
                        loading.join()
                        ensureActive()
                        asr!!.transcribe(language, pcm, count) { ensureActive() }
                    } finally {
                        withContext(NonCancellable) { loading.join() }
                        asr?.close()
                    }
                } finally {
                    active.set(null)
                }
            }
        }
    }

    /** Ends the recording; [record] then transcribes and returns. */
    fun stop() { stopped = true }

    /** Discards the recording or transcription in progress. */
    fun cancel() { active.get()?.cancel() }

    /** Fills [pcm] from the microphone and returns the number of samples. */
    @SuppressLint("MissingPermission") // The UI asks before calling record.
    private fun capture(pcm: ShortArray, checkActive: () -> Unit): Int {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes, SAMPLE_RATE * Short.SIZE_BYTES), // At least 1 s, so a busy CPU drops nothing.
        )
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { micError() }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { micError() }
            var count = 0
            while (!stopped && count < pcm.size) {
                checkActive()
                val read = recorder.read(pcm, count, minOf(READ_SAMPLES, pcm.size - count))
                check(read > 0) { micError() }
                count += read
            }
            return count
        } finally {
            recorder.release()
        }
    }

    private fun micError() = tr("Microfono non disponibile", "Microphone unavailable")

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val READ_SAMPLES = SAMPLE_RATE / 20
        const val MAX_SECONDS = 300
    }
}
