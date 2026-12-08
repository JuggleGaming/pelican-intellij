package com.jugglegaming.pelican.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import com.intellij.util.xmlb.annotations.XCollection
import com.jugglegaming.pelican.api.PelicanClient

@Service(Service.Level.APP)
@State(name = "PelicanPanels", storages = [Storage("pelican-panels.xml")])
class PanelStore : PersistentStateComponent<PanelStore.StateData> {
    class PanelEntry {
        var url: String = ""
        var username: String = ""
        var keyIdentifier: String = ""
        var createdByLink: Boolean = false
    }

    class StateData {
        @XCollection
        var panels: MutableList<PanelEntry> = mutableListOf()
    }

    private var state = StateData()

    override fun getState(): StateData = state

    override fun loadState(state: StateData) {
        this.state = state
    }

    val panels: List<PanelEntry> get() = state.panels.toList()

    fun find(url: String): PanelEntry? {
        val normalized = PelicanClient.normalizePanelUrl(url)
        return state.panels.firstOrNull { it.url == normalized }
    }

    fun apiKey(url: String): String? =
        PasswordSafe.instance.getPassword(attributes(PelicanClient.normalizePanelUrl(url)))

    fun client(url: String): PelicanClient? = apiKey(url)?.let { PelicanClient(url, it) }

    fun save(url: String, username: String, apiKey: String, createdByLink: Boolean) {
        val normalized = PelicanClient.normalizePanelUrl(url)
        PasswordSafe.instance.set(attributes(normalized), Credentials(username, apiKey))
        val entry = find(normalized) ?: PanelEntry().also { state.panels += it }
        entry.url = normalized
        entry.username = username
        entry.keyIdentifier = apiKey.take(16)
        entry.createdByLink = createdByLink
        changed()
    }

    fun remove(url: String) {
        val entry = find(url) ?: return
        state.panels.remove(entry)
        PasswordSafe.instance.set(attributes(entry.url), null)
        changed()
    }

    private fun changed() {
        ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).panelsChanged()
    }

    private fun attributes(url: String) = CredentialAttributes(generateServiceName("Pelican Panel", url))

    fun interface Listener {
        fun panelsChanged()
    }

    companion object {
        val TOPIC = Topic.create("Pelican panels", Listener::class.java)

        fun getInstance(): PanelStore = service()
    }
}
