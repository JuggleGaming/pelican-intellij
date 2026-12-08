package com.jugglegaming.pelican.api

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.CopyOnWriteArrayList

class ServerSession(
    val client: PelicanClient,
    val info: ServerInfo,
    scope: CoroutineScope,
) : Disposable {
    val uuid: String get() = info.uuid
    val panelUrl: String get() = client.panelUrl
    val key: String get() = keyOf(panelUrl, uuid)

    @Volatile var state: String = "unknown"
        private set
    @Volatile var stats: ServerStats? = null
        private set
    @Volatile var connected: Boolean = false
        private set

    private val listeners = CopyOnWriteArrayList<ConsoleSocket.Listener>()

    private val socket = ConsoleSocket(client, uuid, scope, object : ConsoleSocket.Listener {
        override fun onConsole(line: String) = listeners.forEach { it.onConsole(line) }
        override fun onSystem(message: String) = listeners.forEach { it.onSystem(message) }
        override fun onState(state: String) {
            this@ServerSession.state = state
            listeners.forEach { it.onState(state) }
        }
        override fun onStats(stats: ServerStats) {
            this@ServerSession.stats = stats
            if (stats.state.isNotEmpty()) this@ServerSession.state = stats.state
            listeners.forEach { it.onStats(stats) }
        }
        override fun onConnected(connected: Boolean) {
            this@ServerSession.connected = connected
            listeners.forEach { it.onConnected(connected) }
        }
    })

    init {
        socket.start()
    }

    fun addListener(listener: ConsoleSocket.Listener, parent: Disposable) {
        listeners += listener
        Disposer.register(parent) { listeners -= listener }
    }

    fun sendCommand(command: String) = socket.sendCommand(command)

    override fun dispose() {
        socket.close()
        listeners.clear()
    }

    companion object {
        fun keyOf(panelUrl: String, uuid: String) = PelicanClient.normalizePanelUrl(panelUrl) + "#" + uuid
    }
}
