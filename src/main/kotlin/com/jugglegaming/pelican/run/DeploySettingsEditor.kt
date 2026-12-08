package com.jugglegaming.pelican.run

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.jugglegaming.pelican.ui.ServerChooserDialog
import javax.swing.JComponent

class DeploySettingsEditor(private val project: Project) : SettingsEditor<DeployConfiguration>() {
    private var panelUrl = ""
    private var serverUuid = ""
    private var serverName = ""
    private val serverLabel = JBLabel()
    private val localFile = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(project, FileChooserDescriptorFactory.singleFile().withTitle("File to Upload"))
    }
    private val remoteDir = JBTextField()
    private val remoteName = JBTextField()
    private val afterUpload = ComboBox(AfterUpload.entries.toTypedArray())
    private val command = JBTextField()
    private val attachConsole = JBCheckBox("Show the server console here afterwards")

    override fun createEditor(): JComponent = panel {
        row("Server:") {
            cell(serverLabel)
            button("Choose…") {
                val dialog = ServerChooserDialog(project, panelUrl.ifBlank { null })
                if (dialog.showAndGet()) {
                    val server = dialog.selectedServer ?: return@button
                    panelUrl = dialog.selectedPanel ?: return@button
                    serverUuid = server.uuid
                    serverName = server.name
                    updateServerLabel()
                    fireEditorStateChanged()
                }
            }
        }
        row("Local file:") { cell(localFile).align(AlignX.FILL) }
        row("") {
            comment("Relative to the project. <code>*</code> is allowed in the file name; the newest match is used, e.g. <code>build/libs/*-all.jar</code> or <code>target/*.jar</code>.")
        }
        row("Target folder:") { cell(remoteDir).align(AlignX.FILL) }
        row("Target file name:") { cell(remoteName).align(AlignX.FILL).comment("Empty = local name. A fixed name keeps old versions from piling up.") }
        row("Afterwards:") { cell(afterUpload) }
        row("Command:") { cell(command).align(AlignX.FILL).comment("Only for “Send console command”, e.g. <code>plugman reload MyPlugin</code>") }
        row { cell(attachConsole) }
        row {
            comment("Tip: Add a Gradle task (e.g. <code>shadowJar</code>) or a Maven goal (<code>package</code>) under <b>Before launch</b> to build before every deploy.")
        }
    }

    private fun updateServerLabel() {
        serverLabel.text = if (serverUuid.isBlank()) "– none –" else "$serverName  ($panelUrl)"
    }

    override fun resetEditorFrom(configuration: DeployConfiguration) {
        val o = configuration.options
        panelUrl = o.panelUrl ?: ""
        serverUuid = o.serverUuid ?: ""
        serverName = o.serverName ?: ""
        updateServerLabel()
        localFile.text = o.localFile ?: ""
        remoteDir.text = o.remoteDir ?: "/plugins"
        remoteName.text = o.remoteName ?: ""
        afterUpload.selectedItem = runCatching { AfterUpload.valueOf(o.afterUpload ?: "") }.getOrDefault(AfterUpload.RESTART)
        command.text = o.command ?: ""
        attachConsole.isSelected = o.attachConsole
    }

    override fun applyEditorTo(configuration: DeployConfiguration) {
        val o = configuration.options
        o.panelUrl = panelUrl
        o.serverUuid = serverUuid
        o.serverName = serverName
        o.localFile = localFile.text.trim()
        o.remoteDir = remoteDir.text.trim().ifEmpty { "/" }
        o.remoteName = remoteName.text.trim()
        o.afterUpload = (afterUpload.selectedItem as AfterUpload).name
        o.command = command.text.trim()
        o.attachConsole = attachConsole.isSelected
    }
}
