package dev.t3.mobile.net

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RpcSessionTest {
    private val sent = mutableListOf<JSONObject>()
    private val session = RpcSession { sent.add(JSONObject(it)) }

    private fun tags() = sent.map { it.getString("_tag") }

    @Test
    fun callReturnsTheExitValue() = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { session.call("a.b", jsonOf("x" to 1)) }
        val request = sent.single()
        assertEquals("a.b", request.getString("tag"))
        assertEquals(0, request.getJSONArray("headers").length())
        session.onText("""{"_tag":"Exit","requestId":"0","exit":{"_tag":"Success","value":{"sequence":7}}}""")
        assertEquals(7, (result.await() as JSONObject).getInt("sequence"))
        assertEquals(listOf("Request"), tags())
    }

    @Test
    fun callWithoutAResultReturnsNull() = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { session.call("a", JSONObject()) }
        session.onText("""{"_tag":"Exit","requestId":"0","exit":{"_tag":"Success"}}""")
        assertNull(result.await())
    }

    @Test
    fun failureCarriesTheServersMessage() = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.call("a", JSONObject()) } }
        session.onText(
            """{"_tag":"Exit","requestId":"0","exit":{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"E","message":"No"}}]}}""",
        )
        val error = result.await().exceptionOrNull() as RpcException
        assertEquals("E" to "No", error.tag to error.message)
    }

    @Test
    fun streamAcknowledgesEachChunkAndJoinsParts() = runBlocking {
        val values = async(start = CoroutineStart.UNDISPATCHED) { session.stream("s", JSONObject()).toList() }
        val frame = """{"_tag":"Chunk","requestId":"0","values":[{"n":1},{"n":2}]}"""
        session.onText("\u001e" + frame.take(10))
        session.onText("\u001e" + frame.substring(10, 30))
        session.onText(frame.drop(30))
        session.onText("""{"_tag":"Exit","requestId":"0","exit":{"_tag":"Success"}}""")
        assertEquals(listOf(1, 2), values.await().single().map { it.getInt("n") })
        assertEquals(listOf("Request", "Ack"), tags())
    }

    @Test
    fun leavingAStreamInterruptsIt() = runBlocking {
        val first = async(start = CoroutineStart.UNDISPATCHED) { session.stream("s", JSONObject()).first() }
        session.onText("""{"_tag":"Chunk","requestId":"0","values":[{"n":1}]}""")
        first.await()
        assertEquals("Interrupt", tags().last())
    }

    @Test
    fun closingFailsWhatIsWaitingAndRefusesMore() = runBlocking {
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.call("a", JSONObject()) } }
        session.close(SocketClosedException("gone"))
        assertTrue(waiting.await().exceptionOrNull() is SocketClosedException)
        val later = runCatching { session.call("b", JSONObject()) }.exceptionOrNull() as T3Exception
        assertEquals(T3Exception.Kind.OFFLINE, later.kind)
    }
}
