package dev.t3.mobile

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.t3.mobile.net.ModelChoice
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ProjectActionsTest {
    @Test
    fun projectMarksKeepProductNumbersAndWordBoundaries() {
        assertEquals("OT", projectInitials("Omarchy-Tablet"))
        assertEquals("Hx", projectInitials("hyperfix"))
        assertEquals("T3", projectInitials("T3 mobile"))
        assertEquals("T3", projectInitials("t3code"))
        assertEquals("A", projectInitials("A"))
        assertEquals("?", projectInitials("..."))
    }

    @Test
    fun liveDictationReplacesThePreviewWithoutLosingTheOriginalDraft() {
        val draft = TextFieldValue("Prima dopo", TextRange(5))
        assertEquals("Prima il dopo", draft.withSpeech("il").text)
        val final = draft.withSpeech("il testo")
        assertEquals("Prima il testo dopo", final.text)
        assertEquals(TextRange(14), final.selection)
        assertEquals(draft, draft.withSpeech(""))
        assertEquals(
            "Prima corretto",
            draft.copy(selection = TextRange(6, 10)).withSpeech("corretto").text,
        )
        assertEquals("Prima dopo.", draft.copy(selection = TextRange(10)).withSpeech(".").text)
    }

    @Test
    fun uploaderAndPickerKeepTheChosenFolder() {
        assertEquals("docs/Primo file.txt", childPath("docs", "Primo file.txt"))
        for (bad in listOf("..", ".", "a/b", "a\\b", "")) assertThrows(
            IllegalArgumentException::class.java
        ) {
            childPath("docs", bad)
        }
        val sample = byteArrayOf(0, -1, 4, 0)
        assertArrayEquals(sample, sample.inputStream().uploadBytes())
        assertThrows(IllegalArgumentException::class.java) {
            ByteArray(UPLOAD_LIMIT + 1).inputStream().uploadBytes()
        }
    }

    private val model = ModelChoice("agent", "model")

    @Test
    fun oneTimeUsesAbsoluteUtc() {
        val task = newTask("p", "title", "text", model, 90, false, Instant.EPOCH)
        assertEquals("1970-01-01T01:30:00Z", task.getJSONObject("schedule").getString("runAt"))
        assertEquals("approval-required", task.getString("runtimeMode"))
    }

    @Test
    fun intervalDoesNotOverflow() {
        val task = newTask("p", "title", "text", model, 525600, true)
        assertEquals(31536000000L, task.getJSONObject("schedule").getLong("everyMs"))
        assertThrows(IllegalArgumentException::class.java) {
            newTask("p", "title", "text", model, 0, true)
        }
    }

    @Test
    fun writeGuardsTheOriginalFile() {
        val data = fileWrite("/tmp", "x", "abc", "new text")
        assertEquals(
            "3:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            data.getJSONArray("ifRevisions").getString(0),
        )
        assertEquals("new text", data.getString("contents"))
    }
}
