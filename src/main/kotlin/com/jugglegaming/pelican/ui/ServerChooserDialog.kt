package com.jugglegaming.pelican.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.jugglegaming.pelican.api.ServerInfo
import com.jugglegaming.pelican.settings.PanelStore
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.ListSelectionModel

class ServerChooserDialog(private val project: Project?, preselectPanel: String? = null) : DialogWrapper(project) {
    private val panelCombo = ComboBox<String>()
    private val serverModel = DefaultListModel<ServerInfo>()
    private val serverList = JBList(serverModel)
    private val statusText = serverList.emptyText
    private var loadRequest = 0

    val selectedPanel: String? get() = panelCombo.selectedItem as? String
    val selectedServer: ServerInfo? get() = serverList.selectedValue

    init {
        title = "Open Pelican Server"
        serverList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        serverList.cellRenderer = object : ColoredListCellRenderer<ServerInfo>() {
            override fun customizeCellRenderer(list: JList<out ServerInfo>, value: ServerInfo, index: Int, selected: Boolean, hasFocus: Boolean) {
                append(value.name)
                append("  " + value.identifier, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                value.node?.let { append("  ($it)", SimpleTextAttributes.GRAYED_ATTRIBUTES) }
            }
        }
        ListSpeedSearch.installOn(serverList) { it.name }
        serverList.addListSelectionListener { isOKActionEnabled = serverList.selectedValue != null }
        serverList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && serverList.selectedValue != null) doOKAction()
            }
        })
        panelCombo.addActionListener { loadServers() }
        reloadPanels(preselectPanel)
        isOKActionEnabled = false
        init()
    }

    override fun createCenterPanel(): JComponent = panel {
        row("Panel:") {
            cell(panelCombo).align(AlignX.FILL).resizableColumn()
            button("Add Panel…") {
                val dialog = AddPanelDialog(project)
                if (dialog.showAndGet()) reloadPanels(dialog.savedUrl)
            }
        }
        row {
            cell(JBScrollPane(serverList)).align(Align.FILL)
        }.resizableRow()
    }.apply { preferredSize = JBUI.size(560, 420) }

    override fun getPreferredFocusedComponent(): JComponent = serverList

    private fun reloadPanels(select: String?) {
        val urls = PanelStore.getInstance().panels.map { it.url }
        panelCombo.removeAllItems()
        urls.forEach(panelCombo::addItem)
        when {
            select != null && select in urls -> panelCombo.selectedItem = select
            urls.isNotEmpty() -> panelCombo.selectedIndex = 0
        }
        if (urls.isEmpty()) {
            serverModel.clear()
            statusText.text = "No panel connected yet. Click “Add Panel…”."
        }
    }

    private fun loadServers() {
        val panelUrl = selectedPanel ?: return
        val request = ++loadRequest
        serverModel.clear()
        statusText.text = "Loading servers…"
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { PanelStore.getInstance().client(panelUrl)?.servers() ?: error("No API key stored") }
            ApplicationManager.getApplication().invokeLater({
                // Only the newest request may fill the list; older ones would add the servers a second time.
                if (request != loadRequest || selectedPanel != panelUrl) return@invokeLater
                serverModel.clear()
                result.onSuccess { servers ->
                    servers.forEach(serverModel::addElement)
                    statusText.text = "No servers on this panel."
                    if (servers.isNotEmpty()) serverList.selectedIndex = 0
                }.onFailure {
                    statusText.text = "Error: ${it.message}"
                }
            }, ModalityState.any())
        }
    }
}
