package com.jugglegaming.pelican.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

@Service(Service.Level.APP)
@State(name = "PelicanSettings", storages = [Storage("pelican-settings.xml")])
class PelicanSettings : PersistentStateComponent<PelicanSettings.StateData> {
    class StateData {
        var explicitSaveOnly: Boolean = true
    }

    private var state = StateData()

    override fun getState(): StateData = state

    override fun loadState(state: StateData) {
        this.state = state
    }

    var explicitSaveOnly: Boolean
        get() = state.explicitSaveOnly
        set(value) {
            state.explicitSaveOnly = value
        }

    companion object {
        fun getInstance(): PelicanSettings = service()
    }
}
