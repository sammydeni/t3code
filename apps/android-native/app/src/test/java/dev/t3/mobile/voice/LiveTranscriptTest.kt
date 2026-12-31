package dev.t3.mobile.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTranscriptTest {
    private fun words(vararg text: String) = text.joinToString(",", "[", "]") { """{"text":"$it"}""" }

    private fun partial(open: String, tail: String = "[]") =
        """{"type":"partial","open":$open,"tail":$tail}"""

    @Test
    fun partialsReplaceAndCommitsAccumulateWithoutRepeats() {
        val transcript = LiveTranscript()
        assertEquals("", transcript.accept("[]"))
        assertEquals("una di suolo.", transcript.accept("[${partial(words("una", "di"), words("suolo."))}]"))
        assertEquals("una di sole.", transcript.accept("[${partial(words("una", "di", "sole."))}]"))
        // The committed words leave the provisional region in the same batch.
        assertEquals(
            "una di sole. Vorrei",
            transcript.accept(
                """[{"type":"commit","words":${words("una", "di", "sole.")}},${partial(words("Vorrei"))}]"""
            ),
        )
        assertEquals("una di sole. Vorrei", transcript.accept("""[{"type":"eou","at":2.8,"p":0.9}]"""))
        assertEquals(
            "una di sole. Vorrei!",
            transcript.accept("""[${partial("""[{"text":"Vorrei"},{"text":"!","join":true}]""")}]"""),
        )
    }
}
