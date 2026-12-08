package com.jugglegaming.pelican.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.Messages
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBList
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.jugglegaming.pelican.api.PelicanClient
import com.jugglegaming.pelican.api.PelicanSessions
import com.jugglegaming.pelican.ui.AddPanelDialog
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JList

class PelicanConfigurable : Configurable {
    private val model = DefaultListModel<PanelStore.PanelEntry>()
    private val list = JBList(model)

    override fun getDisplayName() = "Pelican Panel"

    override fun createComponent(): JComponent {
        list.cellRenderer = object : ColoredListCellRenderer<PanelStore.PanelEntry>() {
            override fun customizeCellRenderer(list: JList<out PanelStore.PanelEntry>, value: PanelStore.PanelEntry, index: Int, selected: Boolean, hasFocus: Boolean) {
                append(value.url)
                append("   ${value.username}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                if (value.createdByLink) append("   (connected via panel button)", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            }
        }
        list.emptyText.text = "No panel connected"
        reload()

        val decorated = ToolbarDecorator.createDecorator(list)
            .setAddAction {
                if (AddPanelDialog(null).showAndGet()) reload()
            }
            .setRemoveAction { removeSelected() }
            .disableUpDownActions()
            .createPanel()

        return panel {
            row {
                comment(
                    "Panels IntelliJ is signed in to. The API keys are kept in the IDE's password safe.<br>" +
                        "Removing a panel that was connected via the “Open in IntelliJ” button also revokes its key in the panel.",
                )
            }
            row { cell(decorated).align(Align.FILL) }.resizableRow()
            row {
                val settings = PelicanSettings.getInstance()
                checkBox("Upload server files only on manual save (⌘S / Ctrl+S)")
                    .applyToComponent {
                        isSelected = settings.explicitSaveOnly
                        addActionListener { settings.explicitSaveOnly = isSelected }
                    }
                    .comment(
                        "The IDE's auto-save then skips server files; all other files are still saved automatically.<br>" +
                            "Closing an editor tab discards unsaved changes. Without this option, they are uploaded on close.",
                    )
            }
        }
    }

    private fun reload() {
        model.clear()
        PanelStore.getInstance().panels.forEach(model::addElement)
    }

    private fun removeSelected() {
        val entry = list.selectedValue ?: return
        if (Messages.showYesNoDialog(list, "Remove panel ${entry.url}?", "Pelican", Messages.getQuestionIcon()) != Messages.YES) return
        val store = PanelStore.getInstance()
        val key = store.apiKey(entry.url)
        store.remove(entry.url)
        ProjectManager.getInstance().openProjects.forEach { PelicanSessions.getInstance(it).closePanel(entry.url) }
        if (entry.createdByLink && key != null && entry.keyIdentifier.isNotEmpty()) {
            ApplicationManager.getApplication().executeOnPooledThread {
                runCatching { PelicanClient(entry.url, key).deleteApiKey(entry.keyIdentifier) }
            }
        }
        reload()
    }

    override fun isModified() = false

    override fun apply() = Unit
}
