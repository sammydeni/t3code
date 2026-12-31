package dev.t3.mobile.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.t3.mobile.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The phone's speech service, with partial results where it sends them. It may use the network. */
class PlatformDictation(context: Context) {
    private val context = context.applicationContext
    private var recognizer: SpeechRecognizer? = null

    /** False when no service is visible to the app; use the system dictation screen then. */
    fun available() = SpeechRecognizer.isRecognitionAvailable(context)

    /** Listens until the service hears the end of speech or [stop]; same contract as [Dictation.record]. */
    suspend fun record(language: String, onPartial: (String) -> Unit = {}): String =
        withContext(Dispatchers.Main.immediate) {
            check(recognizer == null) { "Already recording" }
            val current = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = current
            try {
                suspendCancellableCoroutine { result ->
                    current.setRecognitionListener(object : RecognitionListener {
                        override fun onPartialResults(partialResults: Bundle?) {
                            val text = partialResults.text()
                            if (result.isActive && text.isNotEmpty()) onPartial(text)
                        }

                        override fun onResults(results: Bundle?) {
                            if (result.isActive) result.resume(results.text())
                        }

                        override fun onError(error: Int) {
                            if (!result.isActive) return
                            if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                            ) result.resume("")
                            else result.resumeWithException(IllegalStateException(message(error)))
                        }

                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                    current.startListening(
                        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                            )
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLocale(language))
                            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    )
                }
            } finally {
                // destroy() also cancels a recognition still in progress.
                current.destroy()
                recognizer = null
            }
        }

    /** Ends the speech; [record] then returns. Call on the main thread. */
    fun stop() { recognizer?.stopListening() }

    private fun Bundle?.text() =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    private fun message(error: Int) =
        tr("Riconoscimento Android non riuscito ($error)", "Android recognition failed ($error)")
}

fun speechLocale(language: String) = if (language == "it") "it-IT" else "en-US"
