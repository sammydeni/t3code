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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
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
     *
     * While recording, [onPartial] receives the whole provisional transcript on a background thread. It is a
     * preview only: the returned text comes from a second, full-context pass and can differ.
     */
    suspend fun record(language: String, onPartial: (String) -> Unit = {}): String {
        require(language == "it" || language == "en") { "Unsupported language: $language" }
        return withContext(Dispatchers.IO) {
            coroutineScope {
                check(active.compareAndSet(null, coroutineContext.job)) { "Already recording" }
                stopped = false
                try {
                    // Load while the user speaks, so stopping goes straight to transcription.
                    var asr: TinyAsr? = null
                    var preview: Job? = null
                    val loading = launch { asr = TinyAsr(assets) }
                    try {
                        val pcm = ShortArray(MAX_SECONDS * SAMPLE_RATE)
                        // Recognition runs beside capture, so a slow phone delays the preview, not the microphone.
                        val captured = Channel<Int>(Channel.CONFLATED)
                        preview = launch {
                            loading.join()
                            asr!!.live(language).use { live ->
                                var at = 0
                                var shown = ""
                                for (available in captured) {
                                    // After stop, drop the backlog: the final pass reads the whole recording.
                                    while (at < available && !stopped) {
                                        ensureActive()
                                        val step = minOf(available - at, TinyAsr.LIVE_SAMPLES)
                                        val text = live.push(pcm, at, step)
                                        at += step
                                        ensureActive()
                                        if (text != shown) {
                                            shown = text
                                            onPartial(text)
                                        }
                                    }
                                }
                            }
                        }
                        val count = capture(pcm, { captured.trySend(it) }) { ensureActive() }
                        stopped = true // Also when the time limit ended the recording.
                        captured.close()
                        preview.join()
                        loading.join()
                        ensureActive()
                        asr!!.transcribe(language, pcm, count) { ensureActive() }
                    } finally {
                        // Do not release native models until the streaming session has closed,
                        // even if recording was cancelled during a JNI push.
                        withContext(NonCancellable) {
                            preview?.cancelAndJoin()
                            loading.join()
                        }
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
    private fun capture(pcm: ShortArray, onCaptured: (Int) -> Unit, checkActive: () -> Unit): Int {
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
                onCaptured(count)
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
