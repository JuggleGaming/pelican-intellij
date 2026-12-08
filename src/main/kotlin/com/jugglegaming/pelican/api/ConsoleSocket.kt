package com.jugglegaming.pelican.api

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.URI
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class ConsoleSocket(
    private val client: PelicanClient,
    private val serverUuid: String,
    private val scope: CoroutineScope,
    private val listener: Listener,
) {
    interface Listener {
        fun onConsole(line: String)
        fun onSystem(message: String)
        fun onState(state: String)
        fun onStats(stats: ServerStats)
        fun onConnected(connected: Boolean)
    }

    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false
    @Volatile private var authenticated = false
    @Volatile private var endConnection: ((String) -> Unit)? = null
    private var job: Job? = null

    fun start() {
        job = scope.launch(Dispatchers.IO) {
            var backoff = 1_000L
            while (isActive && !closed) {
                authenticated = false
                val reason = try {
                    runOnce()
                } catch (e: Exception) {
                    LOG.info("Pelican websocket for $serverUuid failed", e)
                    e.message ?: e.javaClass.simpleName
                }
                listener.onConnected(false)
                if (closed) break
                if (authenticated) backoff = 1_000L
                listener.onSystem("Console disconnected ($reason). Retrying in ${backoff / 1000}s…")
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000)
            }
        }
    }

    fun sendCommand(command: String) = send("send command", command)

    fun close() {
        closed = true
        socket?.sendClose(WebSocket.NORMAL_CLOSURE, "bye")
        socket?.abort()
        job?.cancel()
    }

    private suspend fun runOnce(): String {
        val credentials = client.websocket(serverUuid)
        return suspendCancellableCoroutine { cont ->
            // WebSocket.abort() does not notify the listener, so every way a connection can end goes through here.
            val ended = AtomicBoolean(false)
            val finish = { reason: String -> if (ended.compareAndSet(false, true)) cont.resume(reason) }
            endConnection = finish
            val buffer = StringBuilder()
            val wsListener = object : WebSocket.Listener {
                override fun onOpen(webSocket: WebSocket) {
                    socket = webSocket
                    send("auth", credentials.token)
                    webSocket.request(1)
                }

                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buffer.append(data)
                    if (last) {
                        val text = buffer.toString()
                        buffer.setLength(0)
                        runCatching { handle(text) }.onFailure { LOG.warn("Bad websocket message", it) }
                    }
                    webSocket.request(1)
                    return null
                }

                override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                    finish(reason.ifBlank { "Code $statusCode" })
                    return null
                }

                override fun onError(webSocket: WebSocket, error: Throwable) {
                    finish(error.message ?: error.javaClass.simpleName)
                }
            }
            PelicanClient.http.newWebSocketBuilder()
                .header("Origin", client.panelUrl)
                .buildAsync(URI(credentials.socketUrl), wsListener)
                .whenComplete { _, error -> if (error != null) finish(error.message ?: "connect failed") }
            cont.invokeOnCancellation { socket?.abort() }
        }
    }

    private fun handle(text: String) {
        val json = JsonParser.parseString(text).asJsonObject
        val event = json.get("event")?.asString ?: return
        val args = json.getAsJsonArray("args")
        val first = args?.firstOrNull()?.takeIf { !it.isJsonNull }?.asString

        when (event) {
            "auth success" -> {
                authenticated = true
                listener.onConnected(true)
                send("send logs", null)
                send("send stats", null)
            }
            "console output", "install output", "transfer logs" -> first?.let(listener::onConsole)
            "daemon message" -> first?.let { listener.onSystem(it) }
            "daemon error" -> first?.let { listener.onSystem("Error: $it") }
            "install started" -> listener.onSystem("Installation started")
            "install completed" -> listener.onSystem("Installation completed")
            "status" -> first?.let(listener::onState)
            "stats" -> first?.let { listener.onStats(parseStats(it)) }
            "token expiring" -> scope.launch(Dispatchers.IO) {
                runCatching { send("auth", client.websocket(serverUuid).token) }
                    .onFailure { LOG.info("Could not refresh websocket token", it) }
            }
            "token expired", "jwt error" -> dropConnection(event)
        }
    }

    private fun dropConnection(reason: String) {
        socket?.abort()
        endConnection?.invoke(reason)
    }

    private fun parseStats(raw: String): ServerStats {
        val s = JsonParser.parseString(raw).asJsonObject
        fun long(key: String) = s.get(key)?.takeIf { !it.isJsonNull }?.asLong ?: 0L
        return ServerStats(
            state = s.get("state")?.asString ?: "",
            cpuPercent = s.get("cpu_absolute")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
            memoryBytes = long("memory_bytes"),
            memoryLimitBytes = long("memory_limit_bytes"),
        )
    }

    private fun send(event: String, arg: String?) {
        val message = JsonObject().apply {
            addProperty("event", event)
            add("args", JsonArray().apply { if (arg == null) add(JsonNull.INSTANCE) else add(arg) })
        }
        socket?.sendText(message.toString(), true)
    }

    private companion object {
        val LOG = logger<ConsoleSocket>()
    }
}
