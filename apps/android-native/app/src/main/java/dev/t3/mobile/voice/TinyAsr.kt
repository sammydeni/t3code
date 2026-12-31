package dev.t3.mobile.voice

import android.content.res.AssetManager
import org.json.JSONArray

/** Loaded recognizer (~120 MiB of native memory until [close]). Use from one thread at a time. */
internal class TinyAsr(assets: AssetManager) : AutoCloseable {
    private var models = load(assets, "tinyasr/model.tzf", "tinyasr/silero_vad.onnx")

    /** Transcribes 16 kHz mono PCM. [checkActive] runs between sentences and may throw to abort. */
    fun transcribe(language: String, pcm: ShortArray, count: Int, checkActive: () -> Unit): String {
        val file = open(models, language)
        try {
            push(file, pcm, count)
            finish(file)
            val text = StringBuilder()
            while (true) {
                checkActive()
                text.appendWords(JSONArray(String(next(file) ?: break, Charsets.UTF_8)))
            }
            return text.toString().trim()
        } finally {
            close(file)
        }
    }

    /** Starts a streaming recognition for a preview. Close it before this recognizer. */
    fun live(language: String) = Live(openLive(models, language))

    inner class Live internal constructor(private var session: Long) : AutoCloseable {
        private val transcript = LiveTranscript()

        /** Feeds up to [LIVE_SAMPLES] of 16 kHz mono PCM and returns everything heard so far. */
        fun push(pcm: ShortArray, offset: Int, count: Int): String =
            transcript.accept(String(pushLive(session, pcm, offset, count)!!, Charsets.UTF_8))

        override fun close() {
            closeLive(session)
            session = 0
        }
    }

    override fun close() {
        free(models)
        models = 0
    }

    private external fun load(assets: AssetManager, model: String, vad: String): Long
    private external fun free(models: Long)
    private external fun open(models: Long, language: String): Long
    private external fun push(file: Long, pcm: ShortArray, count: Int)
    private external fun finish(file: Long)
    private external fun next(file: Long): ByteArray?
    private external fun close(file: Long)
    private external fun openLive(models: Long, language: String): Long
    private external fun pushLive(session: Long, pcm: ShortArray, offset: Int, count: Int): ByteArray?
    private external fun closeLive(session: Long)

    companion object {
        /** 0.32 s, the engine's streaming step. */
        const val LIVE_SAMPLES = 5120

        init { System.loadLibrary("tinyasr_jni") }
    }
}
