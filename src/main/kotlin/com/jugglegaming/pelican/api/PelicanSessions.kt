package com.jugglegaming.pelican.api

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.jugglegaming.pelican.settings.PanelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
class PelicanSessions(private val project: Project, val scope: CoroutineScope) : Disposable {
    private val sessions = ConcurrentHashMap<String, ServerSession>()

    suspend fun open(panelUrl: String, uuid: String): ServerSession {
        sessions[ServerSession.keyOf(panelUrl, uuid)]?.let { return it }
        val (client, info) = withContext(Dispatchers.IO) {
            val client = PanelStore.getInstance().client(panelUrl)
                ?: throw PelicanApiException(401, "Not signed in to $panelUrl")
            client to client.server(uuid)
        }
        val created = ServerSession(client, info, scope)
        val existing = sessions.putIfAbsent(created.key, created)
        if (existing != null) {
            Disposer.dispose(created)
            return existing
        }
        Disposer.register(this, created)
        return created
    }

    fun isOpen(key: String): Boolean = sessions.containsKey(key)

    fun close(key: String) {
        sessions.remove(key)?.let(Disposer::dispose)
    }

    fun closePanel(panelUrl: String) {
        val normalized = PelicanClient.normalizePanelUrl(panelUrl)
        sessions.keys.filter { it.startsWith("$normalized#") }.forEach(::close)
    }

    override fun dispose() {
        sessions.clear()
    }

    companion object {
        fun getInstance(project: Project): PelicanSessions = project.service()
    }
}
