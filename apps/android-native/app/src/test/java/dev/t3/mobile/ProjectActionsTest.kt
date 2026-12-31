package dev.t3.mobile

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
