package com.jugglegaming.pelican.ui

import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.AnsiEscapeDecoder
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.jugglegaming.pelican.api.ConsoleSocket
import com.jugglegaming.pelican.api.ServerSession
import com.jugglegaming.pelican.api.ServerStats
import com.jugglegaming.pelican.mirror.MirrorService
import java.awt.BorderLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.Icon
import javax.swing.JPanel

class ServerPanel(private val project: Project, val session: ServerSession) : JPanel(BorderLayout()), Disposable {
    private val console: ConsoleView = TextConsoleBuilderFactory.getInstance().createBuilder(project).apply { setViewer(true) }.console
    private val ansi = AnsiEscapeDecoder()
    private val statusLabel = JBLabel()
    private val input = JBTextField()
    private val history = mutableListOf<String>()
    private var historyIndex = 0
    private var clearOnReplayUntil = 0L
    private var lastState: String? = null
    val files = FileTreePanel(project, session)
    private val tabs = JBTabbedPane()

    init {
        Disposer.register(this, console)
        Disposer.register(this, files)

        val group = DefaultActionGroup(
            power("Start", AllIcons.Actions.Execute, "start") { it == "offline" },
            power("Restart", AllIcons.Actions.Restart, "restart") { it == "running" || it == "starting" },
            power("Stop", AllIcons.Actions.Suspend, "stop") { it == "running" || it == "starting" },
            power("Kill", AllIcons.Debugger.KillProcess, "kill") { it != "offline" },
            Separator.getInstance(),
            object : DumbAwareAction("Clear Console", null, AllIcons.Actions.GC) {
                override fun actionPerformed(e: AnActionEvent) = console.clear()
            },
            Separator.getInstance(),
            OpenServerAction().apply { templatePresentation.text = "Open Another Server…" },
            object : DumbAwareAction("Close Server", "Close the tab and disconnect the console", AllIcons.Actions.Close) {
                override fun actionPerformed(e: AnActionEvent) {
                    val manager = ToolWindowManager.getInstance(project).getToolWindow(PelicanToolWindowFactory.ID)?.contentManager ?: return
                    val content = manager.getContent(this@ServerPanel) ?: return
                    if (MirrorService.getInstance().prepareServerClose(project, session.panelUrl, session.uuid)) manager.removeContent(content, true)
                }
            },
        )
        val toolbar = ActionManager.getInstance().createActionToolbar("PelicanServer", group, true)
        toolbar.targetComponent = this

        val header = JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.WEST)
            add(statusLabel.apply { border = JBUI.Borders.emptyRight(8) }, BorderLayout.EAST)
        }

        val inputRow = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(2, 4)
            add(JBLabel("> ").apply { foreground = JBColor.GRAY }, BorderLayout.WEST)
            add(input, BorderLayout.CENTER)
        }
        input.emptyText.text = "Send a command to the server (Enter), ↑/↓ for history"
        input.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_ENTER -> sendInput()
                    KeyEvent.VK_UP -> browseHistory(-1)
                    KeyEvent.VK_DOWN -> browseHistory(+1)
                }
            }
        })

        val consoleTab = JPanel(BorderLayout()).apply {
            add(console.component, BorderLayout.CENTER)
            add(inputRow, BorderLayout.SOUTH)
        }
        tabs.addTab("Console", AllIcons.Debugger.Console, consoleTab)
        tabs.addTab("Files", AllIcons.Nodes.Folder, files)

        add(header, BorderLayout.NORTH)
        add(tabs, BorderLayout.CENTER)

        session.addListener(object : ConsoleSocket.Listener {
            override fun onConsole(line: String) = ui {
                if (clearOnReplayUntil > System.currentTimeMillis()) console.clear()
                clearOnReplayUntil = 0
                print(line, ProcessOutputTypes.STDOUT)
            }
            override fun onSystem(message: String) = ui { system(message) }
            override fun onState(state: String) = ui {
                if (state != lastState) system("Server status: $state")
                lastState = state
                updateStatus()
            }
            override fun onStats(stats: ServerStats) = ui { updateStatus() }
            override fun onConnected(connected: Boolean) = ui {
                clearOnReplayUntil = if (connected) System.currentTimeMillis() + REPLAY_WINDOW_MS else 0
                updateStatus()
            }
        }, this)
        updateStatus()
    }

    fun showFiles() {
        tabs.selectedIndex = 1
    }

    private fun print(text: String, type: Key<*>) {
        ansi.escapeText(text + "\n", type) { chunk, key ->
            console.print(chunk, ConsoleViewContentType.getConsoleViewType(key))
        }
    }

    private fun system(message: String) = console.print("[Pelican] $message\n", ConsoleViewContentType.SYSTEM_OUTPUT)

    private fun sendInput() {
        val command = input.text.trim()
        if (command.isEmpty()) return
        if (!session.connected) {
            MirrorService.notify(project, "Console is not connected.", NotificationType.WARNING)
            return
        }
        session.sendCommand(command)
        if (history.lastOrNull() != command) history += command
        historyIndex = history.size
        input.text = ""
    }

    private fun browseHistory(delta: Int) {
        if (history.isEmpty()) return
        historyIndex = (historyIndex + delta).coerceIn(0, history.size)
        input.text = history.getOrNull(historyIndex) ?: ""
    }

    private fun updateStatus() {
        val state = session.state
        val color = when (state) {
            "running" -> JBColor(0x2E7D32, 0x6CC070)
            "starting", "stopping" -> JBColor(0xE65100, 0xF0A040)
            else -> JBColor.GRAY
        }
        val parts = mutableListOf("● $state")
        session.stats?.takeIf { state != "offline" }?.let { s ->
            parts += "CPU %.0f %%".format(s.cpuPercent)
            parts += "RAM " + FileTreePanel.formatBytes(s.memoryBytes) +
                (if (s.memoryLimitBytes > 0) " / " + FileTreePanel.formatBytes(s.memoryLimitBytes) else "")
        }
        if (!session.connected) parts += "console disconnected"
        statusLabel.text = parts.joinToString("  ·  ")
        statusLabel.foreground = color
    }

    private fun power(text: String, icon: Icon, signal: String, enabledIn: (String) -> Boolean) =
        object : DumbAwareAction(text, "Server: $text", icon) {
            override fun getActionUpdateThread() = ActionUpdateThread.BGT

            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = session.state == "unknown" || enabledIn(session.state)
            }

            override fun actionPerformed(e: AnActionEvent) {
                ApplicationManager.getApplication().executeOnPooledThread {
                    runCatching { session.client.power(session.uuid, signal) }
                        .onFailure { MirrorService.notify(project, "$text failed: ${it.message}", NotificationType.ERROR) }
                }
            }
        }

    private fun ui(block: () -> Unit) = ApplicationManager.getApplication().invokeLater({ block() }) { disposed }

    @Volatile private var disposed = false

    override fun dispose() {
        disposed = true
    }

    private companion object {
        const val REPLAY_WINDOW_MS = 5_000L
    }
}
