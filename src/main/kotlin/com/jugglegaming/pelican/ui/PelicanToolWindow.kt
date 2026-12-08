package com.jugglegaming.pelican.ui

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import com.intellij.util.ui.JBUI
import com.jugglegaming.pelican.api.PelicanSessions
import com.jugglegaming.pelican.api.ServerSession
import com.jugglegaming.pelican.mirror.MirrorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.GridBagLayout
import javax.swing.JButton
import javax.swing.JPanel

class PelicanToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        toolWindow.setTitleActions(listOf(OpenServerAction()))
        addWelcome(project, toolWindow)
        toolWindow.contentManager.addContentManagerListener(object : ContentManagerListener {
            override fun contentRemoveQuery(event: ContentManagerEvent) {
                val session = (event.content.component as? ServerPanel)?.session ?: return
                if (!MirrorService.getInstance().prepareServerClose(project, session.panelUrl, session.uuid)) event.consume()
            }

            override fun contentRemoved(event: ContentManagerEvent) {
                val session = (event.content.component as? ServerPanel)?.session ?: return
                PelicanSessions.getInstance(project).close(session.key)
                MirrorService.getInstance().releaseServer(session.panelUrl, session.uuid)
                if (toolWindow.contentManager.contentCount == 0) addWelcome(project, toolWindow)
            }
        })
    }

    companion object {
        const val ID = "Pelican"
        private val WELCOME_KEY = Key.create<Boolean>("pelican.welcome")

        private fun addWelcome(project: Project, toolWindow: ToolWindow) {
            val panel = JPanel(GridBagLayout()).apply {
                border = JBUI.Borders.empty(16)
                add(JButton("Open Pelican Server…").apply {
                    addActionListener { chooseAndOpen(project) }
                })
            }
            val content = ContentFactory.getInstance().createContent(panel, "", false).apply {
                isCloseable = false
                putUserData(WELCOME_KEY, true)
            }
            toolWindow.contentManager.addContent(content)
        }

        fun chooseAndOpen(project: Project) {
            val dialog = ServerChooserDialog(project)
            if (!dialog.showAndGet()) return
            val panelUrl = dialog.selectedPanel ?: return
            val server = dialog.selectedServer ?: return
            openServer(project, panelUrl, server.uuid, null, false)
        }

        fun openServer(project: Project, panelUrl: String, uuid: String, path: String?, isFile: Boolean) {
            val sessions = PelicanSessions.getInstance(project)
            sessions.scope.launch {
                val session = try {
                    sessions.open(panelUrl, uuid)
                } catch (e: Exception) {
                    MirrorService.notify(project, "Could not open server: ${e.message}", NotificationType.ERROR)
                    return@launch
                }
                withContext(Dispatchers.EDT) {
                    show(project, session, path, isFile)
                }
            }
        }

        fun show(project: Project, session: ServerSession, path: String?, isFile: Boolean) {
            val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
            val manager = toolWindow.contentManager
            var content: Content? = manager.contents.firstOrNull { (it.component as? ServerPanel)?.session?.key == session.key }
            if (content == null) {
                val panel = ServerPanel(project, session)
                content = ContentFactory.getInstance().createContent(panel, session.info.name, false).apply {
                    description = "${session.info.name} – ${session.panelUrl}"
                    isCloseable = true
                    setDisposer(panel)
                }
                manager.addContent(content)
                manager.contents.filter { it.getUserData(WELCOME_KEY) == true }.forEach { manager.removeContent(it, true) }
            }
            manager.setSelectedContent(content, true)
            val panel = content.component as ServerPanel
            toolWindow.activate {
                if (path != null) {
                    panel.showFiles()
                    panel.files.navigateTo(path, isFile)
                }
            }
        }
    }
}

class OpenServerAction : DumbAwareAction("Open Pelican Server…", "Open a server of a Pelican panel", AllIcons.General.Add) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        PelicanToolWindowFactory.chooseAndOpen(e.project ?: return)
    }
}
