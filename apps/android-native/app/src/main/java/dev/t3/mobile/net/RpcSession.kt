package dev.t3.mobile.net

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** What an RPC failed with. [tag] is the server's error `_tag`. */
internal class RpcException(val tag: String?, message: String) : Exception(message)

/** The socket ended. [status] is set when the server refused the upgrade. */
internal class SocketClosedException(
    message: String,
    val status: Int? = null,
    val body: JSONObject? = null,
) : Exception(message)

/**
 * One socket speaking Effect RPC as JSON. It never reconnects: every call fails once it closes,
 * and [T3ClientImpl] opens another. Kept apart from OkHttp so tests can drive the frames.
 */
internal class RpcSession(private val write: (String) -> Boolean) {
    private sealed interface Event {
        class Chunk(val values: List<JSONObject>) : Event
        class Done(val value: Any?) : Event
        class Failed(val error: Exception) : Event
    }

    private val nextId = AtomicLong()
    private val pending = ConcurrentHashMap<String, Channel<Event>>()
    private val closed = CompletableDeferred<Exception>()
    private var partial: StringBuilder? = null
    @Volatile private var lastInbound = System.nanoTime()

    /** Sends a request and returns its result, or null for a method without one. */
    suspend fun call(tag: String, payload: JSONObject, timeoutMs: Long = 60_000): Any? {
        val (id, events) = open(tag, payload)
        try {
            return withTimeout(timeoutMs) {
                when (val event = events.receive()) {
                    is Event.Done -> event.value
                    is Event.Failed -> throw event.error
                    is Event.Chunk -> throw RpcException(null, "Unexpected stream from $tag.")
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw SocketClosedException("The server did not answer in time.")
        } finally {
            // No Interrupt: a cancelled wait must not undo a change the server is making.
            pending.remove(id)
        }
    }

    /** Emits each chunk's values and acknowledges it once collected, which paces the server. */
    fun stream(tag: String, payload: JSONObject): Flow<List<JSONObject>> = flow {
        val (id, events) = open(tag, payload)
        var finished = false
        try {
            while (true) {
                when (val event = events.receive()) {
                    is Event.Chunk -> {
                        emit(event.values)
                        write(jsonOf("_tag" to "Ack", "requestId" to id).toString())
                    }
                    is Event.Done -> { finished = true; return@flow }
                    is Event.Failed -> { finished = true; throw event.error }
                }
            }
        } finally {
            pending.remove(id)
            if (!finished) write(jsonOf("_tag" to "Interrupt", "requestId" to id).toString())
        }
    }

    suspend fun awaitClose(): Exception = closed.await()

    /**
     * Returns when the server has gone quiet. A ping goes out first and gets time for its reply, so
     * a phone waking from sleep never drops a healthy socket.
     */
    suspend fun awaitSilence() {
        var pingedAt: Long? = null
        while (true) {
            delay(PING_INTERVAL_MS)
            val now = System.nanoTime()
            val silentMs = (now - lastInbound) / 1_000_000
            if (silentMs < PING_INTERVAL_MS) {
                pingedAt = null
                continue
            }
            val pingMs = pingedAt?.let { (now - it) / 1_000_000 }
            if (pingMs != null && pingMs >= PING_REPLY_MS && silentMs >= SILENCE_MS) return
            if (pingedAt == null) pingedAt = now
            write("""{"_tag":"Ping"}""")
        }
    }

    fun onText(text: String) {
        lastInbound = System.nanoTime()
        // Large frames arrive in parts; every part but the last starts with a record separator.
        if (text.startsWith(PART_PREFIX)) {
            (partial ?: StringBuilder().also { partial = it }).append(text, 1, text.length)
            return
        }
        val whole = partial?.append(text)?.toString() ?: text
        partial = null
        when (val message = JSONTokener(whole).nextValue()) {
            is JSONArray -> message.objects().forEach(::receive)
            is JSONObject -> receive(message)
        }
    }

    fun close(cause: Exception) {
        if (!closed.complete(cause)) return
        pending.values.forEach { it.trySend(Event.Failed(cause)) }
    }

    private fun open(tag: String, payload: JSONObject): Pair<String, Channel<Event>> {
        val id = nextId.getAndIncrement().toString()
        val events = Channel<Event>(Channel.UNLIMITED)
        pending[id] = events
        val request = jsonOf(
            "_tag" to "Request", "id" to id, "tag" to tag, "payload" to payload, "headers" to JSONArray(),
        )
        val sent = !closed.isCompleted && write(request.toString())
        if (!sent) {
            pending.remove(id)
            throw T3Exception(T3Exception.Kind.OFFLINE, "Not connected to the server.")
        }
        // close() may have walked the requests just before this one was added.
        if (closed.isCompleted) events.trySend(Event.Failed(SocketClosedException("The connection dropped.")))
        return id to events
    }

    private fun receive(message: JSONObject) {
        val events = message.opt("requestId")?.let { pending[it.toString()] }
        when (message.str("_tag")) {
            "Chunk" -> events?.trySend(Event.Chunk(message.arr("values").objects()))
            "Exit" -> {
                val exit = message.obj("exit") ?: JSONObject()
                events?.trySend(
                    if (exit.str("_tag") == "Success") Event.Done(exit.opt("value").takeIf { it != JSONObject.NULL })
                    else Event.Failed(failureOf(exit.arr("cause"))),
                )
            }
            // A defect without a request ends the whole protocol on this socket.
            "Defect" -> close(SocketClosedException("The server could not handle a request."))
        }
    }

    private fun failureOf(cause: JSONArray?): Exception {
        val error = cause.objects().firstOrNull { it.str("_tag") == "Fail" }?.obj("error")
            ?: return RpcException(null, "The server hit an unexpected error.")
        return RpcException(error.str("_tag"), error.str("message") ?: "The server refused the request.")
    }

    companion object {
        private const val PART_PREFIX = '\u001e'
        private const val PING_INTERVAL_MS = 5_000L
        private const val PING_REPLY_MS = 5_000L
        private const val SILENCE_MS = 15_000L

        /** Opens a socket, returning once the server accepts it. Closing the socket is the caller's. */
        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun connect(client: OkHttpClient, request: Request): Pair<RpcSession, WebSocket> {
            val opened = CompletableDeferred<WebSocket>()
            // Nothing is sent before the socket opens, so the writer always finds it.
            val session = RpcSession { text -> opened.getCompleted().send(text) }
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        session.onText(text)
                    } catch (error: JSONException) {
                        end(SocketClosedException("The server sent something unreadable."))
                        webSocket.cancel()
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    end(SocketClosedException("The server closed the connection."))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val body = runCatching { response?.body?.string()?.let(::JSONObject) }.getOrNull()
                    end(SocketClosedException("Lost the connection to the server.", response?.code, body))
                }

                private fun end(cause: Exception) {
                    opened.completeExceptionally(cause)
                    session.close(cause)
                }
            }
            val socket = client.newWebSocket(request, listener)
            try {
                opened.await()
            } catch (error: Throwable) {
                socket.cancel()
                throw error
            }
            return session to socket
        }
    }
}
