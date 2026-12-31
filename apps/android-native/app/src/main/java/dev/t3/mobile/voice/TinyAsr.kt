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
                val words = JSONArray(String(next(file) ?: break, Charsets.UTF_8))
                for (i in 0 until words.length()) {
                    val word = words.getJSONObject(i)
                    if (text.isNotEmpty() && !word.optBoolean("join")) text.append(' ')
                    text.append(word.getString("text"))
                }
            }
            return text.toString().trim()
        } finally {
            close(file)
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

    private companion object {
        init { System.loadLibrary("tinyasr_jni") }
    }
}
