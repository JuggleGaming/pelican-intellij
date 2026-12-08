package com.jugglegaming.pelican.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.jugglegaming.pelican.api.PelicanClient
import com.jugglegaming.pelican.settings.PanelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Dimension
import javax.swing.JComponent

class AddPanelDialog(private val project: Project?, presetUrl: String? = null) : DialogWrapper(project) {
    private val urlField = JBTextField(presetUrl ?: "https://")
    private val keyField = JBPasswordField()

    var savedUrl: String? = null
        private set

    init {
        title = "Add Pelican Panel"
        init()
    }

    override fun createCenterPanel(): JComponent = panel {
        row("Panel URL:") { cell(urlField).align(AlignX.FILL).focused() }
        row("API key:") { cell(keyField).align(AlignX.FILL) }
        row {
            comment(
                "Create a key in the panel under <b>Profile → API Keys</b> (starts with <code>pacc_</code>).<br>" +
                    "Or just click <b>Open in IntelliJ</b> in a server's file manager, which signs in automatically.",
            )
        }
    }.apply { preferredSize = Dimension(520, preferredSize.height) }

    override fun doValidate(): ValidationInfo? {
        if (!PelicanClient.isAcceptablePanelUrl(urlField.text)) {
            return ValidationInfo("Please enter an https:// address (http only for localhost).", urlField)
        }
        if (String(keyField.password).isBlank()) return ValidationInfo("API key is missing.", keyField)
        return null
    }

    override fun doOKAction() {
        val url = PelicanClient.normalizePanelUrl(urlField.text)
        val key = String(keyField.password).trim()
        val result = runWithModalProgressBlocking(project ?: ProjectManager.getInstance().defaultProject, "Checking API key…") {
            withContext(Dispatchers.IO) { runCatching { PelicanClient(url, key).username() } }
        }
        result.onSuccess { username ->
            PanelStore.getInstance().save(url, username, key, createdByLink = false)
            savedUrl = url
            super.doOKAction()
        }.onFailure {
            setErrorText("Sign-in failed: ${it.message}", keyField)
        }
    }
}
